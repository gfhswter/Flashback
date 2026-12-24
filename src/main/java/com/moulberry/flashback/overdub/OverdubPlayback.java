package com.moulberry.flashback.overdub;

import com.mojang.authlib.GameProfile;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.ext.LevelChunkExt;
import com.moulberry.flashback.ext.ServerLevelExt;
import com.moulberry.flashback.playback.FlashbackFakePlayer;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.packet.FlashbackOverdubAnimation;
import com.moulberry.flashback.packet.FlashbackTotemPop;
import com.moulberry.flashback.state.EditorState;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import it.unimi.dsi.fastutil.shorts.ShortOpenHashSet;
import it.unimi.dsi.fastutil.shorts.ShortSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.Mth;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import com.mojang.datafixers.util.Pair;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * A second, reversible layer on top of the replay stream. The stream remains the authority
 * for the base world; an overdub is never fed back into its packet decoder or entity IDs.
 * All mutable state in this class is owned by the replay server thread, except hiddenEntities.
 */
public final class OverdubPlayback {
    // ScreenEffects.TOTEM_TICKS: how long a popped totem stays in the picture
    private static final int TOTEM_SCREEN_TICKS = 40;

    private final ReplayServer server;
    private final Map<UUID, LoadedTake> loadedTakes = new HashMap<>();
    private final Set<UUID> failedTakes = new HashSet<>();
    private final Map<BlockKey, BlockSnapshot> originalBlocks = new LinkedHashMap<>();
    // The same positions by the level they are in, for the Studio layer that puts its blocks under the takes'
    private final Map<ServerLevel, it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<BlockKey>> coveredBlocks = new IdentityHashMap<>();
    // Taken off for this tick's replay actions without their light and heightmap updates
    private record QuietBlock(BlockState overlay, BlockState original) {}
    private final Map<BlockKey, QuietBlock> quietBlocks = new HashMap<>();
    private final Map<String, ResourceKey<net.minecraft.world.level.Level>> dimensions = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<BlockKey, BlockState> restoredBlocks = new LinkedHashMap<>();
    // What the viewers were last sent for each covered position, and the original block under it
    /** The last answer of {@link #level}: thousands of blocks in a row ask for the same one. */
    private @Nullable String levelName = null;
    private @Nullable ServerLevel lastLevel = null;
    private final Map<BlockKey, AppliedBlock> wantedBlocks = new LinkedHashMap<>();
    private final Map<BlockKey, BlockState> sentBlocks = new HashMap<>();
    private final Map<BlockKey, BlockState> lastOriginalStates = new HashMap<>();
    private int lastSyncedTick = Integer.MIN_VALUE;
    private final Map<Entity, EntitySnapshot> originalEntities = new IdentityHashMap<>();
    // Chunks around the character of a take
    private static final int TERRAIN_RADIUS = 10;
    private static final int TERRAIN_PER_TICK = 8;
    // Hidden by a take until this tick
    private final Set<UUID> shownAgain = new HashSet<>();
    private final Map<Integer, AnimationUpdate> pendingAnimations = new LinkedHashMap<>();
    private final Map<Integer, AnimationUpdate> activeAnimations = new LinkedHashMap<>();
    // Characters of the replay a take hit: what this tick does to them, and how they were before it
    private final Map<UUID, PendingReaction> pendingReactions = new LinkedHashMap<>();
    private final Map<Entity, ReactionSnapshot> reactedEntities = new IdentityHashMap<>();
    // Characters whose totem a take popped: the viewers see that hand empty, the recording itself keeps the item
    private Map<LivingEntity, EquipmentSlot> hiddenTotems = new IdentityHashMap<>();
    private volatile Set<UUID> hiddenEntities = Set.of();
    // Last tick covered by an enabled take. The editor reads it while it may already hold the editor
    // state lock (which isn't reentrant), so it is refreshed in apply() instead of locking on read.
    private volatile int overdubEndTick = 0;
    // The end of the last part of takes cut with the razor, worked out with the references
    private int cutTakesEndTick = 0;
    private int nextEntityId = -1_500_000_000;
    private int timelineTick;

    public OverdubPlayback(ReplayServer server) {
        this.server = server;
    }

    public boolean isEntityHidden(UUID uuid) {
        return this.hiddenEntities.contains(uuid);
    }

    /** Whether {@code entity} is the character of a take. Replay server thread. */
    public boolean isActor(Entity entity) {
        return actorTake(entity) != null;
    }

    /** The screen the character of a take has open in the frame shown now, null when none. Replay server thread. */
    public @Nullable CompoundTag actorGui(Entity entity) {
        LoadedTake loaded = actorTake(entity);
        return loaded == null ? null : loaded.gui;
    }

    private @Nullable LoadedTake actorTake(Entity entity) {
        if (!(entity instanceof OverdubActor)) return null;
        for (LoadedTake loaded : this.loadedTakes.values()) if (loaded.actor == entity) return loaded;
        return null;
    }

    public boolean hasHiddenEntities() {
        return !this.hiddenEntities.isEmpty();
    }

    public int totalTicks(int originalTicks) {
        return Math.max(originalTicks, this.overdubEndTick);
    }

    private static int endTick(List<OverdubTake.Reference> references) {
        int end = 0;
        for (OverdubTake.Reference reference : references) {
            if (reference.enabled && reference.durationTicks > 0) {
                int played = OverdubTrim.playedFrames(reference.durationTicks, reference.skipTicks, reference.playTicks);
                end = (int) Math.min(Integer.MAX_VALUE, Math.max(end, (long) reference.startTick + played - 1L));
            }
        }
        return end;
    }

    private List<OverdubTake.Reference> references(int timelineTick) {
        this.cutTakesEndTick = 0;
        EditorState editorState = this.server.getEditorState();
        if (editorState == null) return List.of();
        long stamp = editorState.acquireRead();
        try {
            if (editorState.overdubTakes == null) return List.of();
            // A take with a clip on the timeline starts where its clip is, and only plays while the clip is there
            OverdubClips.syncReferences(editorState, editorState.getCurrentScene(stamp));
            Map<UUID, List<OverdubClips.Placement>> segments = OverdubClips.segments(editorState.getCurrentScene(stamp));
            // References are mutable editor objects. Snapshot their values under the lock.
            List<OverdubTake.Reference> copy = new ArrayList<>();
            for (OverdubTake.Reference value : editorState.overdubTakes) {
                if (value == null || value.id == null) continue;
                OverdubTake.Reference item = new OverdubTake.Reference();
                item.id = value.id;
                item.startTick = value.startTick;
                item.durationTicks = value.durationTicks;
                item.enabled = value.enabled;
                item.replacedPlayer = value.replacedPlayer;
                item.hideAfterEnd = value.hideAfterEnd;
                item.actorLeavesAfterEnd = value.actorLeavesAfterEnd;
                item.playTicks = value.playTicks;
                item.skipTicks = value.skipTicks;
                item.tweak = value.tweak == null ? OverdubTweak.NONE : value.tweak;
                // A take cut with the razor: one character, playing the part of the recording whose clip is here
                List<OverdubClips.Placement> parts = value.onTimeline ? segments.get(value.id) : null;
                if (parts != null && parts.size() > 1 && value.enabled) {
                    for (OverdubClips.Placement part : parts) {
                        if (!part.enabled()) continue;
                        int played = OverdubTrim.playedFrames(value.durationTicks, part.skipTicks(), part.playTicks());
                        this.cutTakesEndTick = (int) Math.min(Integer.MAX_VALUE, Math.max(this.cutTakesEndTick, (long) part.startTick() + played - 1L));
                    }
                    OverdubClips.Placement part = OverdubClips.segmentAt(parts, timelineTick);
                    item.startTick = part.startTick();
                    item.enabled = part.enabled();
                    item.actorLeavesAfterEnd = part.leaveAfterEnd();
                    item.playTicks = part.playTicks();
                    item.skipTicks = part.skipTicks();
                    item.tweak = part.tweak();
                }
                copy.add(item);
            }
            return copy;
        } finally {
            editorState.release(stamp);
        }
    }

    private long overlayNanos;
    private static volatile double overlayMillis;

    /** How long putting the takes' overlay on and off costs per replay tick, smoothed (tests). */
    public static double overlayMillis() {
        return overlayMillis;
    }

    public void beforeReplayActions() {
        long started = System.nanoTime();
        this.pendingAnimations.clear();
        this.lastLevel = null;
        this.pendingReactions.clear();
        // The replay only sends positions that change: a character that was pushed goes back first
        for (Map.Entry<Entity, ReactionSnapshot> entry : this.reactedEntities.entrySet()) {
            Entity entity = entry.getKey();
            if (entity.isRemoved()) continue;
            ReactionSnapshot snapshot = entry.getValue();
            entity.setPos(snapshot.x(), snapshot.y(), snapshot.z());
            if (entity instanceof LivingEntity living) {
                living.hurtTime = snapshot.hurtTime();
                living.deathTime = snapshot.deathTime();
            }
            this.server.markOverdubPositionUpdate(entity);
        }
        this.reactedEntities.clear();
        settleQuietBlocks();
        for (Map.Entry<BlockKey, BlockSnapshot> entry : this.originalBlocks.entrySet()) {
            ServerLevel level = level(entry.getKey().dimension());
            if (level == null) continue;
            BlockPos pos = BlockPos.of(entry.getKey().position());
            BlockState overlay = level.getBlockState(pos);
            BlockSnapshot original = entry.getValue();
            this.restoredBlocks.put(entry.getKey(), overlay);
            if (original.blockEntity() == null && !original.state().hasBlockEntity() && !overlay.hasBlockEntity()) {
                // Nearly always the overlay is back on later this tick: light and heightmaps needn't follow there and back
                writeQuietly(level, pos, original.state());
                this.quietBlocks.put(entry.getKey(), new QuietBlock(overlay, original.state()));
            } else {
                setBlock(level, pos, original.state(), original.blockEntity());
            }
        }
        this.originalBlocks.clear();
        this.coveredBlocks.clear();
        for (Map.Entry<Entity, EntitySnapshot> entry : this.originalEntities.entrySet()) {
            Entity entity = entry.getKey();
            if (entity.isRemoved()) continue;
            EntitySnapshot snapshot = entry.getValue();
            loadEntity(entity, snapshot.data(), entity.getUUID());
            entity.getEntityData().assignValues(snapshot.syncedData());
            entity.setYHeadRot(snapshot.headYaw());
            send((ServerLevel) entity.level(), new ClientboundSetEntityDataPacket(entity.getId(), snapshot.syncedData()));
            if (entity instanceof LivingEntity living) {
                living.hurtTime = snapshot.hurtTime();
                living.deathTime = snapshot.deathTime();
                living.swingTime = snapshot.swingTime();
                living.swinging = snapshot.swinging();
                FlashbackOverdubAnimation.applyRecorded(living, snapshot.data());
                queueAnimation(living, false);
                syncEquipment(living);
            }
            this.server.markOverdubPositionUpdate(entity);
        }
        this.originalEntities.clear();
        this.overlayNanos = System.nanoTime() - started;
    }

