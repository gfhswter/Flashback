package com.moulberry.flashback.overdub;

import com.mojang.authlib.GameProfile;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.packet.FlashbackOverdubAnimation;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.TagValueOutput;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** The server owns recorded frames; the client publishes immutable predicted animation samples. */
public final class OverdubRecorder {
    private static final double INITIAL_ENTITY_RADIUS_SQUARED = 128.0 * 128.0;
    private static volatile Session session;

    private OverdubRecorder() {}

    /**
     * Local item-use/swing phases are client-predicted and need not exist on ServerPlayer.
     * Publish only immutable values here; the server never reads a live client entity.
     */
    public static void captureClientAnimations(Minecraft minecraft) {
        Session current = session;
        if (current == null || minecraft.player == null || Flashback.isInReplay()
            || minecraft.getSingleplayerServer() != current.server
            || !minecraft.player.getUUID().equals(current.playerUuid)) return;
        current.clientAnimation = new ClientAnimation(current.server.getTickCount(),
            minecraft.player.level().dimension().identifier().toString(),
            FlashbackOverdubAnimation.capture(minecraft.player, true), null);
    }

    public static void start(ServerPlayer player, UUID replayUuid, int startTick, String name,
                             UUID replacedPlayer, GameProfile profile) {
        if (session != null) {
            throw new IllegalStateException("An overdub is already recording");
        }
        if (startTick < 0 || startTick > Integer.MAX_VALUE - OverdubTake.MAX_DURATION_TICKS
            || name == null || name.isBlank() || name.strip().length() > 128) {
            throw new IllegalArgumentException("Invalid overdub name or start tick");
        }
        UUID actorUuid = UUID.randomUUID();
        session = new Session(player.level().getServer(), player.getUUID(), replayUuid, startTick,
            name.strip(), replacedPlayer, new GameProfile(actorUuid, profile.name(), profile.properties()),
            player.level().dimension().identifier().toString());
        // Frame zero belongs to the selected replay tick, before the first simulation step. The player is passed
        // in: on joining it isn't in the player list yet, and without frame zero here the first frame would only be
        // taken after the countdown, with whatever appeared meanwhile counted as already in the replay.
        capture(player.level().getServer(), player);
    }

    public static boolean isRecording() {
        return session != null;
    }

    public static int tickCount() {
        Session current = session;
        return current == null ? 0 : current.tickCount;
    }

    /**
     * Server thread, at the end of a tick and before {@link #capture}: the frame this tick is recorded as. While
     * nothing is recorded (countdown, pause) it is the last recorded frame.
     */
    public static int currentFrame(MinecraftServer server) {
        Session current = session;
        if (current == null) return 0;
        boolean records = current.server == server && !isAtLimit() && !server.isPaused() && server.tickRateManager().runsNormally()
            && !(Flashback.RECORDER != null && Flashback.RECORDER.isPaused());
        return Math.max(0, records ? current.tickCount : current.tickCount - 1);
    }

    public static boolean isAtLimit() {
        return tickCount() >= OverdubTake.MAX_DURATION_TICKS || isOverSizeBudget();
    }

    /** Called from END_SERVER_TICK, so every frame describes the result of one actual simulation tick. */
    public static void capture(MinecraftServer server) {
        capture(server, null);
    }

