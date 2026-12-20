package com.moulberry.flashback.worldbuild;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Notices blocks that are changed in the replay's world by hand, by WorldEdit or by another command, and puts them
 * into a build clip. The recording and the clips write their blocks another way and aren't noticed here.
 */
public final class BuildEdits {
    private record Before(BlockState state, @Nullable CompoundTag data) {}

    /** Sand that falls or water that flows after an edit belongs to it. */
    private static final long SIDE_EFFECTS_NANOS = 5_000_000_000L;

    private final ReplayServer server;
    private final Map<ServerLevel, Long2ObjectLinkedOpenHashMap<Before>> before = new IdentityHashMap<>();
    private final List<BlockPos> openContainer = new ArrayList<>();
    private int acting;
    private boolean ticking;
    private boolean building;
    private long lastAction;

    public BuildEdits(ReplayServer server) {
        this.server = server;
    }

    /** Changes made until {@link #endAction} are meant to stay: a player's click, a command. */
    public void beginAction() {
        this.acting++;
    }

    public void endAction() {
        this.acting--;
    }

    /** Around the server's tick. @param building somebody is in the world in creative or survival, not only watching */
    public void setTicking(boolean ticking, boolean building) {
        this.ticking = ticking;
        this.building = building;
    }

    /** Right before a block of the world changes. */
    public static void changing(Level level, LevelChunk chunk, BlockPos pos) {
        ReplayServer replay = Flashback.getReplayServer();
        if (replay == null || !(level instanceof ServerLevel serverLevel) || serverLevel.getServer() != replay || !replay.isSameThread()) return;
        replay.buildEdits().remember(serverLevel, chunk, pos);
    }

    private void remember(ServerLevel level, LevelChunk chunk, BlockPos pos) {
        if (Flashback.EXPORT_JOB != null) return;
        if (this.acting > 0 || !this.ticking) this.lastAction = System.nanoTime();
        else if (!this.building || System.nanoTime() - this.lastAction > SIDE_EFFECTS_NANOS) return;
        var known = this.before.computeIfAbsent(level, ignored -> new Long2ObjectLinkedOpenHashMap<>());
        if (known.containsKey(pos.asLong())) return;
        BlockState state = chunk.getBlockState(pos);
        known.put(pos.asLong(), new Before(state, BuildLayer.data(level, chunk, pos, state)));
    }

    /** Before a click on a block that can change what is in it (a sign, a chest) and not the block itself. */
    public void clicking(ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) return;
        BlockState state = level.getBlockState(pos);
        this.openContainer.clear();
        this.openContainer.add(pos.immutable());
        if (state.getBlock() instanceof ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            this.openContainer.add(pos.relative(ChestBlock.getConnectedDirection(state)));
        }
        rememberOpened(level);
    }

    /** Before something moves in the container that was opened last. */
    public void rememberOpened(ServerLevel level) {
        for (BlockPos pos : this.openContainer) {
            if (level.isLoaded(pos) && level.getBlockState(pos).hasBlockEntity()) remember(level, level.getChunkAt(pos), pos);
        }
    }

    /** The changes since the last call go into a clip that stands at {@code tick}. */
    public void adopt(int tick) {
        if (this.before.isEmpty()) return;
        Map<ServerLevel, Long2ObjectLinkedOpenHashMap<Before>> changed = new IdentityHashMap<>(this.before);
        this.before.clear();
        List<BuildBlocks.Change> changes = new ArrayList<>();
        for (var entry : changed.entrySet()) {
            ServerLevel level = entry.getKey();
            if (this.server.getLevel(level.dimension()) != level) continue;
            List<BuildLayer.Edit> edits = new ArrayList<>();
            for (var block : entry.getValue().long2ObjectEntrySet()) {
                BlockPos pos = BlockPos.of(block.getLongKey());
                LevelChunk chunk = level.getChunkAt(pos);
                BlockState state = chunk.getBlockState(pos);
                CompoundTag data = BuildLayer.data(level, chunk, pos, state);
                Before old = block.getValue();
                if (old.state() == state && Objects.equals(old.data(), data)) continue;
                edits.add(new BuildLayer.Edit(pos, old.state(), old.data(), state, data));
            }
            if (!edits.isEmpty()) changes.addAll(this.server.buildLayer().adopt(level, edits));
        }
        if (!changes.isEmpty()) BuildTimeline.add(this.server, tick, changes);
    }
}
