package com.moulberry.flashback.overdub;

import com.mojang.authlib.GameProfile;
import net.minecraft.nbt.CompoundTag;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The immutable recording shared by the real game and concurrent replay playback.
 * A take without an actor ({@code actorUuid} and {@code profile} null) only carries blocks and entities,
 * the scene manager uses those for the parts of a scene that can be switched off separately.
 */
public record OverdubTake(UUID replayUuid, UUID id, @Nullable UUID actorUuid, String name, int startTick,
                          long createdAtMillis, String dimension, @Nullable GameProfile profile,
                          @Nullable UUID replacedPlayer, List<Frame> frames) {
    public static final int MAX_DURATION_TICKS = 20 * 60 * 120;

    public OverdubTake {
        Objects.requireNonNull(replayUuid);
        Objects.requireNonNull(id);
        Objects.requireNonNull(dimension);
        name = Objects.requireNonNull(name).strip();
        if (name.isEmpty() || name.length() > 128 || startTick < 0 || startTick > Integer.MAX_VALUE - MAX_DURATION_TICKS) {
            throw new IllegalArgumentException("Invalid overdub name or start tick");
        }
        // Frames in a file are checked as they are read, a long take is never all in memory
        boolean paged = frames instanceof OverdubFrames;
        if (!paged) frames = List.copyOf(frames);
        if (frames.isEmpty() || frames.size() > MAX_DURATION_TICKS) {
            throw new IllegalArgumentException("Invalid overdub duration");
        }
        boolean hasActor = profile != null;
        if (hasActor) {
            if (!profile.id().equals(actorUuid) || profile.id().equals(replacedPlayer)) {
                throw new IllegalArgumentException("The overdub actor needs its own identity");
            }
        } else if (actorUuid != null || replacedPlayer != null) {
            throw new IllegalArgumentException("A take without an actor can't have an actor identity");
        }
        for (int i = 0; i < (paged ? 0 : frames.size()); i++) {
            Frame frame = frames.get(i);
            if (frame.tick() != i) {
                throw new IllegalArgumentException("Overdub frames must be consecutive");
            }
            if ((frame.actor() != null) != hasActor) {
                throw new IllegalArgumentException("Every frame needs an actor exactly when the take has one");
            }
        }
    }

    public boolean hasActor() {
        return this.profile != null;
    }

    public int durationTicks() {
        return this.frames.size();
    }

    /** Small editable reference persisted in the editor scene; the recording stays in a sidecar. */
    public static final class Reference {
        public UUID id;
        public String name;
        public int startTick;
        public int durationTicks;
        public UUID replacedPlayer;
        public boolean enabled = true;
        public UUID actorUuid;
        // Set when the take is one part of a scene from the scene manager, all parts share the scene id
        public UUID sceneId;
        public String sceneName;
        public String scenePart;
        // Normally the last frame stays in the replay, this makes the take vanish once it ends instead
        public boolean hideAfterEnd;
        // The clip on the timeline (an Overdub keyframe with the same slot) decides when and whether this take plays
        public UUID slot;
        public boolean onTimeline;
        // After the last frame the character of the take leaves; a taken-over player continues as recorded
        public boolean actorLeavesAfterEnd;
        // The clip was made shorter: only this many ticks of the recording play (0: all of it)
        public int playTicks;
        // The left edge of the clip was dragged in: this many frames at the start of the recording are skipped
        public int skipTicks;
        // How the clip changes what the take shows, taken over from it on every tick
        public transient OverdubTweak tweak = OverdubTweak.NONE;

        public Reference() {}

        /** A clip owns its attempts. From the standalone recorder, only taking over the same player implies a retake. */
        public boolean isPreviousAttempt(@Nullable UUID clipSlot, int tick, @Nullable UUID target) {
            if (this.sceneId != null) return false;
            return clipSlot != null ? clipSlot.equals(this.slot)
                : target != null && tick == this.startTick && target.equals(this.replacedPlayer);
        }

        public Reference(OverdubTake take) {
            this.id = take.id();
            this.name = take.name();
            this.startTick = take.startTick();
            this.durationTicks = take.durationTicks();
            this.replacedPlayer = take.replacedPlayer();
            this.actorUuid = take.actorUuid();
        }

        public Reference copy() {
            Reference copy = new Reference();
            copy.id = this.id;
            copy.name = this.name;
            copy.startTick = this.startTick;
            copy.durationTicks = this.durationTicks;
            copy.replacedPlayer = this.replacedPlayer;
            copy.enabled = this.enabled;
            copy.actorUuid = this.actorUuid;
            copy.sceneId = this.sceneId;
            copy.sceneName = this.sceneName;
            copy.scenePart = this.scenePart;
            copy.hideAfterEnd = this.hideAfterEnd;
            copy.slot = this.slot;
            copy.onTimeline = this.onTimeline;
            copy.actorLeavesAfterEnd = this.actorLeavesAfterEnd;
            copy.playTicks = this.playTicks;
            copy.skipTicks = this.skipTicks;
            copy.tweak = this.tweak;
            return copy;
        }
    }

    /**
     * Entities and reactions are a complete set for this frame; blocks are cumulative changes since the
     * preceding frame.
     */
    public record Frame(int tick, @Nullable ActorFrame actor, List<BlockChange> blocks, List<EntityFrame> entities,
                        List<Reaction> reactions) {
        public Frame {
            blocks = List.copyOf(blocks);
            entities = List.copyOf(entities);
            reactions = List.copyOf(reactions);
        }

        public Frame(int tick, @Nullable ActorFrame actor, List<BlockChange> blocks, List<EntityFrame> entities) {
            this(tick, actor, blocks, entities, List.of());
        }
    }

    /**
     * What the take did to a character of the replay (a player, an actor, the character of an earlier take):
     * hit, it stands this far from where the recording has it; killed, it falls and is gone ({@code deathTime}
     * counts up to {@link GhostAnimation#DEATH_TICKS} and stays there). {@code health} only matters while the
     * take is recorded, for going back in it.
     * <p>{@code placed}: the take overwrites the path of the character from the moment it touched it. The character
     * then stands at {@code x, y, z}, wherever its own recording (the replay, or an earlier take that was moved,
     * trimmed or recorded again since) has it; {@code dx, dy, dz} is how far that was from its path while recording.
     * <p>{@code totemHand}: the take popped the totem of this character, in that hand ({@link #TOTEM_MAIN_HAND} or
     * {@link #TOTEM_OFF_HAND}; 0 while it hasn't). From then on the character no longer holds it.
     */
    public record Reaction(UUID uuid, double dx, double dy, double dz, int hurtTime, int deathTime, float health,
                           boolean placed, double x, double y, double z, int totemHand) {
        public static final int TOTEM_MAIN_HAND = 1, TOTEM_OFF_HAND = 2;

        public Reaction {
            Objects.requireNonNull(uuid);
            if (!Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz) || !Float.isFinite(health)
                || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || hurtTime < 0 || deathTime < 0 || totemHand < 0 || totemHand > TOTEM_OFF_HAND) {
                throw new IllegalArgumentException("Invalid overdub reaction");
            }
            if (!placed) x = y = z = 0;
        }

        /** A take from before totems of the replay's characters could pop. */
        public Reaction(UUID uuid, double dx, double dy, double dz, int hurtTime, int deathTime, float health,
                        boolean placed, double x, double y, double z) {
            this(uuid, dx, dy, dz, hurtTime, deathTime, health, placed, x, y, z, 0);
        }

        /** A take from before paths were overwritten: only the distance from the path is known. */
        public Reaction(UUID uuid, double dx, double dy, double dz, int hurtTime, int deathTime, float health) {
            this(uuid, dx, dy, dz, hurtTime, deathTime, health, false, 0, 0, 0);
        }
    }

    public record ActorFrame(double x, double y, double z, float yaw, float pitch, float headYaw,
                             String pose, boolean onGround, boolean sprinting, boolean crouching,
                             boolean swimming, boolean fallFlying, int hurtTime, int deathTime,
                             int swingTime, boolean swinging, String swingHand, boolean usingItem,
                             String useHand, CompoundTag data) {
        public ActorFrame {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(yaw) || !Float.isFinite(pitch) || !Float.isFinite(headYaw)) {
                throw new IllegalArgumentException("Invalid actor position");
            }
            Objects.requireNonNull(pose);
            Objects.requireNonNull(swingHand);
            Objects.requireNonNull(useHand);
            Objects.requireNonNull(data);
        }
    }

    public record BlockChange(String dimension, long position, CompoundTag state, @Nullable CompoundTag blockEntity) {
        public BlockChange {
            Objects.requireNonNull(dimension);
            Objects.requireNonNull(state);
        }
    }

    /** Serialized entity contains its registered type, original UUID, inventory and type-specific state. */
    public record EntityFrame(String dimension, UUID uuid, CompoundTag data) {
        public EntityFrame {
            Objects.requireNonNull(dimension);
            Objects.requireNonNull(uuid);
            Objects.requireNonNull(data);
        }
    }
}