    /** @param joining the player of the take while it joins (frame zero), else null and it is looked up */
    private static void capture(MinecraftServer server, @org.jetbrains.annotations.Nullable ServerPlayer joining) {
        Session current = session;
        if (current == null || current.holding || current.server != server || isAtLimit()) return;
        boolean initialFrame = joining != null;
        if (!initialFrame && (server.isPaused()
            || !server.tickRateManager().runsNormally() || isAtLimit()
            || Flashback.RECORDER != null && Flashback.RECORDER.isPaused())) {
            return;
        }
        ServerPlayer player = initialFrame ? joining : server.getPlayerList().getPlayer(current.playerUuid);
        if (player == null || player.isRemoved()) {
            return;
        }

        TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, player.registryAccess());
        player.saveWithoutId(output);
        CompoundTag actorData = output.buildResult();
        actorData.putInt("SelectedItemSlot", player.getInventory().getSelectedSlot());
        actorData.putString("OverdubDimension", player.level().dimension().identifier().toString());
        // A flag the server keeps while it ticks the player (effects), not in the player's data
        if (player.isInvisible()) actorData.putBoolean("OverdubInvisible", true);
        writeLook(player, actorData);
        if (!initialFrame && !current.pendingSounds.isEmpty()) {
            net.minecraft.nbt.ListTag sounds = new net.minecraft.nbt.ListTag();
            sounds.addAll(current.pendingSounds);
            actorData.put(SOUNDS_KEY, sounds);
        }
        current.pendingSounds.clear();
        noteLightning(current, player);
        if (!initialFrame && !current.pendingEffects.isEmpty()) {
            net.minecraft.nbt.ListTag effects = new net.minecraft.nbt.ListTag();
            effects.addAll(current.pendingEffects);
            actorData.put(OverdubEffects.KEY, effects);
        }
        current.pendingEffects.clear();
        FlashbackOverdubAnimation animation = FlashbackOverdubAnimation.capture(player, true);
        ClientAnimation clientAnimation = current.clientAnimation;
        // The latest visual sample normally belongs to this or the preceding server tick.
        // A stale/different-dimension sample must not bleed across loading, death or portals.
        if (!initialFrame && clientAnimation != null
            && server.getTickCount() - clientAnimation.serverTick() >= 0
            && server.getTickCount() - clientAnimation.serverTick() <= 4
            && player.level().dimension().identifier().toString().equals(clientAnimation.dimension())) {
            animation = clientAnimation.animation();
            if (clientAnimation.gui() != null) actorData.put(GUI_KEY, clientAnimation.gui());
        }
        animation.writeToData(actorData);
        // The actor's identity is separate from the player's identity in the recording world.
        actorData.remove("UUID");
        // About what this frame takes until it is written to the file
        long bytes = FRAME_BYTES;
        if (actorData.equals(current.previousActorData)) {
            actorData = current.previousActorData;
            bytes += REFERENCE_BYTES;
        } else {
            CompoundTag before = current.previousActorData;
            if (before != null) {
                bytes += REFERENCE_BYTES + OverdubStore.deltaSize(actorData, before);
                actorData = OverdubStore.share(actorData, before);
            } else {
                bytes += REFERENCE_BYTES + actorData.sizeInBytes();
            }
            current.previousActorData = actorData;
        }
        OverdubTake.ActorFrame actor = new OverdubTake.ActorFrame(player.getX(), player.getY(), player.getZ(),
            player.getYRot(), player.getXRot(), player.getYHeadRot(), player.getPose().name(), player.onGround(),
            player.isSprinting(), player.isCrouching(), player.isSwimming(), player.isFallFlying(),
            animation.hurtTime(), animation.deathTime(), animation.swingTime(), animation.swinging(),
            animation.swingOffHand() ? InteractionHand.OFF_HAND.name() : InteractionHand.MAIN_HAND.name(),
            animation.usingItem(), animation.useOffHand() ? InteractionHand.OFF_HAND.name() : InteractionHand.MAIN_HAND.name(), actorData);

        List<OverdubTake.BlockChange> blocks = new ArrayList<>(current.dirtyBlocks.size());
        for (Map.Entry<BlockKey, ServerLevel> entry : current.dirtyBlocks.entrySet()) {
            BlockPos pos = BlockPos.of(entry.getKey().position);
            ServerLevel level = entry.getValue();
            if (!level.hasChunkAt(pos)) {
                continue;
            }
            BlockEntity blockEntity = level.getBlockEntity(pos);
            OverdubTake.BlockChange change = new OverdubTake.BlockChange(entry.getKey().dimension, pos.asLong(),
                NbtUtils.writeBlockState(level.getBlockState(pos)), blockEntity == null ? null
                : blockEntity.saveWithFullMetadata(level.registryAccess()));
            bytes += REFERENCE_BYTES + change.state().sizeInBytes() + (change.blockEntity() == null ? 0 : change.blockEntity().sizeInBytes());
            blocks.add(change);
        }
        current.dirtyBlocks.clear();

