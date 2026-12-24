package com.moulberry.flashback.packet;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.overdub.OverdubRecorder;
import com.moulberry.flashback.mixin.overdub.WalkAnimationStateAccessor;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Exact transient animation state; vanilla spawn/equipment packets omit these phases.
 * For a synthetic actor ({@code actorTimelineTick >= 0}) the leg phase shown at partial tick {@code p} is
 * {@code (actorWalkPosition - actorWalkSpeed * (1 - p)) * actorWalkScale}, as in {@code WalkAnimationState};
 * {@code actorHeadYaw}/{@code actorBodyYaw} are NaN when the client should keep its own head and turn the body to the yaw.
 */
public record FlashbackOverdubAnimation(int entityId, UUID entityUuid, boolean authoritative,
                                       float attackAnim, float previousAttackAnim, int swingTime,
                                       boolean swinging, boolean swingOffHand, boolean usingItem,
                                       boolean useOffHand, int useItemRemaining, int hurtTime,
                                       int hurtDuration, int deathTime, int actorTimelineTick,
                                       float actorWalkPosition, float actorWalkSpeed,
                                       float actorWalkPreviousSpeed, float actorWalkScale,
                                       float actorHeadYaw, float actorBodyYaw) implements CustomPacketPayload {
    /** Moving further than this in one tick is a jump (seek, respawn), not motion to blend over. */
    private static final double TELEPORT_DISTANCE_SQR = 4 * 4;

    public static final Type<FlashbackOverdubAnimation> TYPE = new Type<>(Flashback.createIdentifier("overdub_animation"));
    public static final StreamCodec<FriendlyByteBuf, FlashbackOverdubAnimation> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public FlashbackOverdubAnimation decode(FriendlyByteBuf buffer) {
            return new FlashbackOverdubAnimation(buffer.readVarInt(), buffer.readUUID(), buffer.readBoolean(),
                buffer.readFloat(), buffer.readFloat(), buffer.readVarInt(), buffer.readBoolean(),
                buffer.readBoolean(), buffer.readBoolean(), buffer.readBoolean(), buffer.readVarInt(),
                buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt(),
                buffer.readFloat(), buffer.readFloat(), buffer.readFloat(), buffer.readFloat(),
                buffer.readFloat(), buffer.readFloat());
        }

        @Override
        public void encode(FriendlyByteBuf buffer, FlashbackOverdubAnimation value) {
            buffer.writeVarInt(value.entityId);
            buffer.writeUUID(value.entityUuid);
            buffer.writeBoolean(value.authoritative);
            buffer.writeFloat(value.attackAnim);
            buffer.writeFloat(value.previousAttackAnim);
            buffer.writeVarInt(value.swingTime);
            buffer.writeBoolean(value.swinging);
            buffer.writeBoolean(value.swingOffHand);
            buffer.writeBoolean(value.usingItem);
            buffer.writeBoolean(value.useOffHand);
            buffer.writeVarInt(value.useItemRemaining);
            buffer.writeVarInt(value.hurtTime);
            buffer.writeVarInt(value.hurtDuration);
            buffer.writeVarInt(value.deathTime);
            buffer.writeVarInt(value.actorTimelineTick);
            buffer.writeFloat(value.actorWalkPosition);
            buffer.writeFloat(value.actorWalkSpeed);
            buffer.writeFloat(value.actorWalkPreviousSpeed);
            buffer.writeFloat(value.actorWalkScale);
            buffer.writeFloat(value.actorHeadYaw);
            buffer.writeFloat(value.actorBodyYaw);
        }
    };

    private static final Map<Integer, FlashbackOverdubAnimation> CLIENT_STATES = new LinkedHashMap<>();
    /** Only for the tick the replay jumped to; the next animation of the character ends it. */
    private static final Map<Integer, FlashbackActorEntrance> CLIENT_ENTRANCES = new java.util.HashMap<>();
    private static ClientLevel clientLevel;

    public static void registerType() {
        PayloadTypeRegistry.clientboundPlay().register(TYPE, STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(FlashbackActorEntrance.TYPE, FlashbackActorEntrance.STREAM_CODEC);
    }

    public static void registerClient() {
        ClientTickEvents.END_CLIENT_TICK.register(OverdubRecorder::captureClientAnimations);
        ClientPlayNetworking.registerGlobalReceiver(TYPE, (payload, context) -> {
            if (!Flashback.isInReplay()) return;
            updateClientLevel();
            CLIENT_ENTRANCES.remove(payload.entityId);
            if (payload.authoritative) {
                if (CLIENT_STATES.size() >= 8192 && !CLIENT_STATES.containsKey(payload.entityId)) {
                    CLIENT_STATES.remove(CLIENT_STATES.keySet().iterator().next());
                }
                CLIENT_STATES.put(payload.entityId, payload);
            } else {
                CLIENT_STATES.remove(payload.entityId);
            }
            if (clientLevel != null) payload.applyIfMatching(clientLevel.getEntity(payload.entityId), false);
        });
        ClientPlayNetworking.registerGlobalReceiver(FlashbackActorEntrance.TYPE, (payload, context) -> {
            if (!Flashback.isInReplay()) return;
            updateClientLevel();
            var replay = Flashback.getReplayServer();
            Entity entity = clientLevel == null ? null : clientLevel.getEntity(payload.entityId());
            if (entity != null && replay != null && replay.replayPaused && !Flashback.isExporting()) {
                // The one client tick of a paused jump is already over, and at the next one this would be out of date
                payload.apply(entity);
                CLIENT_ENTRANCES.remove(payload.entityId());
            } else {
                CLIENT_ENTRANCES.put(payload.entityId(), payload);
            }
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            CLIENT_STATES.clear();
            CLIENT_ENTRANCES.clear();
            clientLevel = null;
        });
    }

    private static void updateClientLevel() {
        ClientLevel level = Minecraft.getInstance().level;
        if (clientLevel != level) {
            CLIENT_STATES.clear();
            CLIENT_ENTRANCES.clear();
            clientLevel = level;
        }
    }

    /** Ends the entrance of something that has no animations of its own, such as the display a character sits on. */
    public static FlashbackOverdubAnimation endOfEntrance(Entity entity) {
        return new FlashbackOverdubAnimation(entity.getId(), entity.getUUID(), false, 0, 0, 0, false, false, false, false,
            0, 0, 0, 0, 0, 0, 0, 0, 1, Float.NaN, Float.NaN);
    }

    /** Called after the client's entity simulation, including the extra export/seek tick. */
    public static void afterClientTick(Entity entity) {
        if (!Flashback.isInReplay()) {
            if (entity instanceof LivingEntity living && com.moulberry.flashback.overdub.OverdubGhosts.isGhost(entity)) {
                // A stand-in is sent its place on every tick of the take; vanilla's three-tick buffer would keep
                // it behind the take being recorded
                var interpolation = living.getInterpolation();
                if (interpolation != null) interpolation.setInterpolationLength(com.moulberry.flashback.overdub.OverdubGhosts.CLIENT_INTERPOLATION_TICKS);
                if (living.lerpHeadSteps > 0) {
                    living.setYHeadRot((float) living.lerpYHeadRot);
                    living.lerpHeadSteps = 0;
                }
            }
            return;
        }
        updateClientLevel();
        FlashbackOverdubAnimation state = CLIENT_STATES.get(entity.getId());
        if (state != null) state.applyIfMatching(entity, true);
        FlashbackActorEntrance entrance = CLIENT_ENTRANCES.get(entity.getId());
        if (entrance != null) entrance.apply(entity);
    }

    private void applyIfMatching(Entity entity, boolean afterTick) {
        if (entity instanceof LivingEntity living && entity.getUUID().equals(this.entityUuid)) apply(living, afterTick);
    }

    /** Directly restores the phase, without restarting swing or item-use animations. */
    public void apply(LivingEntity entity) {
        apply(entity, true);
    }

    /**
     * @param afterTick true after the client simulated the entity this tick (the state then holds for the frames drawn
     *                  until the next tick), false when the packet arrives before that simulation
     */
    public void apply(LivingEntity entity, boolean afterTick) {
        if (!followsOwnSwing(entity, afterTick)) {
            entity.attackAnim = this.attackAnim;
            entity.oAttackAnim = this.previousAttackAnim;
            entity.swingTime = this.swingTime;
            entity.swinging = this.swinging;
            entity.swingingArm = this.swingOffHand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        }
        entity.hurtTime = this.hurtTime;
        entity.hurtDuration = this.hurtDuration;
        entity.deathTime = this.deathTime;
        entity.setLivingEntityFlag(1, this.usingItem);
        entity.setLivingEntityFlag(2, this.useOffHand);
        entity.useItem = this.usingItem ? entity.getItemInHand(this.useOffHand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND) : ItemStack.EMPTY;
        entity.useItemRemaining = this.usingItem ? Math.max(0, this.useItemRemaining) : 0;
        if (this.authoritative && this.actorTimelineTick >= 0) {
            var replay = Flashback.getReplayServer();
            boolean exporting = Flashback.isExporting();
            boolean paused = replay != null && replay.replayPaused && !exporting;
            var interpolation = entity.getInterpolation();
            if (interpolation != null) {
                // Synthetic players receive a new sample every replay tick; vanilla's three-tick
                // network buffer would leave their movement behind the authoritative animation.
                interpolation.setInterpolationLength(1);
                if (replay != null && exporting) {
                    // Exported frames blend each entity from last tick's pose to this tick's. Reach this tick's
                    // sample but keep last tick's as the "old" pose; collapsing the two (as a paused seek must)
                    // freezes the actor between ticks and jumps it on every tick: judder at 30 or 60 fps.
                    if (afterTick) settleKeepingPrevious(entity, interpolation);
                } else if (paused) {
                    // A paused seek only advances the client once. Finish the target now because
                    // the frozen client cannot consume the remaining interpolation steps.
                    if (entity.isInterpolating()) {
                        entity.snapTo(interpolation.position(), interpolation.yRot(), interpolation.xRot());
                        interpolation.cancel();
                    } else entity.setOldPosAndRot();
                    if (entity.lerpHeadSteps > 0) entity.setYHeadRot((float) entity.lerpYHeadRot);
                    entity.lerpHeadSteps = 0;
                    entity.yHeadRotO = entity.yHeadRot;
                    entity.setYBodyRot(entity.getYRot());
                    entity.yBodyRotO = entity.yBodyRot;
                }
            }
            entity.tickCount = this.actorTimelineTick;
            WalkAnimationStateAccessor walk = (WalkAnimationStateAccessor) (Object) entity.walkAnimation;
            walk.flashback$setPreviousSpeed(this.actorWalkPreviousSpeed);
            walk.flashback$setSpeed(this.actorWalkSpeed);
            walk.flashback$setPosition(this.actorWalkPosition);
            walk.flashback$setPositionScale(Float.isFinite(this.actorWalkScale) && this.actorWalkScale > 0 ? this.actorWalkScale : 1);
            // Before the simulation the entity would save these as its old head/body pose and lose the turn between
            // ticks; a paused client doesn't simulate, so it takes them right away
            if (afterTick || paused) applyTurn(entity, paused);
        }
    }

    /**
     * True while the replay plays in real time and the player's own swing on this client is the recorded one, at most
     * a tick apart: see {@link com.moulberry.flashback.overdub.SwingSync}. Paused, seeking and exporting take the
     * exact recorded phase; so do creatures, which don't all simulate a swing on the client.
     */
    private boolean followsOwnSwing(LivingEntity entity, boolean afterTick) {
        // The replay server's own characters don't tick: only the viewer's client simulates the swing
        if (!this.authoritative || !entity.level().isClientSide() || !(entity instanceof net.minecraft.world.entity.player.Player)) return false;
        var replay = Flashback.getReplayServer();
        if (replay == null || replay.replayPaused || Flashback.isExporting()) return false;
        // Before the client's tick nothing is written: the tick would advance the recorded phase once more
        if (!afterTick) return true;
        return com.moulberry.flashback.overdub.SwingSync.follows(entity.swinging, entity.swingTime, entity.attackAnim,
            entity.swingingArm == InteractionHand.OFF_HAND, this.swinging, this.swingTime, this.attackAnim, this.swingOffHand);
    }

    /** The exact head and body yaw of this tick; with {@code still} also as the old pose, so a paused frame shows it. */
    private void applyTurn(LivingEntity entity, boolean still) {
        if (Float.isNaN(this.actorHeadYaw)) return;
        entity.setYHeadRot(this.actorHeadYaw);
        entity.lerpHeadSteps = 0;
        entity.setYBodyRot(Float.isNaN(this.actorBodyYaw) ? this.actorHeadYaw : this.actorBodyYaw);
        if (still) {
            entity.yHeadRotO = entity.yHeadRot;
            entity.yBodyRotO = entity.yBodyRot;
        }
    }

    /** Finishes the interpolation to this tick's sample without touching the pose the frames blend from. */
    private void settleKeepingPrevious(LivingEntity entity, net.minecraft.world.entity.InterpolationHandler interpolation) {
        double xo = entity.xo, yo = entity.yo, zo = entity.zo;
        double xOld = entity.xOld, yOld = entity.yOld, zOld = entity.zOld;
        float yRotO = entity.yRotO, xRotO = entity.xRotO, headO = entity.yHeadRotO, bodyO = entity.yBodyRotO;
        if (entity.isInterpolating()) {
            entity.snapTo(interpolation.position(), interpolation.yRot(), interpolation.xRot());
            interpolation.cancel();
        }
        if (entity.lerpHeadSteps > 0) entity.setYHeadRot((float) entity.lerpYHeadRot);
        entity.lerpHeadSteps = 0;
        if (Float.isNaN(this.actorHeadYaw)) entity.setYBodyRot(entity.getYRot());
        if (entity.position().distanceToSqr(xo, yo, zo) > TELEPORT_DISTANCE_SQR) {
            entity.setOldPosAndRot();
            entity.yHeadRotO = entity.yHeadRot;
            entity.yBodyRotO = entity.yBodyRot;
            return;
        }
        entity.xo = xo;
        entity.yo = yo;
        entity.zo = zo;
        entity.xOld = xOld;
        entity.yOld = yOld;
        entity.zOld = zOld;
        entity.yRotO = yRotO;
        entity.xRotO = xRotO;
        entity.yHeadRotO = headO;
        entity.yBodyRotO = bodyO;
    }

    public static FlashbackOverdubAnimation capture(LivingEntity entity, boolean authoritative) {
        return new FlashbackOverdubAnimation(entity.getId(), entity.getUUID(), authoritative,
            entity.attackAnim, entity.oAttackAnim, entity.swingTime, entity.swinging,
            entity.swingingArm == InteractionHand.OFF_HAND, entity.isUsingItem(),
            entity.getUsedItemHand() == InteractionHand.OFF_HAND, entity.getUseItemRemainingTicks(),
            entity.hurtTime, entity.hurtDuration, entity.deathTime, -1, 0, 0, 0, 1, Float.NaN, Float.NaN);
    }

    public FlashbackOverdubAnimation withActorTimeline(int tick, float walkPosition, float walkSpeed, float previousWalkSpeed) {
        return withActorTimeline(tick, walkPosition, walkSpeed, previousWalkSpeed, 1, Float.NaN, Float.NaN);
    }

    /**
     * @param walkScale multiplies the leg phase, so the phase can advance by a full step per tick while the swing
     *                  amplitude ({@code walkSpeed}) is smaller; see the class comment
     * @param headYaw   exact head yaw, or NaN; @param bodyYaw exact body yaw, or NaN to follow the head
     */
    public FlashbackOverdubAnimation withActorTimeline(int tick, float walkPosition, float walkSpeed, float previousWalkSpeed,
                                                       float walkScale, float headYaw, float bodyYaw) {
        return new FlashbackOverdubAnimation(this.entityId, this.entityUuid, this.authoritative,
            this.attackAnim, this.previousAttackAnim, this.swingTime, this.swinging, this.swingOffHand,
            this.usingItem, this.useOffHand, this.useItemRemaining, this.hurtTime, this.hurtDuration,
            this.deathTime, tick, walkPosition, walkSpeed, previousWalkSpeed, walkScale, headYaw, bodyYaw);
    }

    public FlashbackOverdubAnimation released() {
        return new FlashbackOverdubAnimation(this.entityId, this.entityUuid, false,
            this.attackAnim, this.previousAttackAnim, this.swingTime, this.swinging, this.swingOffHand,
            this.usingItem, this.useOffHand, this.useItemRemaining, this.hurtTime, this.hurtDuration, this.deathTime,
            -1, 0, 0, 0, 1, Float.NaN, Float.NaN);
    }

    public static void writeToData(LivingEntity entity, CompoundTag data) {
        capture(entity, true).writeToData(data);
    }

    public void writeToData(CompoundTag data) {
        data.putFloat("OverdubAttackAnim", this.attackAnim);
        data.putFloat("OverdubOAttackAnim", this.previousAttackAnim);
        data.putInt("OverdubSwingTime", this.swingTime);
        data.putBoolean("OverdubSwinging", this.swinging);
        data.putString("OverdubSwingHand", this.swingOffHand ? InteractionHand.OFF_HAND.name() : InteractionHand.MAIN_HAND.name());
        data.putBoolean("OverdubUsingItem", this.usingItem);
        data.putString("OverdubUseHand", this.useOffHand ? InteractionHand.OFF_HAND.name() : InteractionHand.MAIN_HAND.name());
        data.putInt("OverdubUseItemRemaining", this.useItemRemaining);
        data.putInt("OverdubHurtTime", this.hurtTime);
        data.putInt("OverdubHurtDuration", this.hurtDuration);
        data.putInt("OverdubDeathTime", this.deathTime);
    }

    /** Missing keys preserve the fallback behavior for overdubs made before phase capture. */
    public static void applyRecorded(LivingEntity entity, CompoundTag data) {
        FlashbackOverdubAnimation current = capture(entity, true);
        new FlashbackOverdubAnimation(entity.getId(), entity.getUUID(), true,
            data.getFloatOr("OverdubAttackAnim", current.attackAnim),
            data.getFloatOr("OverdubOAttackAnim", current.previousAttackAnim),
            data.getIntOr("OverdubSwingTime", current.swingTime),
            data.getBooleanOr("OverdubSwinging", current.swinging),
            data.getStringOr("OverdubSwingHand", current.swingOffHand ? "OFF_HAND" : "MAIN_HAND").equals("OFF_HAND"),
            data.getBooleanOr("OverdubUsingItem", current.usingItem),
            data.getStringOr("OverdubUseHand", current.useOffHand ? "OFF_HAND" : "MAIN_HAND").equals("OFF_HAND"),
            data.getIntOr("OverdubUseItemRemaining", current.useItemRemaining),
            data.getIntOr("OverdubHurtTime", current.hurtTime),
            data.getIntOr("OverdubHurtDuration", current.hurtDuration),
            data.getIntOr("OverdubDeathTime", current.deathTime), -1, 0, 0, 0, 1, Float.NaN, Float.NaN).apply(entity);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