    public void apply(int timelineTick) {
        long started = System.nanoTime();
        this.timelineTick = timelineTick;
        this.lastLevel = null;
        Set<UUID> active = new HashSet<>();
        Set<UUID> hidden = new HashSet<>();
        List<OverdubTake.Reference> references = references(timelineTick);
        this.overdubEndTick = Math.max(endTick(references), this.cutTakesEndTick);
        Set<UUID> fought = foughtNow(references, timelineTick);
        for (OverdubTake.Reference reference : references) {
            if (!reference.enabled || timelineTick < reference.startTick) continue;
            if (reference.hideAfterEnd && (long) timelineTick >= (long) reference.startTick
                + OverdubTrim.playedFrames(reference.durationTicks, reference.skipTicks, reference.playTicks)) continue;
            LoadedTake loaded = load(reference.id);
            if (loaded == null || loaded.take.frames().isEmpty()) continue;
            active.add(reference.id);
            try {
                int sinceStart = Math.max(0, timelineTick - reference.startTick);
                // A shortened clip ends the take early: its last played frame is the state that stays.
                // A clip trimmed at the start begins further into its recording.
                int frames = loaded.take.durationTicks();
                boolean ended = sinceStart >= OverdubTrim.playedFrames(frames, reference.skipTicks, reference.playTicks);
                int localTick = OverdubTrim.frameAt(sinceStart, frames, reference.skipTicks, reference.playTicks);
                OverdubTake.Frame frame = loaded.frameAt(localTick);
                if (frame == null) continue;
                loaded.tweak(reference.tweak);
                Set<UUID> takeHidden = new HashSet<>();
                // Past its last frame a take only keeps what it changed for good; everything else is the replay again
                // A character another take is still fighting stays for that fight
                boolean leaves = reference.actorLeavesAfterEnd && !fought.contains(loaded.actorIdentity);
                boolean actorLeft = ended && (leaves || loaded.actorDeadAtEnd);
                applyBlocks(loaded, localTick);
                int played = OverdubTrim.playedFrames(frames, reference.skipTicks, reference.playTicks);
                OverdubTake.Frame before = sinceStart == 0 || sinceStart > played ? null
                    : loaded.frameAt(OverdubTrim.frameAt(sinceStart - 1, frames, reference.skipTicks, reference.playTicks));
                applyActor(loaded, frame, before == null ? null : before.actor(), actorLeft, ended);
                applyEntities(loaded, frame, takeHidden, ended);
                syncVehicle(loaded, frame);
                collectReactions(loaded, frame, takeHidden, ended ? sinceStart - played : -1);
                // A taken-over player returns to the recording when the character of the take leaves alive
                if (reference.replacedPlayer != null && !(ended && leaves && !loaded.actorDeadAtEnd)) {
                    takeHidden.add(reference.replacedPlayer);
                }
                hidden.addAll(takeHidden);
            } catch (Exception exception) {
                if (this.failedTakes.add(reference.id)) {
                    Flashback.LOGGER.error("Unable to play overdub {}", reference.id, exception);
                }
                loaded.removeEntities();
                active.remove(reference.id);
            }
        }
        placeBlocks();
        for (Map.Entry<UUID, LoadedTake> entry : this.loadedTakes.entrySet()) {
            if (!active.contains(entry.getKey())) entry.getValue().removeEntities();
        }
        for (UUID uuid : this.hiddenEntities) if (!hidden.contains(uuid)) this.shownAgain.add(uuid);
        this.hiddenEntities = Set.copyOf(hidden);
        settleQuietBlocks();
        syncBlocks(timelineTick);
        this.restoredBlocks.clear();
        overlayMillis += ((this.overlayNanos + System.nanoTime() - started) / 1e6 - overlayMillis) * 0.1;
    }

    /** The characters a take that is playing at this tick has hit and not yet finished off. */
    private Set<UUID> foughtNow(List<OverdubTake.Reference> references, int timelineTick) {
        Set<UUID> fought = new HashSet<>();
        for (OverdubTake.Reference reference : references) {
            if (!reference.enabled || timelineTick < reference.startTick) continue;
            LoadedTake loaded = load(reference.id);
            if (loaded == null || loaded.take.frames().isEmpty()) continue;
            int sinceStart = timelineTick - reference.startTick, frames = loaded.take.durationTicks();
            if (sinceStart >= OverdubTrim.playedFrames(frames, reference.skipTicks, reference.playTicks)) continue;
            OverdubTake.Frame frame = loaded.frameAt(OverdubTrim.frameAt(sinceStart, frames, reference.skipTicks, reference.playTicks));
            if (frame == null) continue;
            for (OverdubTake.Reaction reaction : frame.reactions()) {
                if (reaction.deathTime() < GhostAnimation.DEATH_TICKS) fought.add(reaction.uuid());
            }
        }
        return fought;
    }

    /**
     * Sends the composed overlay to the viewers. While the timeline moves one tick at a time only positions
     * whose overlay changed, or which the original stream changed underneath, are sent; scenes can carry
     * thousands of blocks, sending all of them on every tick floods the client. A jump sends everything.
     */
    private void syncBlocks(int timelineTick) {
        boolean incremental = timelineTick == this.lastSyncedTick || timelineTick == this.lastSyncedTick + 1;
        this.lastSyncedTick = timelineTick;
        if (!incremental) {
            this.sentBlocks.clear();
            this.lastOriginalStates.clear();
        }
        Map<ServerLevel, Map<SectionPos, ShortSet>> pending = new HashMap<>();
        // What the takes cover now, then what they covered until this tick
        for (BlockKey key : this.originalBlocks.keySet()) syncBlock(key, pending);
        for (BlockKey key : this.restoredBlocks.keySet()) {
            if (!this.originalBlocks.containsKey(key)) syncBlock(key, pending);
        }
        for (Map.Entry<ServerLevel, Map<SectionPos, ShortSet>> levelEntry : pending.entrySet()) {
            ServerLevel level = levelEntry.getKey();
            for (Map.Entry<SectionPos, ShortSet> entry : levelEntry.getValue().entrySet()) {
                SectionPos section = entry.getKey();
                ShortSet positions = entry.getValue();
                if (positions.size() == 1) {
                    BlockPos pos = section.relativeToBlockPos(positions.iterator().nextShort());
                    send(level, new ClientboundBlockUpdatePacket(pos, level.getBlockState(pos)));
                } else {
                    var chunk = level.getChunk(section.x(), section.z());
                    int index = level.getSectionIndexFromSectionY(section.y());
                    if (index < 0 || index >= chunk.getSections().length) continue;
                    send(level, new ClientboundSectionBlocksUpdatePacket(section, positions, chunk.getSection(index)));
                }
                for (short relative : positions) {
                    BlockEntity blockEntity = level.getBlockEntity(section.relativeToBlockPos(relative));
                    if (blockEntity != null) send(level, ClientboundBlockEntityDataPacket.create(blockEntity));
                }
            }
        }
    }

    private void syncBlock(BlockKey key, Map<ServerLevel, Map<SectionPos, ShortSet>> pending) {
        {
            ServerLevel level = level(key.dimension());
            if (level == null) return;
            BlockPos pos = BlockPos.of(key.position());
            BlockState visible = level.getBlockState(pos);
            BlockSnapshot original = this.originalBlocks.get(key);
            // A position that is no longer covered shows the original block again
            BlockState originalState = original == null ? visible : original.state();
            boolean send = !visible.equals(this.sentBlocks.get(key)) || !originalState.equals(this.lastOriginalStates.get(key));
            if (original == null) {
                this.sentBlocks.remove(key);
                this.lastOriginalStates.remove(key);
            } else {
                this.sentBlocks.put(key, visible);
                this.lastOriginalStates.put(key, originalState);
            }
            if (send) {
                pending.computeIfAbsent(level, ignored -> new HashMap<>())
                    .computeIfAbsent(SectionPos.of(pos), ignored -> new ShortOpenHashSet())
                    .add(SectionPos.sectionRelativePos(pos));
            }
        }
    }

    @Nullable
    private LoadedTake load(UUID id) {
        if (this.failedTakes.contains(id)) return null;
        LoadedTake loaded = this.loadedTakes.get(id);
        if (loaded != null || this.failedTakes.contains(id)) return loaded;
        try {
            OverdubTake take = OverdubStore.load(this.server.getMetadata().replayIdentifier, id);
            long started = System.nanoTime();
            loaded = new LoadedTake(take);
            this.loadedTakes.put(id, loaded);
            Flashback.LOGGER.info("Read overdub {} ({} ticks) in {} ms", id, take.durationTicks(), (System.nanoTime() - started) / 1_000_000);
            return loaded;
        } catch (IOException | RuntimeException exception) {
            this.failedTakes.add(id);
            Flashback.LOGGER.error("Unable to load overdub {}", id, exception);
            return null;
        }
    }

    private void applyBlocks(LoadedTake loaded, int tick) {
        if (tick < loaded.appliedBlocksTick) {
            loaded.blocks.clear();
            loaded.appliedBlocksTick = -1;
        }
        boolean oneTickOn = tick == loaded.appliedBlocksTick + 1;
        if (tick > loaded.appliedBlocksTick) for (var changes : loaded.changedBlocks.subMap(loaded.appliedBlocksTick, false, tick, true).entrySet()) {
            for (OverdubTake.BlockChange block : changes.getValue()) {
                // Parsed once here, the block is set again on every tick while the take plays
                BlockState state = NbtUtils.readBlockState(this.server.registryAccess().lookupOrThrow(Registries.BLOCK), block.state());
                if (oneTickOn && loaded.events.broke(changes.getKey(), block.position())) playBreak(loaded, block, state);
                loaded.blocks.put(new BlockKey(block.dimension(), loaded.tweak.block(block.position())), new AppliedBlock(state, block.blockEntity()));
            }
        }
        loaded.appliedBlocksTick = tick;
        this.wantedBlocks.putAll(loaded.blocks);
    }