        List<OverdubTake.EntityFrame> entities = new ArrayList<>();
        Set<UUID> present = new HashSet<>();
        for (ServerLevel level : server.getAllLevels()) {
            for (Entity entity : level.getAllEntities()) {
                if (entity instanceof Player || entity.isRemoved() || OverdubGhosts.isGhost(entity)) {
                    continue;
                }
                UUID uuid = entity.getUUID();
                if (!current.trackedEntities.contains(uuid)
                    && (level != player.level() || entity.distanceToSqr(player) > INITIAL_ENTITY_RADIUS_SQUARED)) {
                    continue;
                }
                TagValueOutput entityOutput = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, entity.registryAccess());
                if (!entity.saveAsPassenger(entityOutput)) {
                    continue;
                }
                CompoundTag data = entityOutput.buildResult();
                // Passengers have their own frame, avoiding duplicate entity creation on playback.
                data.remove("Passengers");
                if (entity instanceof net.minecraft.world.entity.LivingEntity living) {
                    FlashbackOverdubAnimation.writeToData(living, data);
                    // The saved rotation is the body's: without these a mob's head would stay fixed to it
                    data.putFloat(HEAD_YAW_KEY, living.getYHeadRot());
                    data.putFloat(BODY_YAW_KEY, living.yBodyRot);
                }
                CompoundTag previous = current.previousEntityData.get(uuid);
                if (data.equals(previous)) {
                    data = previous;
                    bytes += REFERENCE_BYTES;
                } else {
                    // The file keeps only what changed, the memory shares the rest with the frame before
                    if (previous != null) {
                        bytes += REFERENCE_BYTES + OverdubStore.deltaSize(data, previous);
                        data = OverdubStore.share(data, previous);
                    } else {
                        bytes += REFERENCE_BYTES + data.sizeInBytes();
                    }
                    current.previousEntityData.put(uuid, data);
                }
                present.add(uuid);
                current.trackedEntities.add(uuid);
                entities.add(new OverdubTake.EntityFrame(level.dimension().identifier().toString(), uuid, data));
            }
        }
        current.previousEntityData.keySet().retainAll(present);
        // The stand-ins of the replay's characters aren't entities of the take; what the player did to them is
        List<OverdubTake.Reaction> reactions = initialFrame ? List.of() : OverdubGhosts.reactions();
        bytes += reactions.size() * (REFERENCE_BYTES + REACTION_BYTES);
        current.frames.append(new OverdubTake.Frame(current.frames.size(), actor, blocks, entities, reactions));
        current.frameBytes.add(bytes);
        current.estimatedBytes += bytes;
        // What is in the file no longer takes memory
        for (int written = current.frames.writtenFrames(); current.writtenFrames < written; current.writtenFrames++) {
            current.estimatedBytes -= current.frameBytes.getLong(current.writtenFrames);
        }
        current.tickCount = current.frames.size();
    }

    /** What a real player shows that is synced data rather than saved data: skin layers, main hand, arrows, riding. */
    private static void writeLook(ServerPlayer player, CompoundTag data) {
        data.putByte(MODEL_PARTS_KEY, player.getEntityData().get(net.minecraft.world.entity.Avatar.DATA_PLAYER_MODE_CUSTOMISATION));
        if (player.getEntityData().get(net.minecraft.world.entity.Avatar.DATA_PLAYER_MAIN_HAND) == net.minecraft.world.entity.HumanoidArm.LEFT) {
            data.putBoolean(LEFT_HANDED_KEY, true);
        }
        if (player.getArrowCount() > 0) data.putInt(ARROWS_KEY, player.getArrowCount());
        if (player.getStingerCount() > 0) data.putInt(STINGERS_KEY, player.getStingerCount());
        if (player.isAutoSpinAttack()) data.putBoolean(SPIN_KEY, true);
        if (player.getVehicle() != null) data.store(VEHICLE_KEY, net.minecraft.core.UUIDUtil.CODEC, player.getVehicle().getUUID());
        var hook = player.fishing;
        if (hook != null && !hook.isRemoved()) {
            CompoundTag at = new CompoundTag();
            at.putDouble("x", hook.getX());
            at.putDouble("y", hook.getY());
            at.putDouble("z", hook.getZ());
            at.putDouble("vx", hook.getDeltaMovement().x);
            at.putDouble("vy", hook.getDeltaMovement().y);
            at.putDouble("vz", hook.getDeltaMovement().z);
            data.put(OverdubEffects.HOOK_KEY, at);
        }
    }

    /** Whether something that happened in this world at this place belongs to the frame being simulated. */
    private static boolean takesEffect(Session current, ServerLevel level, double x, double y, double z) {
        if (current == null || current.holding || level.getServer() != current.server || isAtLimit()
            || current.server.isPaused() || !current.server.tickRateManager().runsNormally()) return false;
        ServerPlayer player = current.server.getPlayerList().getPlayer(current.playerUuid);
        return player != null && player.level() == level && player.distanceToSqr(x, y, z) <= EFFECT_RADIUS_SQUARED;
    }

    private static void addEffect(Session current, @org.jetbrains.annotations.Nullable CompoundTag effect) {
        if (effect != null && current.pendingEffects.size() < MAX_EFFECTS_PER_FRAME) current.pendingEffects.add(effect);
    }

    /** Server thread: the explosion a player of this world was told about. */
    public static void noteExplosion(ServerLevel level, net.minecraft.network.protocol.game.ClientboundExplodePacket packet) {
        Session current = session;
        if (takesEffect(current, level, packet.center().x, packet.center().y, packet.center().z)) {
            addEffect(current, OverdubEffects.explosion(packet, level.registryAccess()));
        }
    }

    /** Server thread: particles sent to the player of the take. */
    public static void noteParticles(ServerLevel level, ServerPlayer receiver, net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket packet) {
        Session current = session;
        if (current != null && receiver.getUUID().equals(current.playerUuid) && takesEffect(current, level, packet.getX(), packet.getY(), packet.getZ())) {
            addEffect(current, OverdubEffects.particles(packet, level.registryAccess()));
        }
    }

    /** Server thread: a level event (a splash, smoke, a dispenser…). A broken block is played from the block change. */
    public static void noteLevelEvent(ServerLevel level, int type, BlockPos pos, int data) {
        if (type == net.minecraft.world.level.block.LevelEvent.PARTICLES_DESTROY_BLOCK) return;
        Session current = session;
        if (takesEffect(current, level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)) {
            addEffect(current, OverdubEffects.levelEvent(type, pos, data));
        }
    }

    /** Server thread: the player of the take picked this up. */
    public static void notePickup(ServerPlayer player, Entity item, int count) {
        Session current = session;
        if (current != null && player.getUUID().equals(current.playerUuid)
            && takesEffect(current, (ServerLevel) player.level(), item.getX(), item.getY(), item.getZ())) {
            addEffect(current, OverdubEffects.pickup(item.getUUID(), count, item.getX(), item.getY(), item.getZ(),
                item instanceof net.minecraft.world.entity.ExperienceOrb));
        }
    }

    /** Server thread: the player of the take landed a critical or enchanted hit on this entity. */
    public static void noteCrit(ServerPlayer player, Entity target, boolean magic) {
        Session current = session;
        if (current != null && player.getUUID().equals(current.playerUuid)
            && takesEffect(current, (ServerLevel) player.level(), target.getX(), target.getY(), target.getZ())) {
            // A stand-in is the character of the replay it stands for
            addEffect(current, OverdubEffects.crit(OverdubGhosts.characterOf(target), magic));
        }
    }

    private static void noteLightning(Session current, ServerPlayer player) {
        for (var bolt : ((ServerLevel) player.level()).getEntities(net.minecraft.world.entity.EntityTypes.LIGHTNING_BOLT, entity -> true)) {
            if (current.seenBolts.add(bolt.getUUID()) && bolt.distanceToSqr(player) <= INITIAL_ENTITY_RADIUS_SQUARED) {
                addEffect(current, OverdubEffects.lightning(bolt.getX(), bolt.getY(), bolt.getZ()));
            }
        }
    }

    /**
     * Server thread: a sound the world of the take played. The vanilla server leaves the player's own sounds to their
     * client, so the replay would otherwise be silent. Music, weather and ambience stay the replay's.
     */
    public static void noteSound(ServerLevel level, double x, double y, double z, net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> sound,
                                 net.minecraft.sounds.SoundSource source, float volume, float pitch, long seed) {
        Session current = session;
        switch (source) {
            case MASTER, MUSIC, RECORDS, WEATHER, AMBIENT, UI -> {
                return;
            }
            default -> {}
        }
        if (!takesEffect(current, level, x, y, z) || current.pendingSounds.size() >= MAX_SOUNDS_PER_FRAME) return;
        CompoundTag tag = new CompoundTag();
        tag.putString("id", sound.value().location().toString());
        tag.putString("source", source.name());
        tag.putDouble("x", x);
        tag.putDouble("y", y);
        tag.putDouble("z", z);
        tag.putFloat("volume", volume);
        tag.putFloat("pitch", pitch);
        tag.putLong("seed", seed);
        current.pendingSounds.add(tag);
    }

    // Rough per-frame and per-object overhead of the saved file, on top of the data itself
    private static final long FRAME_BYTES = 128;
    private static final long REFERENCE_BYTES = 160;
    private static final long REACTION_BYTES = 400;

    /** About how much of the take waits in memory to be written to its file (0 when not recording). */
    public static long estimatedBytes() {
        Session current = session;
        return current == null ? 0 : current.estimatedBytes;
    }

    /** True when the file can't be written (a full disk) and too much waits in memory; recording then ends by itself. */
    public static boolean isOverSizeBudget() {
        Session current = session;
        return current != null && current.estimatedBytes >= SIZE_BUDGET;
    }

    static final long SIZE_BUDGET = 400L * 1024 * 1024;

    // Server thread: blocks changing now are the replay's own world, not something the take did
    private static boolean worldChange;

    /**
     * Server thread: runs a change of the replay's own world in the world of the take (a paste or a build in the
     * world that starts while the take runs). The take doesn't record it: in the replay the scene shows it.
     */
    public static void worldChange(Runnable change) {
        worldChange = true;
        try {
            change.run();
        } finally {
            worldChange = false;
        }
    }

    /** Server thread: whether the take changed the block at {@code pos} itself. */
    public static boolean touched(Level level, BlockPos pos) {
        Session current = session;
        if (current == null) return false;
        BlockKey key = new BlockKey(level.dimension().identifier().toString(), pos.asLong());
        return current.originals.containsKey(key) || current.dirtyBlocks.containsKey(key);
    }

    /** Hooks mark only positions; reading final state at tick end coalesces repeated updates. */
    public static void blockChanged(Level level, BlockPos pos) {
        Session current = session;
        if (worldChange) return;
        if (current != null && level instanceof ServerLevel serverLevel && serverLevel.getServer() == current.server) {
            current.dirtyBlocks.put(new BlockKey(level.dimension().identifier().toString(), pos.asLong()), serverLevel);
        }
    }

    /**
     * Server thread, before a block changes: the first time the take touches a position its block from before
     * the take is kept, so rewinding can put it back.
     */
    public static void blockChanging(Level level, BlockPos pos, net.minecraft.world.level.chunk.LevelChunk chunk) {
        Session current = session;
        if (worldChange || current == null || !(level instanceof ServerLevel serverLevel) || serverLevel.getServer() != current.server) return;
        BlockKey key = new BlockKey(level.dimension().identifier().toString(), pos.asLong());
        if (current.originals.containsKey(key) || current.originals.size() >= MAX_ORIGINALS) return;
        BlockEntity blockEntity = chunk.getBlockEntity(pos, net.minecraft.world.level.chunk.LevelChunk.EntityCreationType.CHECK);
        current.originals.put(key, new Original(chunk.getBlockState(pos),
            blockEntity == null ? null : blockEntity.saveWithFullMetadata(level.registryAccess())));
    }

    /** Server thread: like {@link #blockChanging}, for a change that already happened and whose old block is known. */
    public static void rememberOriginal(Level level, BlockPos pos, net.minecraft.world.level.block.state.BlockState state,
                                        @org.jetbrains.annotations.Nullable CompoundTag blockEntity) {
        Session current = session;
        if (current == null || !(level instanceof ServerLevel serverLevel) || serverLevel.getServer() != current.server) return;
        BlockKey key = new BlockKey(level.dimension().identifier().toString(), pos.asLong());
        if (current.originals.size() < MAX_ORIGINALS) current.originals.putIfAbsent(key, new Original(state, blockEntity));
    }

    /**
     * Server thread: the take goes back {@code ticks} ticks. Frames after that are dropped and the world, the
     * nearby entities and the player return to the last kept frame. Returns where the player stands now, or null
     * when nothing is recorded.
     */
    public static @org.jetbrains.annotations.Nullable net.minecraft.world.phys.Vec3 rewind(MinecraftServer server, int ticks) {
        Session current = session;
        if (current == null || current.server != server || current.frames.isEmpty()) return null;
        int kept = OverdubRewind.keptFrame(current.frames.size(), ticks);
        java.util.Set<OverdubRewind.Position> pending = new java.util.HashSet<>();
        for (BlockKey key : current.dirtyBlocks.keySet()) pending.add(new OverdubRewind.Position(key.dimension, key.position));
        var restores = OverdubRewind.blocks(current.frames.blocks(), kept, pending);
        OverdubTake.Frame frame = current.frames.get(kept);
        // A finished take keeps its frames, the next attempt gets its own
        if (!current.holding) current.frames.truncate(kept + 1);
        if (!current.holding) current.frameBytes.size(current.frames.size());
        current.estimatedBytes = 0;
        current.writtenFrames = current.frames.writtenFrames();
        for (int i = current.writtenFrames; i < current.frameBytes.size(); i++) current.estimatedBytes += current.frameBytes.getLong(i);
        current.tickCount = current.frames.size();
        current.previousActorData = null;
        current.previousEntityData.clear();

        var blocks = server.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
        for (OverdubRewind.Restore restore : restores) {
            ServerLevel level = level(server, restore.position().dimension());
            if (level == null) continue;
            BlockPos pos = BlockPos.of(restore.position().position());
            if (!level.hasChunkAt(pos)) continue;
            net.minecraft.world.level.block.state.BlockState state;
            CompoundTag blockEntityData;
            if (restore.recorded() != null) {
                state = NbtUtils.readBlockState(blocks, restore.recorded().state());
                blockEntityData = restore.recorded().blockEntity();
            } else {
                Original original = current.originals.get(new BlockKey(restore.position().dimension(), restore.position().position()));
                if (original == null) continue;
                state = original.state();
                blockEntityData = original.blockEntity();
            }
            // No neighbour updates: the surroundings are put back the same way, nothing should react to it
            level.setBlock(pos, state, net.minecraft.world.level.block.Block.UPDATE_CLIENTS | net.minecraft.world.level.block.Block.UPDATE_KNOWN_SHAPE);
            if (blockEntityData != null) {
                BlockEntity blockEntity = level.getBlockEntity(pos);
                if (blockEntity != null) {
                    blockEntity.loadWithComponents(net.minecraft.world.level.storage.TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), blockEntityData));
                    blockEntity.setChanged();
                    level.sendBlockUpdated(pos, state, state, net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
                }
            }
        }

        OverdubGhosts.restore(frame.reactions());

        // Entities of the kept frame come back as they were; ones that appeared later go away
        Set<UUID> inFrame = new HashSet<>();
        for (OverdubTake.EntityFrame entityFrame : frame.entities()) {
            inFrame.add(entityFrame.uuid());
            ServerLevel level = level(server, entityFrame.dimension());
            if (level == null) continue;
            CompoundTag data = entityFrame.data().copy();
            data.remove("Passengers");
            Entity entity = level.getEntity(entityFrame.uuid());
            try {
                if (entity != null && !entity.isRemoved()) {
                    entity.load(net.minecraft.world.level.storage.TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data));
                } else {
                    Entity spawned = net.minecraft.world.entity.EntityType.create(net.minecraft.world.level.storage.TagValueInput.create(
                        ProblemReporter.DISCARDING, level.registryAccess(), data), level,
                        new net.minecraft.world.entity.EntitySpawnRequest(net.minecraft.world.entity.EntitySpawnReason.LOAD, true)).orElse(null);
                    if (spawned != null) level.addFreshEntity(spawned);
                }
            } catch (Exception error) {
                Flashback.LOGGER.warn("Unable to rewind entity {}", entityFrame.uuid(), error);
            }
        }
        for (ServerLevel level : server.getAllLevels()) {
            // A copy: discarding while walking the level's own list makes it hand out empty entries
            List<Entity> present = new ArrayList<>();
            level.getAllEntities().forEach(present::add);
            for (Entity entity : present) {
                if (entity instanceof Player || entity.isRemoved() || OverdubGhosts.isGhost(entity)) continue;
                if (current.trackedEntities.contains(entity.getUUID()) && !inFrame.contains(entity.getUUID())) entity.discard();
            }
        }

        ServerPlayer player = server.getPlayerList().getPlayer(current.playerUuid);
        OverdubTake.ActorFrame actor = frame.actor();
        if (player != null && actor != null) {
            ServerLevel level = level(server, actor.data().getStringOr("OverdubDimension", current.dimension));
            CompoundTag data = actor.data().copy();
            data.remove("UUID");
            try {
                player.load(net.minecraft.world.level.storage.TagValueInput.create(ProblemReporter.DISCARDING, player.registryAccess(), data));
            } catch (Exception error) {
                Flashback.LOGGER.warn("Unable to rewind the state of the overdub player", error);
            }
            player.getInventory().setSelectedSlot(Math.clamp(data.getIntOr("SelectedItemSlot", 0), 0, 8));
            player.teleportTo(level == null ? player.level() : level, actor.x(), actor.y(), actor.z(), Set.of(), actor.yaw(), actor.pitch(), true);
            player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            player.fallDistance = 0;
            player.onUpdateAbilities();
            player.resetSentInfo();
            player.inventoryMenu.sendAllDataToRemote();
            player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket(player.getInventory().getSelectedSlot()));
            player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket(player.getId(), player.getDeltaMovement()));
            return new net.minecraft.world.phys.Vec3(actor.x(), actor.y(), actor.z());
        }
        return null;
    }

    private static @org.jetbrains.annotations.Nullable ServerLevel level(MinecraftServer server, String dimension) {
        net.minecraft.resources.Identifier identifier = net.minecraft.resources.Identifier.tryParse(dimension);
        return identifier == null ? null : server.getLevel(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION, identifier));
    }

    public static OverdubTake finish() {
        Session current = session;
        if (current == null) {
            throw new IllegalStateException("No overdub is recording");
        }
        if (current.frames.isEmpty()) {
            throw new IllegalStateException("The overdub has not recorded a game tick yet");
        }
        session = null;
        return new OverdubTake(current.replayUuid, current.id, current.profile.id(), current.name,
            current.startTick, current.createdAtMillis, current.dimension, current.profile, current.replacedPlayer,
            current.frames);
    }

    /**
     * Server thread: ends the take for another attempt in this world. The world stops, and the session stays open
     * without recording, so whatever still changes while the take is saved can be put back by {@link #restartHeld}.
     */
    public static OverdubTake finishHoldingWorld() {
        Session current = session;
        if (current == null) {
            throw new IllegalStateException("No overdub is recording");
        }
        if (current.frames.isEmpty()) {
            throw new IllegalStateException("The overdub has not recorded a game tick yet");
        }
        current.server.tickRateManager().setFrozen(true);
        current.holding = true;
        return new OverdubTake(current.replayUuid, current.id, current.profile.id(), current.name,
            current.startTick, current.createdAtMillis, current.dimension, current.profile, current.replacedPlayer,
            current.frames);
    }

    public static boolean isHoldingWorld() {
        Session current = session;
        return current != null && current.holding;
    }

    public record Restarted(ServerPlayer player, net.minecraft.world.phys.Vec3 position) {}

    /**
     * Server thread: puts the world and the player back to frame zero of the held take and starts recording the next
     * attempt. Null when this world can't be put back (the player died, too many blocks changed); nothing was
     * restored then and the caller goes the long way through the replay.
     */
    public static @org.jetbrains.annotations.Nullable Restarted restartHeld(MinecraftServer server,
            com.moulberry.flashback.worldexport.ReplayWorldSnapshot.StartState start, String name, net.minecraft.world.level.GameType gameType) {
        Session current = session;
        if (current == null || !current.holding || current.server != server || current.originals.size() >= MAX_ORIGINALS) return null;
        ServerPlayer player = server.getPlayerList().getPlayer(current.playerUuid);
        if (player == null || player.isRemoved() || player.isDeadOrDying()) return null;
        player.closeContainer();
        player.stopRiding();
        net.minecraft.world.phys.Vec3 position = rewind(server, Integer.MAX_VALUE);
        if (position == null) return null;
        com.moulberry.flashback.worldexport.ReplayWorldExporter.restoreStart(server, start, OverdubGhosts::isGhost);
        if (start.playerVehicle() != null && player.level().getEntity(start.playerVehicle()) instanceof Entity vehicle) {
            player.startRiding(vehicle, true, false);
        }
        if (player.gameMode() != gameType) player.setGameMode(gameType);
        session = null;
        start(player, current.replayUuid, current.startTick, name, current.replacedPlayer, current.profile);
        return new Restarted(player, position);
    }

    public static void cancel() {
        Session current = session;
        session = null;
        // A held one already belongs to the take that is being saved
        if (current != null && !current.holding) current.frames.discard();
    }

    private record BlockKey(String dimension, long position) {}
    private record Original(net.minecraft.world.level.block.state.BlockState state, @org.jetbrains.annotations.Nullable CompoundTag blockEntity) {}
    // Blocks remembered for rewinding; a take that digs out more than this can't put the rest back
    private static final int MAX_ORIGINALS = 1_000_000;
    private record ClientAnimation(int serverTick, String dimension, FlashbackOverdubAnimation animation,
                                   @org.jetbrains.annotations.Nullable CompoundTag gui) {}
    /** In an actor frame's data: the screen the player had open in that frame ({@code PlayerGuiState#toNbt}). */
    public static final String GUI_KEY = "OverdubGui";
    // In frame data; takes saved before these existed simply don't have them
    public static final String SOUNDS_KEY = "OverdubSounds";
    public static final String MODEL_PARTS_KEY = "OverdubModelParts";
    public static final String LEFT_HANDED_KEY = "OverdubLeftHanded";
    public static final String ARROWS_KEY = "OverdubArrows";
    public static final String STINGERS_KEY = "OverdubStingers";
    public static final String SPIN_KEY = "OverdubSpin";
    public static final String VEHICLE_KEY = "OverdubVehicle";
    public static final String HEAD_YAW_KEY = "OverdubHeadYaw";
    public static final String BODY_YAW_KEY = "OverdubBodyYaw";
    private static final double EFFECT_RADIUS_SQUARED = 64.0 * 64.0;
    private static final int MAX_SOUNDS_PER_FRAME = 32;
    private static final int MAX_EFFECTS_PER_FRAME = 48;

    private static final class Session {
        final MinecraftServer server;
        final UUID playerUuid;
        final UUID replayUuid;
        final UUID id = UUID.randomUUID();
        final int startTick;
        final String name;
        final UUID replacedPlayer;
        final GameProfile profile;
        final String dimension;
        final long createdAtMillis = System.currentTimeMillis();
        final OverdubFrames frames;
        // Estimated size of each frame, and of the ones that are only in memory (server thread)
        final it.unimi.dsi.fastutil.longs.LongArrayList frameBytes = new it.unimi.dsi.fastutil.longs.LongArrayList();
        long estimatedBytes;
        int writtenFrames;
        final Map<BlockKey, ServerLevel> dirtyBlocks = new LinkedHashMap<>();
        final Set<UUID> trackedEntities = new HashSet<>();
        final Map<UUID, CompoundTag> previousEntityData = new HashMap<>();
        final Map<BlockKey, Original> originals = new HashMap<>();
        CompoundTag previousActorData;
        // Sounds of the tick being simulated, saved with its frame (server thread)
        final List<CompoundTag> pendingSounds = new ArrayList<>();
        final List<CompoundTag> pendingEffects = new ArrayList<>();
        final Set<UUID> seenBolts = new HashSet<>();
        volatile ClientAnimation clientAnimation;
        volatile int tickCount;
        // Finished, waiting to be saved before the next attempt starts in the same world
        volatile boolean holding;

        Session(MinecraftServer server, UUID playerUuid, UUID replayUuid, int startTick, String name,
                UUID replacedPlayer, GameProfile profile, String dimension) {
            this.server = server;
            this.playerUuid = playerUuid;
            this.replayUuid = replayUuid;
            this.startTick = startTick;
            this.name = name;
            this.replacedPlayer = replacedPlayer;
            this.profile = profile;
            this.dimension = dimension;
            try {
                this.frames = OverdubStore.record(replayUuid, this.id, profile, name, startTick, this.createdAtMillis, dimension, replacedPlayer);
            } catch (java.io.IOException exception) {
                throw new java.io.UncheckedIOException("Unable to write the take to the disk", exception);
            }
        }
    }
}
