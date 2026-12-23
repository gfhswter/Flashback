package com.moulberry.flashback.worldbuild;

import com.moulberry.flashback.ext.LevelChunkExt;
import com.moulberry.flashback.keyframe.impl.BuildKeyframe;
import com.moulberry.flashback.keyframe.types.BuildKeyframeType;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.KeyframeTrack;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueInput;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Puts the blocks of the build clips that cover the current tick into the replay's world and keeps what the recording
 * has there, so a clip can be switched off, moved or undone. The layers are: recording, build clips, takes.
 * Server thread only.
 */
public final class BuildLayer {
    /** What this layer holds in one section: the blocks it put there and the recording's blocks under them. */
    private static final class Live {
        @Nullable BuildSection shown;
        final BlockState[] original = new BlockState[BuildSection.SIZE];
        final Int2ObjectOpenHashMap<CompoundTag> originalData = new Int2ObjectOpenHashMap<>();
    }

    private record Active(int start, int track, BuildBlocks blocks) {}

    private final ReplayServer server;
    private final Map<ServerLevel, Long2ObjectOpenHashMap<Live>> live = new IdentityHashMap<>();
    private List<BuildBlocks> shown = List.of();
    private boolean dirty;

    public BuildLayer(ReplayServer server) {
        this.server = server;
    }

    /** After the recording's own changes of this tick, while no take covers anything. */
    public void update(int tick) {
        List<BuildBlocks> active = active(this.server.getEditorState(), tick);
        if (this.live.keySet().removeIf(level -> this.server.getLevel(level.dimension()) != level)) this.dirty = true;
        boolean same = !this.dirty && active.size() == this.shown.size();
        for (int i = 0; same && i < active.size(); i++) same = active.get(i) == this.shown.get(i);
        if (same) return;
        this.shown = active;
        this.dirty = false;
        for (ServerLevel level : this.server.getAllLevels()) {
            String dimension = name(level);
            Long2ObjectOpenHashMap<List<BuildSection>> wanted = new Long2ObjectOpenHashMap<>();
            for (BuildBlocks blocks : active) {
                var sections = blocks.dimensions().get(dimension);
                if (sections == null) continue;
                for (var entry : sections.long2ObjectEntrySet()) {
                    wanted.computeIfAbsent(entry.getLongKey(), ignored -> new ArrayList<>()).add(entry.getValue());
                }
            }
            var held = this.live.computeIfAbsent(level, ignored -> new Long2ObjectOpenHashMap<>());
            for (long key : new LongArrayList(held.keySet())) {
                if (!wanted.containsKey(key)) {
                    show(level, key, held.get(key), null);
                    held.remove(key);
                }
            }
            for (var entry : wanted.long2ObjectEntrySet()) {
                int y = SectionPos.y(entry.getLongKey());
                if (y < level.getMinSectionY() || y > level.getMaxSectionY()) continue;
                show(level, entry.getLongKey(), held.computeIfAbsent(entry.getLongKey(), ignored -> new Live()), BuildSection.merge(entry.getValue()));
            }
        }
    }

    /** The build clips standing at this tick, the one on top last. */
    private static List<BuildBlocks> active(EditorState editor, int tick) {
        List<Active> found = null;
        long stamp = editor.acquireRead();
        try {
            List<KeyframeTrack> tracks = editor.getCurrentScene(stamp).keyframeTracks;
            for (int i = 0; i < tracks.size(); i++) {
                // Asked for every tick, and hardly any project has something built in it
                if (!tracks.get(i).enabled || tracks.get(i).keyframeType != BuildKeyframeType.INSTANCE) continue;
                for (var entry : tracks.get(i).keyframesByTick.headMap(tick, true).entrySet()) {
                    if (entry.getValue() instanceof BuildKeyframe clip && clip.covers(entry.getKey(), tick) && !clip.blocks.isEmpty()) {
                        if (found == null) found = new ArrayList<>();
                        found.add(new Active(entry.getKey(), i, clip.blocks));
                    }
                }
            }
        } finally {
            editor.release(stamp);
        }
        if (found == null) return List.of();
        found.sort(Comparator.comparingInt(Active::start).thenComparingInt(Active::track));
        return found.stream().map(Active::blocks).toList();
    }

    private void show(ServerLevel level, long key, Live live, @Nullable BuildSection wanted) {
        BuildSection old = live.shown;
        if (old == wanted) return;
        LevelChunk chunk = level.getChunk(SectionPos.x(key), SectionPos.z(key));
        for (int i = 0; i < BuildSection.SIZE; i++) {
            BlockState before = old == null ? null : old.state(i), after = wanted == null ? null : wanted.state(i);
            if (before == null && after == null) continue;
            BlockPos pos = pos(key, i);
            if (after == null) {
                write(level, chunk, pos, live.original[i], live.originalData.remove(i));
                live.original[i] = null;
                continue;
            }
            CompoundTag data = wanted.data(i);
            if (before == null) {
                live.original[i] = chunk.getBlockState(pos);
                setData(live, i, data(level, chunk, pos, live.original[i]));
            } else if (before == after && java.util.Objects.equals(old.data(i), data)) {
                continue;
            }
            write(level, chunk, pos, after, data);
        }
        live.shown = wanted;
    }

    private static void setData(Live live, int index, @Nullable CompoundTag data) {
        if (data == null) live.originalData.remove(index);
        else live.originalData.put(index, data);
    }

