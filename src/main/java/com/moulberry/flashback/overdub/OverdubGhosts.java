package com.moulberry.flashback.overdub;

import com.mojang.authlib.GameProfile;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayPlayer;
import com.moulberry.flashback.playback.ReplayServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundRotateHeadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The other players and actors of the replay, shown while a take is recorded. Before the playable world is
 * made the replay runs through the range of the take and everybody's path is sampled; in the playable world
 * mannequins with their skins walk those paths, in step with the recording. They are stand-ins only: the
 * recorder skips them, the real characters come back with the replay.
 * <p>The player of the take can fight them. A hit hurts a stand-in and knocks it off its path like any creature,
 * then it walks back to where the recording has it; with no health left it falls and is gone. What happened to
 * it goes into the take as {@link OverdubTake.Reaction}s, and the replay shows it on the real character: while a
 * character is off its path the take records where it stands and so overwrites its path, also the path of an
 * earlier take.
 * <p>A stand-in stands at the tick of the replay that belongs to the frame being recorded. The client draws it
 * later than that, so on every tick the client is told where the character will be that much later (see
 * {@link #PLACE_LEAD} and {@link #sync}): what the player sees next to their own character while recording is what
 * the replay shows later, and a hit lands where the character is in the replay.
 */
public final class OverdubGhosts {
    // Replay ticks per server tick while sampling, like saving a scene
    private static final int STEP = 10;
    /** How long one server tick may spend on further sampling steps. */
    public static final long SAMPLE_BUDGET_NANOS = 35_000_000L;
    private static final int STALL_LIMIT = 100;
    // A longer range is sampled as far as it goes in this time, but at least this many ticks
    private static final long SAMPLE_LIMIT_NANOS = 10_000_000_000L;
    private static final int SURE_TICKS = 20 * 180;
    private static final EquipmentSlot[] SLOTS = {EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND, EquipmentSlot.HEAD,
        EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
    private static final Set<Pose> POSES = Set.of(Pose.STANDING, Pose.CROUCHING, Pose.SWIMMING, Pose.FALL_FLYING, Pose.SLEEPING);

    /**
     * @param swing 0 none, 1 main hand, 2 off hand; equipment is an index into the path's item sets;
     *              flags are {@link GhostAnimation} flags (hurt, item use, death, invisibility, fire)
     */
    private record Sample(double x, double y, double z, float yaw, float pitch, float headYaw, Pose pose, byte swing, int equipment, int flags,
                          boolean onGround) {}

    private static final class Path {
        final UUID uuid;
        final @Nullable GameProfile profile;
        final EntityType<?> type;
        final Component name;
        final Sample[] samples;
        final List<Tag[]> equipment = new ArrayList<>();
        // Capture side only
        ItemStack[] lastItems;

        Path(LivingEntity source, int ticks) {
            this.uuid = source.getUUID();
            this.profile = source instanceof Player player ? player.getGameProfile() : null;
            this.type = this.profile != null ? EntityTypes.MANNEQUIN : source.getType();
            this.name = source.hasCustomName() ? source.getCustomName() : source.getName();
            this.samples = new Sample[ticks];
        }
    }

    private static final class Capture {
        final ReplayServer server;
        final int startTick;
        final int ticks;
        final String dimension;
        final @Nullable UUID skip;
        final Map<UUID, Path> paths = new LinkedHashMap<>();
        final Map<UUID, Boolean> pendingSwings = new HashMap<>();
        final Set<UUID> pendingHurts = new HashSet<>();
        int next;
        int stalled;
        final long startedAt = System.nanoTime();
        boolean people = true;
        Capture(ReplayServer server, int startTick, int ticks, String dimension, @Nullable UUID skip) {
            this.server = server;
            this.startTick = startTick;
            this.ticks = ticks;
            this.dimension = dimension;
            this.skip = skip;
            this.next = startTick;
        }
    }

    private record Recording(String dimension, int ticks, List<Path> paths) {}

    private record Shown(double x, double y, double z, byte yaw, byte pitch, boolean onGround) {}

    /** A stand-in the player of the take hit: where it is relative to its path, and how it is. */
    private static final class Pushed {
        double dx, dy, dz;
        // Where it stands in the world; known once it was measured (not after going back to an old take's frame)
        double x, y, z;
        boolean located;
        // Off its path: its velocity is the stand-in's own, the game adds knockback to it
        boolean active;
        // After going back in the take it has to be put where it was then
        boolean place;
        int sinceHit;
        int returning;
        // Tick of the take it was killed at, -1 while it lives
        int killedAt = -1;
        int hurtTime;
        int deathTime;
        float health = 20f;
        boolean damaged;
        // The hand whose totem the take popped (OverdubTake.Reaction.TOTEM_*), 0 while it hasn't
        int totemHand;
        // Its own recording ended during the fight: it stays, standing as it was last seen
        @Nullable Sample held;
    }

    private static volatile Capture capture;
    private static volatile Recording recording;
    // Owned by the thread of the playable world
    private static final Map<Path, LivingEntity> spawned = new HashMap<>();
    private static final Map<Path, Integer> shownEquipment = new HashMap<>();
    // What each stand-in shows (GhostAnimation flags) and the tick of the take it showed last
    private static final Map<Path, Integer> shownFlags = new HashMap<>();
    private static final Map<Path, Integer> shownIndex = new HashMap<>();
    // Where the clients were last told each stand-in is
    private static final Map<Path, Shown> shownPlace = new HashMap<>();
    private static final Set<UUID> ghostIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Map<Path, Pushed> pushed = new LinkedHashMap<>();
    // Stand-ins the player of the take hit since the last tick
    private static final Set<UUID> struck = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static int tickedIndex = -1;

    private OverdubGhosts() {}

    public static boolean isCapturing() {
        return capture != null;
    }

    /** Thread of the playable world: who this entity is in the replay; a stand-in is the character it stands for. */
    public static UUID characterOf(Entity entity) {
        if (isGhost(entity)) {
            for (Map.Entry<Path, LivingEntity> entry : spawned.entrySet()) {
                if (entry.getValue() == entity) return entry.getKey().uuid;
            }
        }
        return entity.getUUID();
    }

    public static boolean isGhost(Entity entity) {
        return !ghostIds.isEmpty() && ghostIds.contains(entity.getUUID());
    }

    /** Client ticks a stand-in takes to reach the place it was last sent (vanilla: 3, on top of a packet every 2 ticks). */
    public static final int CLIENT_INTERPOLATION_TICKS = 2;
    /**
     * What is sent at the end of a server tick is on screen during the client tick that is recorded as the next
     * frame. So what a character does (swing, hurt flash, pose, items) is shown one tick of the replay ahead.
     */
    private static final int EVENT_LEAD = 1;
    /**
     * Sliding to a sent place over {@link #CLIENT_INTERPOLATION_TICKS} ticks trails a moving stand-in by one tick
     * more. The clients are told the place this many ticks ahead, while on the server the stand-in stays where the
     * character is at the frame being recorded (arrows and knockback need that). Measured by
     * tools/devtests/overdub-hit-sync.py: without it the stand-in is drawn 2.00 ticks behind the replay.
     */
    private static final int PLACE_LEAD = EVENT_LEAD + CLIENT_INTERPOLATION_TICKS - 1;

    /** Any thread. Sampling starts on the next replay server tick and ends with the replay back at startTick. */
    public static void startCapture(ReplayServer server, int startTick, int ticks, String dimension, @Nullable UUID skip) {
        startCapture(server, startTick, ticks, dimension, skip, true);
    }

    /** @param people false: only what scenes change in the world is sampled, nobody gets a stand-in */
    public static void startCapture(ReplayServer server, int startTick, int ticks, String dimension, @Nullable UUID skip, boolean people) {
        recording = null;
        Capture started = new Capture(server, startTick, Math.clamp(ticks, 1, OverdubTake.MAX_DURATION_TICKS), dimension, skip);
        started.people = people;
        capture = started;
    }

    public static void clear() {
        capture = null;
        recording = null;
        ghostIds.clear();
        // The mannequins die with their temporary world
        spawned.clear();
        shownEquipment.clear();
        shownFlags.clear();
        shownIndex.clear();
        shownPlace.clear();
        pushed.clear();
        struck.clear();
        tickedIndex = -1;
    }

    /**
     * Whether an entity takes this damage. Stand-ins only take what the player of the take does to them: the
     * recording already decided what fire, falls and mobs did to the character.
     */
    public static boolean allowDamage(Entity entity, DamageSource source) {
        if (ghostIds.isEmpty() || !isGhost(entity)) return true;
        if (!(source.getEntity() instanceof Player)) return false;
        struck.add(entity.getUUID());
        return true;
    }

    /** Thread of the playable world: the totem in this hand of a stand-in popped, it stays gone for the rest of the take. */
    public static void totemPopped(LivingEntity ghost, InteractionHand hand) {
        for (Map.Entry<Path, LivingEntity> entry : spawned.entrySet()) {
            if (entry.getValue() != ghost) continue;
            Pushed push = pushed.computeIfAbsent(entry.getKey(), path -> new Pushed());
            push.totemHand = hand == InteractionHand.OFF_HAND ? OverdubTake.Reaction.TOTEM_OFF_HAND : OverdubTake.Reaction.TOTEM_MAIN_HAND;
            push.health = ghost.getHealth();
            push.damaged = true;
            return;
        }
    }

    private static boolean totemGone(@Nullable Pushed push, EquipmentSlot slot, ItemStack stack) {
        if (push == null || push.totemHand == 0 || !stack.is(net.minecraft.world.item.Items.TOTEM_OF_UNDYING)) return false;
        return slot == (push.totemHand == OverdubTake.Reaction.TOTEM_OFF_HAND ? EquipmentSlot.OFFHAND : EquipmentSlot.MAINHAND);
    }

    /**
     * Thread of the playable world, after {@link #tick}: what the take did to the characters of the replay, for
     * the frame being recorded.
     */
    public static List<OverdubTake.Reaction> reactions() {
        if (pushed.isEmpty()) return List.of();
        List<OverdubTake.Reaction> reactions = new ArrayList<>();
        for (Map.Entry<Path, Pushed> entry : pushed.entrySet()) {
            Pushed push = entry.getValue();
            boolean killed = push.killedAt >= 0;
            if (!killed && !push.active && push.hurtTime <= 0 && !push.damaged && push.totemHand == 0 && push.held == null) continue;
            boolean moved = killed || push.active;
            // Off its path the take says where the character is: its path is overwritten from the hit on
            boolean placed = moved && push.located;
            reactions.add(new OverdubTake.Reaction(entry.getKey().uuid, moved ? push.dx : 0, moved ? push.dy : 0, moved ? push.dz : 0,
                Math.max(0, push.hurtTime), killed ? Math.max(1, push.deathTime) : 0, killed ? 0 : push.health,
                placed, push.x, push.y, push.z, push.totemHand));
        }
        return reactions;
    }

    /**
     * Thread of the playable world: the take went back to a frame with these reactions. Everybody is again as
     * hurt and as far off the path as then; whoever was killed later lives.
     */
    public static void restore(List<OverdubTake.Reaction> reactions) {
        Recording current = recording;
        if (current == null) return;
        Map<UUID, OverdubTake.Reaction> byCharacter = new HashMap<>();
        for (OverdubTake.Reaction reaction : reactions) byCharacter.put(reaction.uuid(), reaction);
        struck.clear();
        for (Path path : current.paths) {
            OverdubTake.Reaction reaction = byCharacter.get(path.uuid);
            LivingEntity ghost = spawned.get(path);
            boolean had = pushed.remove(path) != null;
            if (reaction == null) {
                // Untouched at that moment: a fresh stand-in on the path
                if (had && ghost != null) {
                    ghost.discard();
                    forget(path);
                }
                continue;
            }
            Pushed push = new Pushed();
            pushed.put(path, push);
            push.dx = reaction.dx();
            push.dy = reaction.dy();
            push.dz = reaction.dz();
            push.x = reaction.x();
            push.y = reaction.y();
            push.z = reaction.z();
            push.located = reaction.placed();
            push.totemHand = reaction.totemHand();
            // Its hands are set again: a totem popped after this moment is back, an earlier one stays gone
            shownEquipment.remove(path);
            if (reaction.totemHand() == 0 && ghost != null) ghost.removeAllEffects();
            if (reaction.deathTime() > 0) {
                // Already killed then; a fall that was half done isn't played again
                push.killedAt = 0;
                push.deathTime = GhostAnimation.DEATH_TICKS;
                push.health = 0;
                if (ghost != null) {
                    ghost.discard();
                    forget(path);
                }
                continue;
            }
            push.health = reaction.health();
            push.damaged = true;
            push.active = reaction.dx() != 0 || reaction.dy() != 0 || reaction.dz() != 0;
            push.place = push.active;
            push.sinceHit = GhostReaction.RETURN_DELAY;
            if (ghost != null && ghost.isDeadOrDying()) {
                ghost.discard();
                forget(path);
            } else if (ghost != null) {
                ghost.setHealth(Math.clamp(push.health, 1f, ghost.getMaxHealth()));
                ghost.hurtTime = 0;
                ghost.setDeltaMovement(Vec3.ZERO);
            }
        }
    }

    /** Replay server thread, before the replay decides which tick it moves to. */
    public static void drive(ReplayServer server) {
        Capture current = capture;
        if (current == null || current.server != server) return;
        server.replayPaused = true;
        int end = current.startTick + current.ticks - 1;
        server.jumpToTick = current.next == current.startTick ? current.startTick : Math.min(end, current.next - 1 + STEP);
        if (++current.stalled > STALL_LIMIT) finish(current, server);
    }

    /** Replay server thread: sampling goes on and its last step moved the replay (a frozen one waits for the next tick). */
    public static boolean keepSampling(ReplayServer server) {
        Capture current = capture;
        return current != null && current.server == server && current.stalled == 0;
    }

    public static void noteSwing(@Nullable Entity entity, boolean offHand) {
        Capture current = capture;
        if (current != null && entity != null) current.pendingSwings.put(entity.getUUID(), offHand);
    }

    /** The replay showed this character getting hurt (hurt animation or damage event). */
    public static void noteHurt(@Nullable Entity entity) {
        Capture current = capture;
        if (current != null && entity != null) current.pendingHurts.add(entity.getUUID());
    }

    /** Replay server thread, after the replay and its layers reached {@code currentTick}. */
    public static void afterReplayTick(ReplayServer server, int currentTick) {
        Capture current = capture;
        if (current == null || current.server != server) return;
        try {
            int end = current.startTick + current.ticks - 1;
            if (currentTick < current.startTick || currentTick > end) return;
            if (currentTick >= current.next) {
                // Ticks the replay skipped repeat what is there now, so every tick has a sample
                for (int tick = current.next; tick <= currentTick; tick++) sample(current, server, tick - current.startTick, tick == currentTick);
                current.next = currentTick + 1;
                current.stalled = 0;
                current.pendingSwings.clear();
                current.pendingHurts.clear();
            }
            if (current.next > end || current.next - current.startTick >= SURE_TICKS
                && System.nanoTime() - current.startedAt > SAMPLE_LIMIT_NANOS) finish(current, server);
        } catch (RuntimeException exception) {
            Flashback.LOGGER.error("Unable to sample the replay for an overdub", exception);
            finish(current, server);
        }
    }

    private static void finish(Capture current, ReplayServer server) {
        if (capture != current) return;
        int sampled = Math.clamp(current.next - current.startTick, 1, current.ticks);
        Flashback.LOGGER.info("Sampled the others for {} of {} ticks", sampled, current.ticks);
        recording = new Recording(current.dimension, sampled, List.copyOf(current.paths.values()));
        capture = null;
        server.replayPaused = true;
        server.jumpToTick = current.startTick;
    }

    private static void sample(Capture current, ReplayServer server, int index, boolean last) {
        if (!current.people) return;
        ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, Identifier.parse(current.dimension)));
        if (level == null) return;
        for (Entity entity : level.getAllEntities()) {
            if (!(entity instanceof LivingEntity player) || entity instanceof ReplayPlayer || entity.isRemoved() || entity.isSpectator()) continue;
            if (!(entity instanceof Player)) continue;
            UUID uuid = player.getUUID();
            if (uuid.equals(current.skip) || server.getEditorState().isEntityHidden(player)) continue;
            Path path = current.paths.computeIfAbsent(uuid, ignored -> new Path(player, current.ticks));
            ItemStack[] items = new ItemStack[SLOTS.length];
            boolean changed = path.lastItems == null;
            for (int i = 0; i < SLOTS.length; i++) {
                items[i] = player.getItemBySlot(SLOTS[i]);
                if (!changed && !ItemStack.matches(items[i], path.lastItems[i])) changed = true;
            }
            if (changed) {
                Tag[] encoded = new Tag[SLOTS.length];
                var ops = server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
                for (int i = 0; i < SLOTS.length; i++) {
                    path.lastItems = path.lastItems == null ? new ItemStack[SLOTS.length] : path.lastItems;
                    path.lastItems[i] = items[i].copy();
                    encoded[i] = items[i].isEmpty() ? null : ItemStack.OPTIONAL_CODEC.encodeStart(ops, items[i]).result().orElse(null);
                }
                path.equipment.add(encoded);
            }
            Boolean swing = current.pendingSwings.get(uuid);
            if (swing == null && player.swinging && player.swingTime == 0) swing = player.swingingArm == InteractionHand.OFF_HAND;
            Pose pose = POSES.contains(player.getPose()) ? player.getPose() : Pose.STANDING;
            // A hurt flash belongs to the tick it happened on, not to the ticks the replay skipped before it
            int flags = GhostAnimation.flags(last && (current.pendingHurts.contains(uuid) || player.hurtTime == 10), player.isUsingItem(),
                player.getUsedItemHand() == InteractionHand.OFF_HAND, player.isDeadOrDying() || player.deathTime > 0, player.isInvisible(), player.isOnFire());
            Sample sample = new Sample(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot(),
                player.getYHeadRot(), pose, swing == null ? 0 : (byte) (swing ? 2 : 1), path.equipment.size() - 1, flags, player.onGround());
            // Somebody who stands still for long takes no more memory
            path.samples[index] = index > 0 && sample.equals(path.samples[index - 1]) ? path.samples[index - 1] : sample;
        }
    }

    /** Thread of the playable world, once per server tick. {@code index} is the tick of the take being recorded. */
    public static void tick(MinecraftServer server, int index) {
        Recording current = recording;
        if (current == null) return;
        Identifier id = Identifier.tryParse(current.dimension);
        ServerLevel level = id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
        if (level == null) return;
        // After the sampled range everybody stays where they were last seen
        int at = Math.clamp(index, 0, current.ticks - 1);
        boolean moving = index < current.ticks;
        // A new tick of the take; a paused or counting-down world repeats the same one
        boolean advanced = index != tickedIndex;
        tickedIndex = index;
        // While the take runs the client is shown ahead what it draws late; a world that stands still shows the tick itself
        int eventAt = advanced ? Math.clamp(index + EVENT_LEAD, 0, current.ticks - 1) : at;
        int aheadAt = advanced ? Math.clamp(index + PLACE_LEAD, 0, current.ticks - 1) : at;
        for (Path path : current.paths) {
            // What the character does, where it is at this frame, and where the clients are told it is
            Sample sample = path.samples[eventAt];
            Sample place = path.samples[at] == null ? sample : path.samples[at];
            Sample ahead = path.samples[aheadAt] == null ? place : path.samples[aheadAt];
            LivingEntity ghost = spawned.get(path);
            Pushed push = pushed.get(path);
            if (push != null && push.killedAt < 0) {
                // Someone the player of the take is fighting doesn't walk out of the fight when its recording ends
                if (sample != null) {
                    push.held = null;
                } else {
                    if (push.held == null) push.held = lastAlive(path, eventAt);
                    sample = push.held;
                    if (place == null) place = sample;
                    if (ahead == null) ahead = place;
                }
            }
            if (push != null && push.killedAt >= 0) {
                // The player of the take killed it: it falls where it stood and doesn't come back
                if (ghost != null && ghost.isRemoved()) {
                    forget(path);
                    ghost = null;
                }
                if (ghost == null) {
                    push.deathTime = GhostAnimation.DEATH_TICKS;
                    push.hurtTime = 0;
                } else {
                    push.deathTime = Math.clamp(ghost.deathTime, 1, GhostAnimation.DEATH_TICKS);
                    push.hurtTime = ghost.hurtTime;
                    if (place != null) offset(push, ghost, place);
                }
                continue;
            }
            if (ghost != null && ghost.isRemoved()) {
                // A stand-in that finished dying is gone, like the character
                forget(path);
                ghost = null;
            }
            Integer lastIndex = shownIndex.get(path);
            boolean event = moving && (lastIndex == null || lastIndex != index);
            GhostAnimation.Step step = null;
            if (sample != null) {
                int deadFor = GhostAnimation.deadFor(i -> path.samples[i] == null ? -1 : path.samples[i].flags(), eventAt);
                step = GhostAnimation.step(ghost == null ? -1 : shownFlags.getOrDefault(path, -1), sample.flags(), deadFor, event);
                if (step.revive() && ghost != null) {
                    // Alive again (respawned, or the take was rewound): a fresh stand-in instead of the falling one
                    ghost.discard();
                    forget(path);
                    ghost = null;
                    pushed.remove(path);
                    push = null;
                    step = GhostAnimation.step(-1, sample.flags(), deadFor, event);
                }
            }
            if (sample == null || step.hide()) {
                if (ghost != null) {
                    ghost.discard();
                    forget(path);
                }
                pushed.remove(path);
                continue;
            }
            try {
                if (ghost == null) {
                    ghost = spawn(level, path, place);
                    if (ghost == null) continue;
                    spawned.put(path, ghost);
                    shownEquipment.remove(path);
                    if (push != null && push.damaged) ghost.setHealth(Math.clamp(push.health, 1f, ghost.getMaxHealth()));
                }
                boolean struckNow = struck.remove(ghost.getUUID());
                if (ghost.isDeadOrDying() && (sample.flags() & GhostAnimation.DEAD) == 0) {
                    // Dead although the recording has it alive: the player of the take killed it
                    if (push == null) pushed.put(path, push = new Pushed());
                    push.killedAt = index;
                    push.active = false;
                    push.health = 0;
                    push.hurtTime = ghost.hurtTime;
                    push.deathTime = Math.clamp(ghost.deathTime, 1, GhostAnimation.DEATH_TICKS);
                    offset(push, ghost, place);
                    ghost.stopUsingItem();
                    ghost.setDeltaMovement(Vec3.ZERO);
                    sound(level, ghost, SoundEvents.PLAYER_DEATH);
                    continue;
                }
                if (struckNow && ghost.getDeltaMovement().lengthSqr() > 1.0E-4) {
                    // Knocked off its path; the knockback is in its velocity
                    if (push == null) pushed.put(path, push = new Pushed());
                    push.active = true;
                    push.sinceHit = 0;
                    push.returning = 0;
                }
                if (push != null && push.active) {
                    if (push.place) {
                        ghost.snapTo(place.x() + push.dx, place.y() + push.dy, place.z() + push.dz, place.yaw(), place.pitch());
                        push.place = false;
                    }
                    if (advanced) stepPushed(ghost, place, push);
                    ghost.setYRot(place.yaw());
                    ghost.setXRot(place.pitch());
                }
                if (push == null || !push.active) {
                    ghost.snapTo(place.x(), place.y(), place.z(), place.yaw(), place.pitch());
                    ghost.setDeltaMovement(Vec3.ZERO);
                    // Knockback only lifts what stands on the ground
                    ghost.setOnGround(place.onGround());
                }
                // The client turns the head at once, the body with the place
                ghost.setYHeadRot(sample.headYaw());
                ghost.setYBodyRot(place.yaw());
                if (push == null && (ghost.hurtTime > 0 || ghost.getHealth() < ghost.getMaxHealth())) pushed.put(path, push = new Pushed());
                if (push != null) {
                    if (ghost.hurtTime > push.hurtTime) sound(level, ghost, SoundEvents.PLAYER_HURT);
                    push.hurtTime = ghost.hurtTime;
                    push.health = ghost.getHealth();
                    push.damaged = ghost.getHealth() < ghost.getMaxHealth();
                }
                if (ghost.getPose() != sample.pose()) ghost.setPose(sample.pose());
                if (event && sample.swing() != 0) ghost.swing(sample.swing() == 2 ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND, true);
                Integer shown = shownEquipment.get(path);
                if (sample.equipment() >= 0 && (shown == null || shown != sample.equipment())) {
                    shownEquipment.put(path, sample.equipment());
                    Tag[] items = path.equipment.get(sample.equipment());
                    var ops = server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
                    for (int i = 0; i < SLOTS.length; i++) {
                        ItemStack stack = items[i] == null ? ItemStack.EMPTY
                            : ItemStack.OPTIONAL_CODEC.parse(ops, items[i]).result().orElse(ItemStack.EMPTY);
                        ghost.setItemSlot(SLOTS[i], totemGone(push, SLOTS[i], stack) ? ItemStack.EMPTY : stack);
                    }
                }
                animate(level, ghost, step);
                shownFlags.put(path, sample.flags());
                shownIndex.put(path, index);
                sync(level, path, ghost, place, ahead);
            } catch (RuntimeException exception) {
                Flashback.LOGGER.warn("Unable to show {} while recording an overdub", path.name.getString(), exception);
                path.samples[at] = null;
                path.samples[eventAt] = null;
            }
        }
    }

    /** The character at rest as it was last seen before {@code index}; null when it was dead by then or never there. */
    private static @Nullable Sample lastAlive(Path path, int index) {
        for (int i = Math.min(index, path.samples.length - 1); i >= 0; i--) {
            Sample sample = path.samples[i];
            if (sample == null) continue;
            if ((sample.flags() & GhostAnimation.DEAD) != 0) return null;
            int flags = sample.flags() & ~(GhostAnimation.HURT | GhostAnimation.USING | GhostAnimation.USE_OFF_HAND);
            return new Sample(sample.x(), sample.y(), sample.z(), sample.yaw(), sample.pitch(), sample.headYaw(), sample.pose(),
                (byte) 0, sample.equipment(), flags, sample.onGround());
        }
        return null;
    }

    private static void offset(Pushed push, LivingEntity ghost, Sample sample) {
        push.dx = ghost.getX() - sample.x();
        push.dy = ghost.getY() - sample.y();
        push.dz = ghost.getZ() - sample.z();
        push.x = ghost.getX();
        push.y = ghost.getY();
        push.z = ghost.getZ();
        push.located = true;
    }

    /**
     * Tells the clients where a stand-in is, on the tick it was put there. The entity tracker would only send it
     * during the next tick, and for a mannequin only on every second one: the stand-ins then ran several ticks
     * behind the take and moved in steps.
     * <p>The clients are told the place {@code ahead} instead of {@code place}, the tick the stand-in stands at: it
     * is moved as far as the character will go in between (a stand-in knocked off its path keeps its distance from
     * it). The tracker is left with nothing to send: it would put the stand-in back where it really is.
     */
    private static void sync(ServerLevel level, Path path, LivingEntity ghost, Sample place, Sample ahead) {
        ChunkMap.TrackedEntity tracked = level.getChunkSource().chunkMap.entityMap.get(ghost.getId());
        if (tracked == null) return;
        ServerEntity sent = tracked.serverEntity;
        Vec3 position = ghost.position().add(ahead.x() - place.x(), ahead.y() - place.y(), ahead.z() - place.z());
        float yaw = ghost.getYRot() + Mth.wrapDegrees(ahead.yaw() - place.yaw());
        float pitch = ghost.getXRot() + ahead.pitch() - place.pitch();
        Shown shown = new Shown(position.x, position.y, position.z, Mth.packDegrees(yaw), Mth.packDegrees(pitch), ghost.onGround());
        if (!shown.equals(shownPlace.put(path, shown))) {
            tracked.sendToTrackingPlayers(new ClientboundEntityPositionSyncPacket(ghost.getId(),
                new PositionMoveRotation(position, ghost.getDeltaMovement(), yaw, pitch), ghost.onGround()));
        }
        sent.positionCodec.setBase(ghost.trackingPosition());
        sent.lastSentYRot = Mth.packDegrees(ghost.getYRot());
        sent.lastSentXRot = Mth.packDegrees(ghost.getXRot());
        sent.wasOnGround = ghost.onGround();
        sent.teleportDelay = 0;
        byte head = Mth.packDegrees(ghost.getYHeadRot());
        if (head != sent.lastSentYHeadRot) {
            tracked.sendToTrackingPlayers(new ClientboundRotateHeadPacket(ghost, head));
            sent.lastSentYHeadRot = head;
        }
    }

    /** Stand-ins are silent (no footsteps, no splashes); what the player of the take does to them is heard. */
    private static void sound(ServerLevel level, LivingEntity ghost, SoundEvent sound) {
        level.playSound(null, ghost.getX(), ghost.getY(), ghost.getZ(), sound, SoundSource.PLAYERS, 1f, 1f);
    }

    /**
     * One tick of a stand-in that was knocked off its path: it flies and falls like any creature, measured from
     * where the recording has it now, then walks back there.
     */
    private static void stepPushed(LivingEntity ghost, Sample sample, Pushed push) {
        Vec3 velocity = ghost.getDeltaMovement();
        double wantX = push.dx + velocity.x, wantZ = push.dz + velocity.z;
        boolean returning = GhostReaction.returning(push.sinceHit, ghost.onGround());
        if (returning) {
            double[] closer = GhostReaction.approach(wantX, wantZ, GhostReaction.RETURN_SPEED);
            wantX = closer[0];
            wantZ = closer[1];
            push.returning++;
        }
        boolean throughBlocks = push.returning > GhostReaction.GIVE_UP;
        double moveX = sample.x() + wantX - ghost.getX(), moveZ = sample.z() + wantZ - ghost.getZ();
        if (throughBlocks) {
            double moveY = Math.clamp(sample.y() - ghost.getY(), -0.5, 0.5);
            ghost.setPos(ghost.getX() + moveX, ghost.getY() + moveY, ghost.getZ() + moveZ);
            ghost.setDeltaMovement(Vec3.ZERO);
        } else {
            ghost.move(MoverType.SELF, new Vec3(moveX, velocity.y, moveZ));
            boolean ground = ghost.onGround();
            double vx = velocity.x, vy = velocity.y, vz = velocity.z;
            if (ghost.horizontalCollision) {
                vx = 0;
                vz = 0;
            }
            if (ghost.verticalCollision) vy = 0;
            vy = (vy - 0.08) * 0.98;
            // Something in the way back: over it, like any mob
            if (returning && ground && ghost.horizontalCollision) vy = 0.42;
            double friction = ground ? 0.546 : 0.91;
            ghost.setDeltaMovement(vx * friction, vy, vz * friction);
        }
        ghost.resetFallDistance();
        offset(push, ghost, sample);
        push.sinceHit++;
        if (returning && GhostReaction.rejoins(push.dx, push.dy, push.dz, throughBlocks)) {
            push.active = false;
            push.dx = push.dy = push.dz = 0;
        }
    }

    private static void forget(Path path) {
        LivingEntity ghost = spawned.remove(path);
        if (ghost != null) {
            ghostIds.remove(ghost.getUUID());
            struck.remove(ghost.getUUID());
        }
        shownEquipment.remove(path);
        shownFlags.remove(path);
        shownIndex.remove(path);
        shownPlace.remove(path);
    }

    /** Hurt flash, item use, death, invisibility and fire of the character, on its stand-in. */
    private static void animate(ServerLevel level, LivingEntity ghost, GhostAnimation.Step step) {
        if (step.hurt()) {
            var packet = new ClientboundHurtAnimationPacket(ghost.getId(), 0);
            for (ServerPlayer player : level.players()) player.connection.send(packet);
        }
        InteractionHand hand = step.offHand() ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        if (step.stopUse()) ghost.stopUsingItem();
        if (step.startUse() && !ghost.getItemInHand(hand).isEmpty()) ghost.startUsingItem(hand);
        if (ghost.isUsingItem()) {
            // The replay decides when the use ends: food is never eaten up, a bow never lets go by itself
            ghost.useItemRemaining = Math.max(ghost.useItemRemaining, 72000);
        }
        if (step.die()) {
            ghost.stopUsingItem();
            ghost.setHealth(0);
        }
        if (ghost.isInvisible() != step.invisible()) ghost.setInvisible(step.invisible());
        if (step.burning()) ghost.setRemainingFireTicks(Math.max(ghost.getRemainingFireTicks(), 2));
        else if (ghost.getRemainingFireTicks() > 0) ghost.clearFire();
    }

    private static void configureMannequin(ServerLevel level, Mannequin ghost, GameProfile profile) {
        ghost.setComponent(DataComponents.PROFILE, ResolvableProfile.createResolved(profile));
        try {
            // No "NPC" line under the name, and they don't move by themselves: this class moves them
            TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
            ghost.saveWithoutId(output);
            CompoundTag data = output.buildResult();
            data.putBoolean("immovable", true);
            data.putBoolean("hide_description", true);
            ghost.load(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data));
        } catch (RuntimeException exception) {
            Flashback.LOGGER.warn("Unable to set up an overdub stand-in", exception);
        }
    }

    private static @Nullable LivingEntity spawn(ServerLevel level, Path path, Sample sample) {
        if (!(path.type.create(level, EntitySpawnReason.COMMAND) instanceof LivingEntity ghost)) return null;
        if (ghost instanceof Mannequin mannequin && path.profile != null) configureMannequin(level, mannequin, path.profile);
        if (ghost instanceof Mob mob) {
            mob.setNoAi(true);
            mob.setPersistenceRequired();
        }
        ghost.setNoGravity(true);
        // What may hurt it is decided in allowDamage
        ghost.setInvulnerable(false);
        ghost.setSilent(true);
        ghost.setCustomName(path.name);
        ghost.setCustomNameVisible(true);
        ghost.snapTo(sample.x(), sample.y(), sample.z(), sample.yaw(), sample.pitch());
        ghostIds.add(ghost.getUUID());
        if (!level.addFreshEntity(ghost)) {
            ghostIds.remove(ghost.getUUID());
            return null;
        }
        return ghost;
    }
}