    /** Where several takes changed the same block the last one counts, and only that one is set. */
    private void placeBlocks() {
        for (Map.Entry<BlockKey, AppliedBlock> entry : this.wantedBlocks.entrySet()) {
            BlockKey key = entry.getKey();
            ServerLevel level = level(key.dimension());
            if (level == null) continue;
            BlockPos pos = BlockPos.of(key.position());
            this.originalBlocks.computeIfAbsent(key, ignored -> snapshotBlock(level, pos));
            this.coveredBlocks.computeIfAbsent(level, ignored -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>()).put(key.position(), key);
            QuietBlock quiet = this.quietBlocks.remove(key);
            // Untouched by the replay since it came off: the world's light and heightmaps still describe this block
            if (quiet != null && level.getBlockState(pos) == quiet.original()) {
                writeQuietly(level, pos, quiet.overlay());
                // Nearly every block of a take, on every tick: it is back, there is nothing else to change
                if (quiet.overlay() == entry.getValue().state() && entry.getValue().blockEntity() == null) continue;
            }
            setBlock(level, pos, entry.getValue().state(), entry.getValue().blockEntity());
        }
        this.wantedBlocks.clear();
    }

    /** Blocks taken off quietly that no take put back: they change properly now, with their light and heightmaps. */
    private void settleQuietBlocks() {
        if (this.quietBlocks.isEmpty()) return;
        for (Map.Entry<BlockKey, QuietBlock> entry : this.quietBlocks.entrySet()) {
            ServerLevel level = level(entry.getKey().dimension());
            if (level == null) continue;
            BlockPos pos = BlockPos.of(entry.getKey().position());
            QuietBlock quiet = entry.getValue();
            if (level.getBlockState(pos) != quiet.original()) continue;
            writeQuietly(level, pos, quiet.overlay());
            setBlock(level, pos, quiet.original(), null);
        }
        this.quietBlocks.clear();
    }

