package com.moulberry.flashback.scene;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueInput;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Remembers the blocks an attempt at a scene changes, so the next one finds them as they were. Server thread. */
public final class SceneBlocks {
    private record Place(ResourceKey<Level> dimension, long position) {}

    private record Original(BlockState state, @Nullable CompoundTag blockEntity) {}

    // A scene that blows up more than this doesn't get the rest back
    private static final int MOST = 1_000_000;

    private static volatile @Nullable MinecraftServer server;
    private static final Map<Place, Original> originals = new HashMap<>();
    // Everything changed since the world opened: block data may be there now that the replay didn't have
    private static final Set<Place> changed = new HashSet<>();

    private SceneBlocks() {}

    static void open(MinecraftServer opened) {
        originals.clear();
        changed.clear();
        server = opened;
    }

    static void close() {
        server = null;
        originals.clear();
        changed.clear();
    }

    /** From now on {@link #restore} comes back to here. */
    static void mark() {
        originals.clear();
    }

    /** Before a block changes. */
    public static void changing(Level level, BlockPos pos, LevelChunk chunk) {
        MinecraftServer current = server;
        if (current == null || !(level instanceof ServerLevel serverLevel) || serverLevel.getServer() != current || !current.isSameThread()) return;
        Place place = new Place(level.dimension(), pos.asLong());
        if (originals.size() >= MOST || originals.containsKey(place)) return;
        changed.add(place);
        BlockEntity blockEntity = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        originals.put(place, new Original(chunk.getBlockState(pos), blockEntity == null ? null : blockEntity.saveWithFullMetadata(level.registryAccess())));
    }

    /** Block data that is in a world now at the places it was in when it opened, or that changed since. */
    static List<CompoundTag> blockData(ServerLevel level, List<CompoundTag> opened) {
        Set<Long> places = new HashSet<>();
        for (CompoundTag tag : opened) places.add(BlockPos.asLong(tag.getIntOr("x", 0), tag.getIntOr("y", 0), tag.getIntOr("z", 0)));
        for (Place place : changed) if (place.dimension() == level.dimension()) places.add(place.position());
        List<CompoundTag> data = new ArrayList<>();
        for (long place : places) {
            BlockPos pos = BlockPos.of(place);
            BlockEntity blockEntity = level.hasChunkAt(pos) ? level.getBlockEntity(pos) : null;
            if (blockEntity != null) data.add(blockEntity.saveWithFullMetadata(level.registryAccess()));
        }
        return List.copyOf(data);
    }

    /** Puts everything back that changed since the last {@link #mark}. */
    static void restore() {
        MinecraftServer current = server;
        if (current == null) return;
        Map<Place, Original> back = new HashMap<>(originals);
        for (Map.Entry<Place, Original> entry : back.entrySet()) {
            ServerLevel level = current.getLevel(entry.getKey().dimension());
            BlockPos pos = BlockPos.of(entry.getKey().position());
            if (level == null || !level.hasChunkAt(pos)) continue;
            BlockState state = entry.getValue().state();
            // No neighbour updates: the surroundings are put back the same way, nothing should react to it
            level.setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            CompoundTag data = entry.getValue().blockEntity();
            BlockEntity blockEntity = data == null ? null : level.getBlockEntity(pos);
            if (blockEntity == null) continue;
            blockEntity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data));
            blockEntity.setChanged();
            level.sendBlockUpdated(pos, state, state, Block.UPDATE_CLIENTS);
        }
        originals.clear();
    }
}