    private static void write(ServerLevel level, LevelChunk chunk, BlockPos pos, BlockState state, @Nullable CompoundTag data) {
        LevelChunkExt ext = (LevelChunkExt) chunk;
        // A block entity of the same block would keep what was in it
        if (state.hasBlockEntity() && chunk.getBlockState(pos).is(state.getBlock())) ext.flashback$setBlockStateWithoutUpdates(pos, Blocks.AIR.defaultBlockState());
        ext.flashback$setBlockStateWithoutUpdates(pos, state);
        if (data != null) {
            BlockEntity entity = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.IMMEDIATE);
            if (entity != null) entity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data));
        }
        level.getChunkSource().blockChanged(pos);
    }

    static @Nullable CompoundTag data(ServerLevel level, LevelChunk chunk, BlockPos pos, BlockState state) {
        BlockEntity entity = state.hasBlockEntity() ? chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.IMMEDIATE) : null;
        return entity == null ? null : withoutPlace(entity.saveWithFullMetadata(level.registryAccess()));
    }

    private static CompoundTag withoutPlace(CompoundTag data) {
        data.remove("x");
        data.remove("y");
        data.remove("z");
        return data;
    }

    /** The recording sets a block under a build: it is remembered, the build stays. False when nothing is built there. */
    public boolean recordingSets(ServerLevel level, BlockPos pos, BlockState state) {
        Live live = live(level, pos);
        if (live == null) return false;
        int index = BuildSection.index(pos.getX(), pos.getY(), pos.getZ());
        live.original[index] = state;
        live.originalData.remove(index);
        // The recording's packet goes to the viewers as it is, the built block follows it
        level.getChunkSource().blockChanged(pos);
        return true;
    }

    /** The same for what is in the recording's block. */
    public boolean recordingSetsData(ServerLevel level, BlockPos pos, CompoundTag data) {
        Live live = live(level, pos);
        if (live == null) return false;
        live.originalData.put(BuildSection.index(pos.getX(), pos.getY(), pos.getZ()), data.copy());
        return true;
    }

    private @Nullable Live live(ServerLevel level, BlockPos pos) {
        var sections = this.live.get(level);
        Live live = sections == null || sections.isEmpty() ? null : sections.get(SectionPos.asLong(pos));
        return live == null || live.shown == null || live.shown.state(BuildSection.index(pos.getX(), pos.getY(), pos.getZ())) == null ? null : live;
    }

    /** The recording replaced a whole chunk: the builds go back on top of the new one. */
    public void chunkReplaced(ServerLevel level, LevelChunk chunk) {
        var sections = this.live.get(level);
        if (sections == null || sections.isEmpty()) return;
        for (int y = level.getMinSectionY(); y <= level.getMaxSectionY(); y++) {
            long key = SectionPos.asLong(chunk.getPos().x(), y, chunk.getPos().z());
            Live live = sections.get(key);
            if (live == null || live.shown == null) continue;
            for (int i = 0; i < BuildSection.SIZE; i++) {
                BlockState state = live.shown.state(i);
                if (state == null) continue;
                BlockPos pos = pos(key, i);
                live.original[i] = chunk.getBlockState(pos);
                setData(live, i, data(level, chunk, pos, live.original[i]));
                write(level, chunk, pos, state, live.shown.data(i));
            }
        }
    }

    /** A block somebody changed in the world by hand or by a command. */
    record Edit(BlockPos pos, BlockState before, @Nullable CompoundTag beforeData, BlockState after, @Nullable CompoundTag afterData) {}

    /**
     * Takes over blocks that were changed in the world already.
     * @return the same blocks for a clip; {@link BuildBlocks.Change#asRecorded} for those that are the recording's again
     */
    List<BuildBlocks.Change> adopt(ServerLevel level, List<Edit> edits) {
        String dimension = name(level);
        var held = this.live.computeIfAbsent(level, ignored -> new Long2ObjectOpenHashMap<>());
        Map<Long, BuildSection.Builder> builders = new HashMap<>();
        List<BuildBlocks.Change> changes = new ArrayList<>(edits.size());
        var takes = this.server.getOverdubPlayback();
        for (Edit edit : edits) {
            long key = SectionPos.asLong(edit.pos()), at = edit.pos().asLong();
            Live live = held.computeIfAbsent(key, ignored -> new Live());
            BuildSection.Builder builder = builders.computeIfAbsent(key, ignored -> new BuildSection.Builder(live.shown));
            int index = BuildSection.index(edit.pos().getX(), edit.pos().getY(), edit.pos().getZ());
            boolean covered = takes.coversBlock(level, at);
            if (builder.state(index) == null) {
                live.original[index] = covered ? takes.beneath(level, at) : edit.before();
                setData(live, index, covered ? takes.beneathData(level, at) : edit.beforeData());
            }
            if (covered) takes.setBeneath(level, at, edit.after(), edit.afterData());
            builder.set(index, edit.after(), edit.afterData());
            boolean asRecorded = live.original[index] == edit.after() && java.util.Objects.equals(live.originalData.get(index), edit.afterData());
            changes.add(new BuildBlocks.Change(dimension, at, edit.after(), edit.afterData(), asRecorded));
        }
        for (var entry : builders.entrySet()) held.get((long) entry.getKey()).shown = entry.getValue().build();
        this.dirty = true;
        return changes;
    }

    private static BlockPos pos(long section, int index) {
        return new BlockPos((SectionPos.x(section) << 4) + BuildSection.x(index), (SectionPos.y(section) << 4) + BuildSection.y(index), (SectionPos.z(section) << 4) + BuildSection.z(index));
    }

    static String name(ServerLevel level) {
        return level.dimension().identifier().toString();
    }
}