    private static void writeQuietly(ServerLevel level, BlockPos pos, BlockState state) {
        var chunk = level.getChunkAt(pos);
        int index = level.getSectionIndex(pos.getY());
        if (index < 0 || index >= chunk.getSections().length) return;
        chunk.getSection(index).setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, state, false);
    }

    /** The particles and the sound of the block the character just broke; the block it was is still in the world here. */
    private void playBreak(LoadedTake loaded, OverdubTake.BlockChange block, BlockState state) {
        ServerLevel level = level(block.dimension());
        if (level == null || !state.isAir()) return;
        BlockPos pos = BlockPos.of(loaded.tweak.block(block.position()));
        BlockState broken = level.getBlockState(pos);
        if (!broken.isAir()) send(level, new ClientboundLevelEventPacket(LevelEvent.PARTICLES_DESTROY_BLOCK, pos, Block.getId(broken), false));
    }

    /** The cracks on the block the character is digging; sent again after a jump, which may have reset the client's. */
    private void syncCrack(LoadedTake loaded, ServerLevel level, @Nullable OverdubActorEvents.Crack crack, boolean force) {
        OverdubActorEvents.Crack shown = loaded.shownCrack;
        if (!force && Objects.equals(shown, crack)) return;
        int id = loaded.actor.getId();
        if (shown != null && (crack == null || shown.position() != crack.position())) {
            send(level, new ClientboundBlockDestructionPacket(id, BlockPos.of(shown.position()), -1));
        }
        if (crack != null) send(level, new ClientboundBlockDestructionPacket(id, BlockPos.of(crack.position()), crack.stage()));
        loaded.shownCrack = crack;
    }

    /**
     * The character's own totem. Playing into it: particles, sound and the totem in the picture. Jumping into the
     * seconds after it: only the picture, at the point it would have reached.
     */
    private void playTotem(LoadedTake loaded, ServerLevel level, int frame, boolean oneTickOn, boolean standIn) {
        OverdubActorEvents.Pop pop = oneTickOn ? loaded.events.popAt(frame) : loaded.events.latestPop(frame, TOTEM_SCREEN_TICKS);
        if (pop == null) return;
        // The stand-in of an "Oczy" clip stands where the character does; one sound is enough
        if (oneTickOn && !standIn) send(level, new ClientboundEntityEventPacket(loaded.actor, (byte) 35));
        ItemStack stack = ItemStack.CODEC.parse(this.server.registryAccess().createSerializationContext(NbtOps.INSTANCE), pop.item())
            .result().orElseGet(() -> new ItemStack(Items.TOTEM_OF_UNDYING));
        FlashbackTotemPop packet = new FlashbackTotemPop(loaded.actor.getId(), this.timelineTick - (frame - pop.frame()), stack, false);
        for (ServerPlayer viewer : this.server.getReplayViewers()) {
            if (viewer.level() == level) ServerPlayNetworking.send(viewer, packet);
        }
    }

    private static volatile long soundsPlayed;

    /** Sounds of takes sent to the viewers so far (tests). */
    public static long soundsPlayed() {
        return soundsPlayed;
    }

    /** The sounds the world of the take played in this frame; only while the film runs, not when jumping through it. */
    private void playSounds(LoadedTake loaded, ServerLevel level, CompoundTag data) {
        if (this.server.jumping || OverdubGhosts.isCapturing()) return;
        for (net.minecraft.nbt.Tag entry : data.getListOrEmpty(OverdubRecorder.SOUNDS_KEY)) {
            if (!(entry instanceof CompoundTag recorded)) continue;
            CompoundTag tag = loaded.tweak.effect(recorded);
            if (tag == null) continue;
            var sound = OverdubEffects.sound(tag.getStringOr("id", ""));
            if (sound == null) continue;
            net.minecraft.sounds.SoundSource source;
            try {
                source = net.minecraft.sounds.SoundSource.valueOf(tag.getStringOr("source", "PLAYERS"));
            } catch (IllegalArgumentException unknown) {
                continue;
            }
            send(level, new net.minecraft.network.protocol.game.ClientboundSoundPacket(sound, source, tag.getDoubleOr("x", 0), tag.getDoubleOr("y", 0),
                tag.getDoubleOr("z", 0), tag.getFloatOr("volume", 1), tag.getFloatOr("pitch", 1), tag.getLongOr("seed", 0)));
            soundsPlayed++;
        }
    }

    private static final Map<String, Long> EFFECTS_PLAYED = new java.util.concurrent.ConcurrentHashMap<>();

    /** How many effects of takes of each kind were sent to the viewers so far (tests). */
    public static Map<String, Long> effectsPlayed() {
        return Map.copyOf(EFFECTS_PLAYED);
    }

    /** What the server of the take only told its client, on the frame it happened; like sounds, not when jumping. */
    private void playEffects(LoadedTake loaded, ServerLevel level, CompoundTag data) {
        if (this.server.jumping || OverdubGhosts.isCapturing()) return;
        for (net.minecraft.nbt.Tag entry : data.getListOrEmpty(OverdubEffects.KEY)) {
            if (!(entry instanceof CompoundTag recorded)) continue;
            CompoundTag tag = loaded.tweak.effect(recorded);
            if (tag == null) continue;
            String kind = tag.getStringOr("kind", "");
            Packet<?> packet = switch (kind) {
                case OverdubEffects.EXPLOSION -> OverdubEffects.explosion(tag, this.server.registryAccess());
                case OverdubEffects.PARTICLES -> OverdubEffects.particles(tag, this.server.registryAccess());
                case OverdubEffects.LEVEL_EVENT -> OverdubEffects.levelEvent(tag);
                case OverdubEffects.LIGHTNING -> {
                    int id = allocateEntityId();
                    loaded.bolts.put(id, this.server.getTickCount());
                    yield new net.minecraft.network.protocol.game.ClientboundAddEntityPacket(id, UUID.randomUUID(), tag.getDoubleOr("x", 0),
                        tag.getDoubleOr("y", 0), tag.getDoubleOr("z", 0), 0, 0, net.minecraft.world.entity.EntityTypes.LIGHTNING_BOLT, 0, net.minecraft.world.phys.Vec3.ZERO, 0);
                }
                case OverdubEffects.PICKUP -> {
                    Entity item = takeEntity(loaded, level, tag.read("item", UUIDUtil.CODEC).orElse(null));
                    yield item == null || loaded.actor == null ? OverdubEffects.pickupSound(tag, level.getRandom())
                        : new net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket(item.getId(), loaded.actor.getId(), tag.getIntOr("count", 1));
                }
                case OverdubEffects.CRIT -> {
                    Entity target = takeEntity(loaded, level, tag.read("target", UUIDUtil.CODEC).orElse(null));
                    yield target == null ? null : new net.minecraft.network.protocol.game.ClientboundAnimatePacket(target,
                        tag.getBooleanOr("magic", false) ? net.minecraft.network.protocol.game.ClientboundAnimatePacket.MAGIC_CRITICAL_HIT
                            : net.minecraft.network.protocol.game.ClientboundAnimatePacket.CRITICAL_HIT);
                }
                case OverdubEffects.LID -> {
                    BlockPos pos = BlockPos.of(tag.getLongOr("pos", 0));
                    loaded.lids.add(pos);
                    yield new net.minecraft.network.protocol.game.ClientboundBlockEventPacket(pos, level.getBlockState(pos).getBlock(), 1, 1);
                }
                case OverdubEffects.CRACK -> {
                    long pos = tag.getLongOr("pos", 0);
                    int stage = tag.getIntOr("stage", -1);
                    if (stage < 0 || stage > 9) stage = -1;
                    Integer id = loaded.cracks.get(pos);
                    if (id == null && stage < 0) yield null;
                    if (id == null) loaded.cracks.put(pos, id = allocateEntityId());
                    if (stage < 0) loaded.cracks.remove(pos);
                    yield new ClientboundBlockDestructionPacket(id, BlockPos.of(pos), stage);
                }
                default -> null;
            };
            if (packet == null) continue;
            send(level, packet);
            EFFECTS_PLAYED.merge(kind, 1L, Long::sum);
        }
    }

    /** An entity as the take knows it: one the take spawned, or one that was already in the replay. */
    private @Nullable Entity takeEntity(LoadedTake loaded, ServerLevel level, @Nullable UUID id) {
        if (id == null) return null;
        Entity spawned = loaded.entities.get(id);
        if (spawned != null && !spawned.isRemoved()) return spawned;
        return level.getEntity(id);
    }

    /**
     * The character's fishing hook with its line. It exists only on the viewers' clients: the replay's server has no
     * use for it, and a real one would reel itself in. Its owner must already be there when it arrives.
     */
    private void syncHook(LoadedTake loaded, ServerLevel level, CompoundTag data, boolean ended, boolean moved, boolean jumped) {
        CompoundTag hook = ended ? null : data.getCompound(OverdubEffects.HOOK_KEY).orElse(null);
        if (hook == null) {
            loaded.removeHook();
            return;
        }
        if (this.server.getTickCount() <= loaded.actorSpawnedAt) return;
        var position = new net.minecraft.world.phys.Vec3(hook.getDoubleOr("x", 0), hook.getDoubleOr("y", 0), hook.getDoubleOr("z", 0));
        var motion = new net.minecraft.world.phys.Vec3(hook.getDoubleOr("vx", 0), hook.getDoubleOr("vy", 0), hook.getDoubleOr("vz", 0));
        int owner = loaded.actor.getId();
        if (loaded.hookId == 0 || loaded.hookOwner != owner || jumped) {
            loaded.removeHook();
            loaded.hookId = allocateEntityId();
            loaded.hookOwner = owner;
            send(level, new net.minecraft.network.protocol.game.ClientboundAddEntityPacket(loaded.hookId, UUID.randomUUID(), position.x, position.y,
                position.z, 0, 0, net.minecraft.world.entity.EntityTypes.FISHING_BOBBER, owner, motion, 0));
            EFFECTS_PLAYED.merge("hook", 1L, Long::sum);
        } else if (moved) {
            send(level, new net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket(loaded.hookId,
                new net.minecraft.world.entity.PositionMoveRotation(position, motion, 0, 0), false));
            send(level, new net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket(loaded.hookId, motion));
        }
    }

    /** After the take's entities are placed: the character sits in what it rode in this frame. */
    private void syncVehicle(LoadedTake loaded, OverdubTake.Frame frame) {
        OverdubActor player = loaded.actor;
        if (player == null || player.isRemoved() || frame.actor() == null) return;
        UUID id = frame.actor().data().read(OverdubRecorder.VEHICLE_KEY, UUIDUtil.CODEC).orElse(null);
        Entity vehicle = id == null ? null : loaded.entities.get(id);
        if (id != null && vehicle == null) vehicle = player.level().getEntity(id);
        if (vehicle != null && vehicle.isRemoved()) vehicle = null;
        if (player.getVehicle() == vehicle) return;
        player.stopRiding();
        if (vehicle != null) player.startRiding(vehicle, true, false);
    }

    /** @param before what the character did a tick earlier, null when that wasn't played */
    private void applyActor(LoadedTake loaded, OverdubTake.Frame frame, OverdubTake.@Nullable ActorFrame before, boolean left, boolean ended) {
        OverdubTake.ActorFrame actor = frame.actor() == null ? null : loaded.tweak.actor(frame.actor());
        if (actor == null) return;
        // The last frame is held after the take. Whatever was in motion in it (a swinging arm, a drawn bow,
        // a hit flash) would freeze halfway, so the character stands at rest instead.
        if (ended) actor = loaded.restingActor(actor);
        // A character that died is gone once it has fallen, like any dead player; so is one that left the scene
        if (left || actor.deathTime() >= 20) {
            loaded.removeActor();
            return;
        }
        ServerLevel level = level(actor.data().getStringOr("OverdubDimension", loaded.take.dimension()));
        if (level == null) return;
        if (loaded.actor == null || loaded.actor.isRemoved() || loaded.actor.level() != level) {
            loaded.removeActor();
            GameProfile recorded = loaded.take.profile();
            GameProfile profile = new GameProfile(loaded.actorIdentity, recorded.name(), recorded.properties());
            CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
            OverdubActor player = new OverdubActor(this.server, level, profile);
            player.setId(allocateEntityId());
            player.snapTo(actor.x(), actor.y(), actor.z(), actor.yaw(), actor.pitch());
            Connection connection = new Connection(PacketFlow.SERVERBOUND) {
                @Override
                public void send(Packet<?> packet, @Nullable ChannelFutureListener listener, boolean flush) {}
            };
            new EmbeddedChannel(connection);
            this.server.getPlayerList().placeNewPlayer(connection, player, cookie);
            player.setGameMode(GameType.SURVIVAL);
            loaded.actor = player;
            loaded.actorSpawnedAt = this.server.getTickCount();
            loaded.lastActorTick = -1;
            loaded.shownActorTick = -1;
        }
        // The take may go where the recording wasn't yet at this time
        if (!ended) this.server.showRecordedTerrain(level, net.minecraft.world.level.ChunkPos.containing(BlockPos.containing(actor.x(), actor.y(), actor.z())),
            TERRAIN_RADIUS, Flashback.EXPORT_JOB != null ? Integer.MAX_VALUE : TERRAIN_PER_TICK);
        OverdubActor player = loaded.actor;
        // The screen held open in the last frame doesn't stay open after the take
        loaded.gui = ended ? null : actor.data().getCompound(OverdubRecorder.GUI_KEY).orElse(null);
        loadEntity(player, actor.data(), player.getUUID());
        player.snapTo(actor.x(), actor.y(), actor.z(), actor.yaw(), actor.pitch());
        player.setYHeadRot(actor.headYaw());
        player.setOnGround(actor.onGround());
        player.setSprinting(actor.sprinting());
        player.setShiftKeyDown(actor.crouching());
        player.setSwimming(actor.swimming());
        try { player.setPose(Pose.valueOf(actor.pose())); } catch (IllegalArgumentException ignored) {}
        // Flags are explicitly captured because vanilla entity NBT omits these transient states.
        player.applyFallFlying(actor.fallFlying());
        // Burning and invisibility are flags a ticking server sets; the played-back actor doesn't tick
        player.applyStatus(actor.data().getBooleanOr("OverdubInvisible", false));
        // A character taken over keeps the look of the recorded player, not of whoever played the take
        player.applyLook(actor.data(), loaded.take.replacedPlayer() != null
            && level.getEntity(loaded.take.replacedPlayer()) instanceof net.minecraft.world.entity.player.Player source ? source : null);
        player.hurtTime = actor.hurtTime();
        player.deathTime = actor.deathTime();
        player.swingTime = actor.swingTime();
        player.swinging = actor.swinging();
        player.swingingArm = hand(actor.swingHand());
        if (actor.usingItem()) {
            if (!player.isUsingItem() || player.getUsedItemHand() != hand(actor.useHand())) player.startUsingItem(hand(actor.useHand()));
        } else if (player.isUsingItem()) player.stopUsingItem();
        FlashbackOverdubAnimation.applyRecorded(player, actor.data());
        if (before != null) finishSwing(player, before);
        queueAnimation(player, true);
        boolean standIn = !loaded.actorIdentity.equals(loaded.take.actorUuid());
        boolean moved = loaded.lastActorTick != frame.tick(), oneTickOn = loaded.lastActorTick == frame.tick() - 1;
        loaded.actorEnded = ended;
        if (!standIn) syncCrack(loaded, level, ended ? null : loaded.events.crackAt(frame.tick()), moved && !oneTickOn);
        if (moved && !ended) playTotem(loaded, level, frame.tick(), oneTickOn, standIn);
        if (moved && oneTickOn && !ended && !standIn) {
            playSounds(loaded, level, actor.data());
            playEffects(loaded, level, actor.data());
        }
        if (moved && !oneTickOn) loaded.removeBolts();
        loaded.expireBolts();
        if (!standIn) syncHook(loaded, level, actor.data(), ended, moved, moved && !oneTickOn);
        if (loaded.lastActorTick != frame.tick()) {
            if (actor.swinging() && (loaded.lastActor == null || !loaded.lastActor.swinging() || actor.swingTime() < loaded.lastActor.swingTime())) {
                send(level, new ClientboundAnimatePacket(player, hand(actor.swingHand()) == InteractionHand.MAIN_HAND ? 0 : 3));
                // A stand-in of this take, while another take is recorded, swings too: the first recorded frame of a
                // swing can already be its second tick, which the sampler wouldn't take for a beginning
                OverdubGhosts.noteSwing(player, hand(actor.swingHand()) == InteractionHand.OFF_HAND);
            }
            if (actor.hurtTime() > 0 && (loaded.lastActor == null || actor.hurtTime() > loaded.lastActor.hurtTime())) {
                send(level, new ClientboundHurtAnimationPacket(player.getId(), 0));
                // A stand-in of this take, while another take is recorded, flashes too
                OverdubGhosts.noteHurt(player);
            }
            loaded.lastActor = actor;
            loaded.lastActorTick = frame.tick();
        }
        syncEquipment(player);
        this.server.markOverdubPositionUpdate(player);
    }

    private void applyEntities(LoadedTake loaded, OverdubTake.Frame frame, Set<UUID> hidden, boolean ended) {
        // A take from a server dimension was played in an Overworld copy without the server's map data: its copies
        // of the recording's entities (map item frames) would blank or hide the real ones, so those stay as the replay
        // has them. What the take itself brought into the world (a summoned zombie, a dropped item, an arrow) plays.
        boolean serverCopy = serverDimensionOfReplay() != null;
        Set<UUID> present = new HashSet<>();
        Set<UUID> liveSpawned = new HashSet<>();
        // A take without a character keeps its effects with its entities
        boolean oneTickOn = loaded.lastEntitiesTick == frame.tick() - 1, effects = !loaded.take.hasActor() && oneTickOn && !ended;
        if (loaded.lastEntitiesTick != frame.tick() && !oneTickOn) loaded.removeBlockEffects();
        loaded.lastEntitiesTick = frame.tick();
        loaded.entitiesEnded = ended;
        // Every frame is a complete list of the nonplayers captured by this take.
        for (OverdubTake.EntityFrame entityFrame : frame.entities()) {
            present.add(entityFrame.uuid());
            Fate fate = loaded.fates.get(entityFrame.uuid());
            if (serverCopy && (fate == null || fate.original || inReplay(entityFrame.uuid()))) continue;
            if (fate != null && fate.original) {
                // It was already in the replay when the take began. The replay keeps moving it unless the take
                // did something to it, and takes it back when the take is over; what died stays dead.
                if (!fate.affected) continue;
                if (ended) {
                    if (fate.deadAtEnd) hidden.add(entityFrame.uuid());
                    continue;
                }
            }
            ServerLevel level = level(entityFrame.dimension());
            if (level == null) continue;
            CompoundTag entityData = loaded.tweak.entity(entityFrame.data(), fate == null ? null : fate.first, fate == null ? null : fate.last);
            Entity entity = level.getEntity(entityFrame.uuid());
            if (entity instanceof ServerPlayer) continue;
            if (entity != null && !entity.isRemoved()) {
                this.originalEntities.computeIfAbsent(entity, this::snapshotEntity);
                loadEntity(entity, entityData, entity.getUUID());
            } else {
                for (ServerLevel originalLevel : this.server.getAllLevels()) {
                    if (originalLevel != level && originalLevel.getEntity(entityFrame.uuid()) != null) hidden.add(entityFrame.uuid());
                }
                Entity spawned = loaded.entities.get(entityFrame.uuid());
                if (spawned == null || spawned.isRemoved() || spawned.level() != level) {
                    if (spawned != null && !spawned.isRemoved()) spawned.discard();
                    UUID uuid = remapUuid(loaded.take.id(), entityFrame.uuid());
                    CompoundTag data = entityData.copy();
                    data.store("UUID", UUIDUtil.CODEC, uuid);
                    // The frame list flattens entities, so passengers must not spawn twice.
                    data.remove("Passengers");
                    spawned = EntityType.create(TagValueInput.create(ProblemReporter.DISCARDING, this.server.registryAccess(), data),
                        level, new EntitySpawnRequest(EntitySpawnReason.LOAD, true)).orElse(null);
                    if (spawned == null) continue;
                    spawned.setId(allocateEntityId());
                    // The take decides when it goes: a camera far away must not despawn a summoned zombie
                    if (spawned instanceof net.minecraft.world.entity.Mob mob) mob.setPersistenceRequired();
                    ((ServerLevelExt) level).flashback$setCanSpawnEntities(true);
                    try { level.addFreshEntity(spawned); }
                    finally { ((ServerLevelExt) level).flashback$setCanSpawnEntities(false); }
                    loaded.entities.put(entityFrame.uuid(), spawned);
                }
                entity = spawned;
                liveSpawned.add(entityFrame.uuid());
                loadEntity(entity, entityData, entity.getUUID());
            }
            if (effects) {
                playSounds(loaded, level, entityFrame.data());
                playEffects(loaded, level, entityFrame.data());
            }
            if (entity instanceof LivingEntity living) {
                living.hurtTime = entityFrame.data().getIntOr("OverdubHurtTime", 0);
                living.deathTime = entityFrame.data().getIntOr("OverdubDeathTime", 0);
                living.swingTime = entityFrame.data().getIntOr("OverdubSwingTime", 0);
                living.swinging = entityFrame.data().getBooleanOr("OverdubSwinging", false);
                living.setYHeadRot(entityData.getFloatOr(OverdubRecorder.HEAD_YAW_KEY, living.getYHeadRot()));
                living.setYBodyRot(entityData.getFloatOr(OverdubRecorder.BODY_YAW_KEY, living.yBodyRot));
                FlashbackOverdubAnimation.applyRecorded(living, entityFrame.data());
                queueAnimation(living, true);
                syncEquipment(living);
            }
            this.server.markOverdubPositionUpdate(entity);
        }
        if (!serverCopy) {
            for (var known : loaded.knownEntityFirstTick.entrySet()) {
                if (known.getValue() <= frame.tick() && !present.contains(known.getKey())) hidden.add(known.getKey());
            }
        }
        Iterator<Map.Entry<UUID, Entity>> iterator = loaded.entities.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Entity> entry = iterator.next();
            if (!liveSpawned.contains(entry.getKey())) {
                if (!entry.getValue().isRemoved()) entry.getValue().discard();
                iterator.remove();
            }
        }
    }

    /**
     * What the take did to characters of the replay at this frame. The dead are hidden here; pushes and hits
     * wait for {@link #applyReactions}, after every layer has put its characters in place.
     *
     * @param ticksAfter ticks since the take ended (its last frame is held), -1 while it plays
     */
    private void collectReactions(LoadedTake loaded, OverdubTake.Frame frame, Set<UUID> hidden, int ticksAfter) {
        if (frame.reactions().isEmpty()) {
            loaded.lastReactionTick = frame.tick();
            return;
        }
        boolean ended = ticksAfter >= 0;
        OverdubTake.Frame before = frame.tick() > 0 ? loaded.take.frames().get(frame.tick() - 1) : null;
        for (OverdubTake.Reaction reaction : frame.reactions()) {
            if (reaction.deathTime() >= GhostAnimation.DEATH_TICKS || ended && reaction.deathTime() > 0) {
                // Killed in the take: gone from here on, like any creature a take killed
                hidden.add(reaction.uuid());
                continue;
            }
            // A push still there when the take ends fades, the character slides back to its place
            double scale = ended ? GhostReaction.fade(ticksAfter) : 1;
            int hurtTime = ended ? 0 : reaction.hurtTime();
            boolean flash = false;
            if (hurtTime > 0 && loaded.lastReactionTick != frame.tick()) {
                int hurtBefore = 0;
                if (before != null) {
                    for (OverdubTake.Reaction earlier : before.reactions()) {
                        if (earlier.uuid().equals(reaction.uuid())) hurtBefore = earlier.hurtTime();
                    }
                }
                flash = hurtTime > hurtBefore;
            }
            // The pop plays when the replay runs into it, not when it is jumped over
            boolean pop = false;
            if (!ended && reaction.totemHand() != 0 && before != null && loaded.lastReactionTick == frame.tick() - 1) {
                pop = before.reactions().stream().noneMatch(earlier -> earlier.uuid().equals(reaction.uuid()) && earlier.totemHand() != 0);
            }
            PendingReaction pending = new PendingReaction(reaction.dx() * scale, reaction.dy() * scale, reaction.dz() * scale,
                hurtTime, reaction.deathTime(), flash, reaction.placed() && scale > 0, reaction.x(), reaction.y(), reaction.z(), scale,
                pop, reaction.totemHand());
            if (pending.isNothing()) continue;
            // Two takes that both hit the same character: the later one decides where it stands
            this.pendingReactions.merge(reaction.uuid(), pending, PendingReaction::plus);
        }
        loaded.lastReactionTick = frame.tick();
    }

    /** Replay server thread, after all layers were applied for this tick. */
    public void applyReactions() {
        Map<LivingEntity, EquipmentSlot> totems = new IdentityHashMap<>();
        for (ServerLevel level : this.server.getAllLevels()) {
            for (Map.Entry<UUID, PendingReaction> entry : this.pendingReactions.entrySet()) {
                if (!(level.getEntity(entry.getKey()) instanceof LivingEntity actor) || actor.isRemoved()) continue;
                PendingReaction reaction = entry.getValue();
                this.reactedEntities.put(actor, new ReactionSnapshot(actor.getX(), actor.getY(), actor.getZ(), actor.hurtTime, actor.deathTime));
                if (reaction.placed()) {
                    // The take overwrote this character's path: it stands where it stood while the take was recorded,
                    // whatever its own recording says now. After the take it slides back onto its path.
                    actor.setPos(Mth.lerp(reaction.weight(), actor.getX(), reaction.x()), Mth.lerp(reaction.weight(), actor.getY(), reaction.y()),
                        Mth.lerp(reaction.weight(), actor.getZ(), reaction.z()));
                } else {
                    actor.setPos(actor.getX() + reaction.dx(), actor.getY() + reaction.dy(), actor.getZ() + reaction.dz());
                }
                actor.hurtTime = Math.max(actor.hurtTime, reaction.hurtTime());
                actor.deathTime = Math.max(actor.deathTime, reaction.deathTime());
                if (reaction.hurtTime() > 0 || reaction.deathTime() > 0) queueAnimation(actor, true);
                if (reaction.flash()) send(level, new ClientboundHurtAnimationPacket(actor.getId(), 0));
                if (reaction.pop()) send(level, new ClientboundEntityEventPacket(actor, (byte) 35));
                if (reaction.totemHand() != 0) {
                    EquipmentSlot slot = reaction.totemHand() == OverdubTake.Reaction.TOTEM_OFF_HAND ? EquipmentSlot.OFFHAND : EquipmentSlot.MAINHAND;
                    if (actor.getItemBySlot(slot).is(Items.TOTEM_OF_UNDYING)) totems.put(actor, slot);
                }
                this.server.markOverdubPositionUpdate(actor);
            }
        }
        this.pendingReactions.clear();
        // Someone a take killed lies there as the viewers saw them last, until they are told they live
        for (ServerLevel level : this.server.getAllLevels()) {
            for (UUID uuid : this.shownAgain) {
                if (level.getEntity(uuid) instanceof LivingEntity living && !this.pendingAnimations.containsKey(living.getId())) queueAnimation(living, true);
            }
        }
        this.shownAgain.clear();
        syncPoppedTotems(totems);
    }

    /** Sent every tick: a layer or the replay may have just sent the character's items again. */
    private void syncPoppedTotems(Map<LivingEntity, EquipmentSlot> totems) {
        for (LivingEntity entity : this.hiddenTotems.keySet()) {
            if (!totems.containsKey(entity) && !entity.isRemoved()) syncEquipment(entity);
        }
        for (Map.Entry<LivingEntity, EquipmentSlot> entry : totems.entrySet()) {
            LivingEntity entity = entry.getKey();
            send((ServerLevel) entity.level(), new ClientboundSetEquipmentPacket(entity.getId(), List.of(Pair.of(entry.getValue(), ItemStack.EMPTY))));
        }
        this.hiddenTotems = totems;
    }

    /** Actor and NPC layers build their poses before the take applies its hits, and send them afterwards. */
    public FlashbackOverdubAnimation applyDamageToPose(LivingEntity actor, FlashbackOverdubAnimation pose) {
        if (!this.reactedEntities.containsKey(actor)) return pose;
        return new FlashbackOverdubAnimation(pose.entityId(), pose.entityUuid(), pose.authoritative(),
            pose.attackAnim(), pose.previousAttackAnim(), pose.swingTime(), pose.swinging(), pose.swingOffHand(),
            pose.usingItem(), pose.useOffHand(), pose.useItemRemaining(), actor.hurtTime, pose.hurtDuration(), actor.deathTime,
            pose.actorTimelineTick(), pose.actorWalkPosition(), pose.actorWalkSpeed(), pose.actorWalkPreviousSpeed(),
            pose.actorWalkScale(), pose.actorHeadYaw(), pose.actorBodyYaw());
    }

    /**
     * The last step of a swing is drawn on the way to the next tick, in which the arm is at rest or strikes again. A take
     * that wasn't played by someone may not say so there: the arm would snap back from the middle of its way.
     */
    private static void finishSwing(LivingEntity entity, OverdubTake.ActorFrame before) {
        float phase = before.data().getFloatOr("OverdubAttackAnim", 0);
        if (!before.swinging() || phase <= entity.attackAnim || entity.oAttackAnim != 0) return;
        InteractionHand hand = hand(before.swingHand());
        if (entity.swinging && entity.swingingArm != hand) return;
        entity.oAttackAnim = phase;
        entity.swingingArm = hand;
    }

    private int allocateEntityId() {
        // A separate negative range keeps packet IDs from both recordings independent.
        while (true) {
            int id = this.nextEntityId--;
            boolean present = false;
            for (ServerLevel level : this.server.getAllLevels()) if (level.getEntity(id) != null) { present = true; break; }
            if (!present) return id;
        }
    }

    private void syncEquipment(LivingEntity entity) {
        List<Pair<EquipmentSlot, ItemStack>> equipment = new ArrayList<>();
        for (EquipmentSlot slot : EquipmentSlot.values()) equipment.add(Pair.of(slot, entity.getItemBySlot(slot).copy()));
        send((ServerLevel) entity.level(), new ClientboundSetEquipmentPacket(entity.getId(), equipment));
    }

    /** True when an entity of the replay itself (not one a take spawned) has this UUID in any level. */
    private boolean inReplay(UUID uuid) {
        for (ServerLevel level : this.server.getAllLevels()) {
            if (level.getEntity(uuid) != null) return true;
        }
        return false;
    }

    private void loadEntity(Entity entity, CompoundTag original, UUID uuid) {
        CompoundTag data = original.copy();
        data.store("UUID", UUIDUtil.CODEC, uuid);
        data.remove("Passengers");
        entity.load(TagValueInput.create(ProblemReporter.DISCARDING, this.server.registryAccess(), data));
    }

    private EntitySnapshot snapshotEntity(Entity entity) {
        TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, this.server.registryAccess());
        entity.saveWithoutId(output);
        List<SynchedEntityData.DataValue<?>> values = new ArrayList<>();
        for (SynchedEntityData.DataItem<?> item : entity.getEntityData().itemsById) values.add(item.value());
        LivingEntity living = entity instanceof LivingEntity value ? value : null;
        CompoundTag data = output.buildResult();
        if (living != null) FlashbackOverdubAnimation.writeToData(living, data);
        return new EntitySnapshot(data, values, entity.getYHeadRot(), living == null ? 0 : living.hurtTime,
            living == null ? 0 : living.deathTime, living == null ? 0 : living.swingTime, living != null && living.swinging);
    }

    private void queueAnimation(LivingEntity entity, boolean authoritative) {
        this.pendingAnimations.put(entity.getId(), new AnimationUpdate(entity.level().dimension(),
            FlashbackOverdubAnimation.capture(entity, authoritative)));
    }

    /** Run after entity tracking and FlashbackForceClientTick, before FinishedServerTick. */
    public void sendAnimationUpdates() {
        for (Map.Entry<Integer, AnimationUpdate> entry : this.activeAnimations.entrySet()) {
            if (!this.pendingAnimations.containsKey(entry.getKey())) {
                AnimationUpdate previous = entry.getValue();
                sendAnimation(previous.dimension(), previous.packet().released());
            }
        }
        this.activeAnimations.clear();
        for (AnimationUpdate update : this.pendingAnimations.values()) {
            sendAnimation(update.dimension(), update.packet());
            if (update.packet().authoritative()) this.activeAnimations.put(update.packet().entityId(), update);
        }
        for (LoadedTake loaded : this.loadedTakes.values()) {
            sendEntrance(loaded);
            sendEntityEntrances(loaded);
        }
    }

    /**
     * The same for the horse under a character and every other animal or monster of the take, and for a display that
     * glides: a character may sit on it, and would stand still for a tick while the horse beside it already walks.
     */
    private void sendEntityEntrances(LoadedTake loaded) {
        boolean exportBegins = Flashback.EXPORT_JOB != null && loaded.entitiesExport != Flashback.EXPORT_JOB;
        loaded.entitiesExport = Flashback.EXPORT_JOB;
        int tick = loaded.lastEntitiesTick, shown = loaded.shownEntitiesTick;
        loaded.shownEntitiesTick = tick;
        if (exportBegins || tick != shown) {
            for (Entity display : loaded.enteredDisplays) {
                send((ServerLevel) display.level(), ServerPlayNetworking.createClientboundPacket(FlashbackOverdubAnimation.endOfEntrance(display)));
            }
            loaded.enteredDisplays = List.of();
        }
        if (exportBegins || tick != shown && tick != shown + 1) {
            loaded.entityEntrances = tick < 0 || loaded.entitiesEnded ? List.of() : entityEntrances(loaded, tick);
        } else if (tick != shown) {
            loaded.entityEntrances = List.of();
        }
        for (var entrance : loaded.entityEntrances) {
            for (ServerPlayer viewer : this.server.getReplayViewers()) {
                if (viewer.level().dimension().equals(entrance.getKey())) ServerPlayNetworking.send(viewer, entrance.getValue());
            }
        }
    }

    private static List<Map.Entry<ResourceKey<Level>, com.moulberry.flashback.packet.FlashbackActorEntrance>> entityEntrances(LoadedTake loaded, int tick) {
        Map<UUID, Entity> walkers = new HashMap<>();
        loaded.entities.forEach((uuid, entity) -> {
            if ((entity instanceof net.minecraft.world.entity.LivingEntity || entity instanceof net.minecraft.world.entity.Display) && !entity.isRemoved()) walkers.put(uuid, entity);
        });
        if (walkers.isEmpty()) return List.of();
        int first = OverdubEntrance.firstTick(tick);
        Map<UUID, OverdubEntrance.Place[]> places = new HashMap<>();
        Map<UUID, Integer> glides = new HashMap<>();
        for (int i = first; i <= tick; i++) {
            OverdubTake.Frame frame = loaded.frameAt(i);
            if (frame == null) continue;
            for (OverdubTake.EntityFrame entity : frame.entities()) {
                if (!walkers.containsKey(entity.uuid())) continue;
                glides.put(entity.uuid(), walkers.get(entity.uuid()) instanceof net.minecraft.world.entity.Display
                    ? entity.data().getIntOr("teleport_duration", 0) : OverdubEntrance.GLIDE);
                Fate fate = loaded.fates.get(entity.uuid());
                places.computeIfAbsent(entity.uuid(), uuid -> new OverdubEntrance.Place[tick - first + 1])[i - first] = OverdubEntrance.Place.of(
                    loaded.tweak.entity(entity.data(), fate == null ? null : fate.first, fate == null ? null : fate.last));
            }
        }
        List<Map.Entry<ResourceKey<Level>, com.moulberry.flashback.packet.FlashbackActorEntrance>> result = new ArrayList<>();
        List<Entity> displays = new ArrayList<>();
        places.forEach((uuid, of) -> {
            Entity entity = walkers.get(uuid);
            int glide = glides.get(uuid);
            // A display that doesn't glide jumps from place to place
            if (glide <= 0) return;
            var entrance = OverdubEntrance.at(entity.getId(), i -> of[i - first], tick, true, glide);
            if (entrance == null) return;
            result.add(Map.entry(entity.level().dimension(), entrance));
            if (entity instanceof net.minecraft.world.entity.Display) displays.add(entity);
        });
        loaded.enteredDisplays = displays;
        return result;
    }

    /**
     * Compares with what the viewer saw last, not with the last tick that was played: a jump plays the ticks from the
     * start of the recording up to its target at once, and the viewer gets to see none of them.
     */
    private void sendEntrance(LoadedTake loaded) {
        OverdubActor player = loaded.actor;
        if (player == null || player.isRemoved() || loaded.lastActorTick < 0) {
            loaded.shownActorTick = -1;
            loaded.entrance = null;
            return;
        }
        boolean exportBegins = Flashback.EXPORT_JOB != null && loaded.export != Flashback.EXPORT_JOB;
        loaded.export = Flashback.EXPORT_JOB;
        int tick = loaded.lastActorTick, shown = loaded.shownActorTick;
        loaded.shownActorTick = tick;
        if (loaded.actorEnded) {
            loaded.entrance = null;
        } else if (exportBegins || shown < 0 || tick != shown && tick != shown + 1) {
            loaded.entrance = OverdubEntrance.at(player.getId(), i -> {
                OverdubTake.Frame at = loaded.frameAt(i);
                return at == null || at.actor() == null ? null : OverdubEntrance.Place.of(loaded.tweak.actor(at.actor()));
            }, tick, false, OverdubEntrance.GLIDE);
        } else if (tick != shown) {
            loaded.entrance = null;
        }
        if (loaded.entrance == null) return;
        for (ServerPlayer viewer : this.server.getReplayViewers()) {
            if (viewer.level() == player.level()) ServerPlayNetworking.send(viewer, loaded.entrance);
        }
    }

    private void sendAnimation(ResourceKey<Level> dimension, FlashbackOverdubAnimation packet) {
        for (ServerPlayer viewer : this.server.getReplayViewers()) {
            if (viewer.level().dimension() == dimension) ServerPlayNetworking.send(viewer, packet);
        }
    }

    /**
     * Whether a take's block stands at {@code position} this tick. A take's blocks are on top of the Studio's (pastes,
     * builds in the world): the character of a take can break a pasted block or build onto it. The Studio layer then
     * keeps its block under the take's ({@link #setBeneath}) instead of in the world.
     */
    public boolean coversBlock(ServerLevel level, long position) {
        var covered = this.coveredBlocks.get(level);
        return covered != null && covered.containsKey(position);
    }

    /** The block under a take's block (what comes back when the take lets go of the position), or null when no take covers it. */
    public @Nullable BlockState beneath(ServerLevel level, long position) {
        var covered = this.coveredBlocks.get(level);
        BlockKey key = covered == null ? null : covered.get(position);
        BlockSnapshot snapshot = key == null ? null : this.originalBlocks.get(key);
        return snapshot == null ? null : snapshot.state();
    }

    /** The block entity data kept with {@link #beneath}, or null. */
    public @Nullable CompoundTag beneathData(ServerLevel level, long position) {
        var covered = this.coveredBlocks.get(level);
        BlockKey key = covered == null ? null : covered.get(position);
        BlockSnapshot snapshot = key == null ? null : this.originalBlocks.get(key);
        return snapshot == null ? null : snapshot.blockEntity();
    }

    /** Puts another block under a take's block; false when no take covers the position. */
    public boolean setBeneath(ServerLevel level, long position, BlockState state, @Nullable CompoundTag blockEntity) {
        var covered = this.coveredBlocks.get(level);
        BlockKey key = covered == null ? null : covered.get(position);
        if (key == null || !this.originalBlocks.containsKey(key)) return false;
        this.originalBlocks.put(key, new BlockSnapshot(state, blockEntity));
        return true;
    }

    private BlockSnapshot snapshotBlock(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        BlockEntity entity = state.hasBlockEntity() ? level.getBlockEntity(pos) : null;
        return new BlockSnapshot(state, entity == null ? null : entity.saveWithFullMetadata(this.server.registryAccess()));
    }

    private void setBlock(ServerLevel level, BlockPos pos, BlockState state, @Nullable CompoundTag blockEntityData) {
        ((LevelChunkExt) level.getChunkAt(pos)).flashback$setBlockStateWithoutUpdates(pos, state);
        if (blockEntityData != null) {
            BlockEntity blockEntity = level.getBlockEntity(pos);
            if (blockEntity != null) blockEntity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, this.server.registryAccess(), blockEntityData));
        }
    }

    @Nullable
    private ServerLevel level(String dimension) {
        if (this.lastLevel != null && dimension.equals(this.levelName)) return this.lastLevel;
        this.levelName = dimension;
        return this.lastLevel = findLevel(dimension);
    }

    @Nullable
    private ServerLevel findLevel(String dimension) {
        // Asked for every overlay block on every tick: the name is parsed once
        ResourceKey<net.minecraft.world.level.Level> key = this.dimensions.computeIfAbsent(dimension, name -> {
            Identifier identifier = Identifier.tryParse(name);
            return identifier == null ? null : ResourceKey.create(Registries.DIMENSION, identifier);
        });
        if (key == null) return null;
        // A take recorded in a server dimension (exported as the Overworld) plays where the replay is
        if (key.equals(net.minecraft.world.level.Level.OVERWORLD)) {
            ServerLevel alias = serverDimensionOfReplay();
            if (alias != null) return alias;
        }
        return this.server.getLevel(key);
    }

    /**
     * The level the replay is watched in when its takes are recorded in an Overworld copy of it (a server's own
     * world of any name, or a dimension with a custom type or build height), else null.
     */
    private @Nullable ServerLevel serverDimensionOfReplay() {
        for (ServerPlayer viewer : this.server.getReplayViewers()) {
            ServerLevel level = viewer.level();
            if (level.dimension().equals(net.minecraft.world.level.Level.OVERWORLD)) return null;
            return com.moulberry.flashback.worldexport.ReplayWorldSnapshot.exportDimension(level)
                .equals(net.minecraft.world.level.Level.OVERWORLD) ? level : null;
        }
        return null;
    }

    private void send(ServerLevel level, Packet<?> packet) {
        for (ServerPlayer viewer : this.server.getReplayViewers()) {
            if (viewer.level() == level) viewer.connection.send(packet);
        }
    }

    private static InteractionHand hand(String name) {
        try { return InteractionHand.valueOf(name); } catch (IllegalArgumentException | NullPointerException ignored) { return InteractionHand.MAIN_HAND; }
    }

    private static UUID remapUuid(UUID take, UUID original) {
        return UUID.nameUUIDFromBytes(("flashback-overdub:" + take + ":" + original).getBytes(StandardCharsets.UTF_8));
    }

    private record BlockKey(String dimension, long position) {
        BlockKey {
            // One object for each name, so comparing two of them is quick
            dimension = dimension.intern();
        }

        @Override
        public int hashCode() {
            return Long.hashCode(this.position * 0x9E3779B97F4A7C15L);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof BlockKey key && key.position == this.position && key.dimension.equals(this.dimension);
        }
    }
    private record BlockSnapshot(BlockState state, @Nullable CompoundTag blockEntity) {}
    private record AppliedBlock(BlockState state, @Nullable CompoundTag blockEntity) {}
    private record EntitySnapshot(CompoundTag data, List<SynchedEntityData.DataValue<?>> syncedData, float headYaw,
                                  int hurtTime, int deathTime, int swingTime, boolean swinging) {}
    private record AnimationUpdate(ResourceKey<Level> dimension, FlashbackOverdubAnimation packet) {}
    private record ReactionSnapshot(double x, double y, double z, int hurtTime, int deathTime) {}
    /**
     * @param placed the character stands at {@code x, y, z} ({@code weight} 1) or on the way from there back to
     *               its path (towards 0); otherwise it stands {@code dx, dy, dz} off its path
     */
    private record PendingReaction(double dx, double dy, double dz, int hurtTime, int deathTime, boolean flash,
                                   boolean placed, double x, double y, double z, double weight, boolean pop, int totemHand) {
        boolean isNothing() {
            return !this.placed && this.dx == 0 && this.dy == 0 && this.dz == 0 && this.hurtTime == 0 && this.deathTime == 0
                && !this.pop && this.totemHand == 0;
        }

        PendingReaction plus(PendingReaction other) {
            boolean add = !this.placed && !other.placed;
            PendingReaction where = other.placed || !this.placed ? other : this;
            return new PendingReaction(add ? this.dx + other.dx : where.dx, add ? this.dy + other.dy : where.dy,
                add ? this.dz + other.dz : where.dz, Math.max(this.hurtTime, other.hurtTime),
                Math.max(this.deathTime, other.deathTime), this.flash || other.flash, where.placed, where.x, where.y, where.z, where.weight,
                this.pop || other.pop, other.totemHand != 0 ? other.totemHand : this.totemHand);
        }
    }

    private static final class OverdubActor extends FlashbackFakePlayer {
        OverdubActor(ReplayServer server, ServerLevel level, GameProfile profile) {
            super(server, level, profile, ClientInformation.createDefault());
        }
        @Override public boolean isSpectator() { return false; }
        @Override public boolean isCreative() { return true; }
        void applyFallFlying(boolean flying) { this.setSharedFlag(7, flying); }
        void applyStatus(boolean invisible) {
            this.setSharedFlagOnFire(this.getRemainingFireTicks() > 0);
            this.setInvisible(invisible);
        }

        /** What the server works out from the effects; in a replay vanilla's update of it is switched off. */
        private void applyEffects(CompoundTag data) {
            if (!data.contains("active_effects") && !this.getActiveEffects().isEmpty()) this.removeAllEffects();
            var effects = this.getActiveEffects();
            this.getEntityData().set(LivingEntity.DATA_EFFECT_PARTICLES, effects.stream()
                .filter(net.minecraft.world.effect.MobEffectInstance::isVisible)
                .map(net.minecraft.world.effect.MobEffectInstance::getParticleOptions).toList());
            this.getEntityData().set(LivingEntity.DATA_EFFECT_AMBIENCE_ID, LivingEntity.areAllEffectsAmbient(effects));
            this.setSharedFlag(6, this.hasGlowingTag() || this.hasEffect(net.minecraft.world.effect.MobEffects.GLOWING));
        }

        /** Synced data the saved player doesn't hold. Takes older than this show all skin layers and the right hand. */
        void applyLook(CompoundTag data, net.minecraft.world.entity.player.@Nullable Player source) {
            byte parts = source != null ? source.getEntityData().get(net.minecraft.world.entity.Avatar.DATA_PLAYER_MODE_CUSTOMISATION)
                : data.getByteOr(OverdubRecorder.MODEL_PARTS_KEY, (byte) 0x7f);
            net.minecraft.world.entity.HumanoidArm arm = source != null ? source.getEntityData().get(net.minecraft.world.entity.Avatar.DATA_PLAYER_MAIN_HAND)
                : data.getBooleanOr(OverdubRecorder.LEFT_HANDED_KEY, false) ? net.minecraft.world.entity.HumanoidArm.LEFT : net.minecraft.world.entity.HumanoidArm.RIGHT;
            this.getEntityData().set(net.minecraft.world.entity.Avatar.DATA_PLAYER_MODE_CUSTOMISATION, parts);
            this.getEntityData().set(net.minecraft.world.entity.Avatar.DATA_PLAYER_MAIN_HAND, arm);
            this.setArrowCount(data.getIntOr(OverdubRecorder.ARROWS_KEY, 0));
            this.setStingerCount(data.getIntOr(OverdubRecorder.STINGERS_KEY, 0));
            this.setLivingEntityFlag(4, data.getBooleanOr(OverdubRecorder.SPIN_KEY, false));
            this.applyEffects(data);
        }
    }

    private static boolean dead(CompoundTag data) {
        return data.getIntOr("OverdubDeathTime", 0) > 0 || data.contains("Health") && data.getFloatOr("Health", 1f) <= 0;
    }

    /** What a take did to one entity, read once from its frames. */
    private static final class Fate {
        /** In the replay when the take began (frame zero is the replay as it was). */
        final boolean original;
        final float firstHealth;
        final double firstX, firstY, firstZ;
        final CompoundTag first;
        final boolean living;
        CompoundTag last;
        /** The take hurt, moved or removed it, so the take decides how it looks while it plays. */
        boolean affected;
        boolean deadAtEnd;

        Fate(boolean original, CompoundTag first) {
            this.original = original;
            this.first = first;
            this.living = first.contains("Health");
            this.firstHealth = first.getFloatOr("Health", 0f);
            double[] position = position(first);
            this.firstX = position[0];
            this.firstY = position[1];
            this.firstZ = position[2];
            this.last = first;
        }

        /** Whether it is somewhere else than when the take began. */
        boolean moved(CompoundTag data) {
            double[] position = position(data);
            double dx = position[0] - this.firstX, dy = position[1] - this.firstY, dz = position[2] - this.firstZ;
            return dx * dx + dy * dy + dz * dz > 0.0625;
        }

        void see(CompoundTag data) {
            this.last = data;
            if (this.affected) return;
            if (this.living) {
                // Creatures walk around on their own; only damage says the take touched them
                if (data.getIntOr("OverdubHurtTime", 0) > 0 || data.getFloatOr("Health", this.firstHealth) < this.firstHealth || dead(data)) this.affected = true;
            } else {
                // Things (boats, minecarts, items, stands) only move when something moves them
                double[] position = position(data);
                double dx = position[0] - this.firstX, dy = position[1] - this.firstY, dz = position[2] - this.firstZ;
                if (dx * dx + dy * dy + dz * dz > 0.01) this.affected = true;
            }
        }

        private static double[] position(CompoundTag data) {
            var list = data.getListOrEmpty("Pos");
            if (list.size() < 3) return new double[3];
            return new double[]{list.getDoubleOr(0, 0), list.getDoubleOr(1, 0), list.getDoubleOr(2, 0)};
        }
    }

    private final class LoadedTake {
        final OverdubTake take;
        // Who the character is in the world: the take's own actor, or the stand-in of an "Oczy" clip
        final UUID actorIdentity;
        final Map<BlockKey, AppliedBlock> blocks = new LinkedHashMap<>();
        final Map<UUID, Entity> entities = new HashMap<>();
        final Map<UUID, Integer> knownEntityFirstTick = new HashMap<>();
        final Map<UUID, Fate> fates = new HashMap<>();
        final OverdubActorEvents events = new OverdubActorEvents();
        // Of every frame that changed any
        final java.util.TreeMap<Integer, List<OverdubTake.BlockChange>> changedBlocks = new java.util.TreeMap<>();
        @Nullable OverdubActorEvents.Crack shownCrack;
        boolean actorDeadAtEnd;
        OverdubActor actor;
        // The screen the character has open in the frame shown now (PlayerGuiState#toNbt), null when none
        @Nullable CompoundTag gui;
        OverdubTake.ActorFrame lastActor;
        int appliedBlocksTick = -1;
        int lastActorTick = -1;
        /** The tick of the character the viewer got last. */
        int shownActorTick = -1;
        boolean actorEnded = false;
        int shownEntitiesTick = -1;
        boolean entitiesEnded = false;
        private @Nullable Object entitiesExport = null;
        List<Map.Entry<ResourceKey<Level>, com.moulberry.flashback.packet.FlashbackActorEntrance>> entityEntrances = List.of();
        List<Entity> enteredDisplays = List.of();
        int lastReactionTick = -1;
        int lastEntitiesTick = -1;
        OverdubTweak tweak = OverdubTweak.NONE;
        // Cracks that no character makes: the breaker id by block
        final Map<Long, Integer> cracks = new HashMap<>();
        final Set<BlockPos> lids = new HashSet<>();
        int actorSpawnedAt;
        // The fishing hook and the lightning shown on the viewers' clients only: entity id, and the server tick a bolt struck
        int hookId;
        int hookOwner;
        final Map<Integer, Integer> bolts = new HashMap<>();

        void tweak(@Nullable OverdubTweak changed) {
            if (changed == null) changed = OverdubTweak.NONE;
            if (changed.equals(this.tweak)) return;
            this.tweak = changed;
            // Blocks and cracks were put at the old place
            this.blocks.clear();
            this.appliedBlocksTick = -1;
            removeBlockEffects();
        }

        void removeBlockEffects() {
            if (this.cracks.isEmpty() && this.lids.isEmpty()) return;
            ServerLevel level = level(this.take.dimension());
            if (level != null) for (BlockPos pos : this.lids) {
                send(level, new net.minecraft.network.protocol.game.ClientboundBlockEventPacket(pos, level.getBlockState(pos).getBlock(), 1, 0));
            }
            this.lids.clear();
            if (level != null) this.cracks.forEach((pos, id) -> send(level, new ClientboundBlockDestructionPacket(id, BlockPos.of(pos), -1)));
            this.cracks.clear();
        }

        void removeHook() {
            if (this.hookId != 0 && this.actor != null) {
                send((ServerLevel) this.actor.level(), new net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket(this.hookId));
            }
            this.hookId = 0;
        }

        void removeBolts() {
            if (!this.bolts.isEmpty() && this.actor != null) {
                send((ServerLevel) this.actor.level(), new net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket(
                    this.bolts.keySet().stream().mapToInt(Integer::intValue).toArray()));
            }
            this.bolts.clear();
        }

        /** A paused client doesn't run a bolt out by itself. */
        void expireBolts() {
            if (this.bolts.isEmpty() || this.actor == null) return;
            int now = server.getTickCount();
            int[] old = this.bolts.entrySet().stream().filter(entry -> now - entry.getValue() > 30).mapToInt(Map.Entry::getKey).toArray();
            if (old.length == 0) return;
            send((ServerLevel) this.actor.level(), new net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket(old));
            for (int id : old) this.bolts.remove(id);
        }

        LoadedTake(OverdubTake take) {
            this(take, take.actorUuid());
        }

        LoadedTake(OverdubTake take, UUID actorIdentity) {
            this.take = take;
            this.actorIdentity = actorIdentity;
            OverdubTake.Frame[] before = new OverdubTake.Frame[1];
            OverdubFrames.scan(take.frames(), frame -> {
                this.events.read(take.frames(), frame, before[0]);
                before[0] = frame;
                if (!frame.blocks().isEmpty()) this.changedBlocks.put(frame.tick(), frame.blocks());
                for (OverdubTake.EntityFrame entity : frame.entities()) {
                    this.knownEntityFirstTick.putIfAbsent(entity.uuid(), frame.tick());
                    Fate fate = this.fates.computeIfAbsent(entity.uuid(), ignored -> new Fate(frame.tick() == 0, entity.data()));
                    // Unchanged entities share one tag between frames
                    if (entity.data() != fate.last) fate.see(entity.data());
                }
            });
            OverdubTake.Frame last = before[0];
            Set<UUID> atEnd = new HashSet<>();
            for (OverdubTake.EntityFrame entity : last.entities()) atEnd.add(entity.uuid());
            for (Map.Entry<UUID, Fate> entry : this.fates.entrySet()) {
                Fate fate = entry.getValue();
                if (!atEnd.contains(entry.getKey())) {
                    // Gone before the take ended: killed, picked up, broken
                    fate.affected = true;
                    fate.deadAtEnd = true;
                } else if (dead(fate.last)) {
                    fate.affected = true;
                    fate.deadAtEnd = true;
                }
            }
            OverdubTake.ActorFrame lastActorFrame = last.actor();
            this.actorDeadAtEnd = lastActorFrame != null && (lastActorFrame.deathTime() > 0 || lastActorFrame.data().getFloatOr("Health", 20f) <= 0);
        }

        private OverdubTake.ActorFrame resting;

        OverdubTake.ActorFrame restingActor(OverdubTake.ActorFrame last) {
            if (this.resting == null) {
                CompoundTag data = last.data().copy();
                data.putFloat("OverdubAttackAnim", 0);
                data.putFloat("OverdubOAttackAnim", 0);
                data.putInt("OverdubSwingTime", 0);
                data.putBoolean("OverdubSwinging", false);
                data.putBoolean("OverdubUsingItem", false);
                data.putInt("OverdubUseItemRemaining", 0);
                data.putInt("OverdubHurtTime", 0);
                this.resting = new OverdubTake.ActorFrame(last.x(), last.y(), last.z(), last.yaw(), last.pitch(), last.headYaw(),
                    last.pose(), last.onGround(), false, last.crouching(), last.swimming(), last.fallFlying(), 0, last.deathTime(),
                    0, false, last.swingHand(), false, last.useHand(), data);
            }
            return this.resting;
        }

        /** How the character stands in the tick the replay jumped to, as long as it stays there. */
        private @Nullable com.moulberry.flashback.packet.FlashbackActorEntrance entrance = null;
        private @Nullable Object export = null;

        @Nullable OverdubTake.Frame frameAt(int tick) {
            // Frames are consecutive from zero
            List<OverdubTake.Frame> frames = this.take.frames();
            return tick < 0 || frames.isEmpty() ? null : frames.get(Math.min(tick, frames.size() - 1));
        }

        void removeActor() {
            if (this.actor != null) {
                UUID uuid = this.actor.getUUID();
                removeHook();
                removeBolts();
                if (this.shownCrack != null) {
                    send((ServerLevel) this.actor.level(), new ClientboundBlockDestructionPacket(this.actor.getId(), BlockPos.of(this.shownCrack.position()), -1));
                    this.shownCrack = null;
                }
                if (!this.actor.isRemoved()) this.actor.discard();
                server.getPlayerList().broadcastAll(new ClientboundPlayerInfoRemovePacket(List.of(uuid)));
                this.actor = null;
            }
            this.lastActor = null;
            this.lastActorTick = -1;
            this.shownActorTick = -1;
            this.gui = null;
        }

        void removeEntities() {
            removeActor();
            for (Entity entity : this.entities.values()) if (!entity.isRemoved()) entity.discard();
            this.entities.clear();
            removeBlockEffects();
            this.lastEntitiesTick = -1;
            this.shownEntitiesTick = -1;
            this.lastReactionTick = -1;
        }
    }
}
