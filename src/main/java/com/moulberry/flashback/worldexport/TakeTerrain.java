package com.moulberry.flashback.worldexport;

import com.moulberry.flashback.Flashback;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * The terrain a recording has outside of what was loaded when a take began. Copying all of it would make a take take
 * long to open, so it is put into the world of the take where its player goes, before they can see it missing.
 */
public final class TakeTerrain {
    /** Terrain waiting to be needed, as it is in the recording. */
    public record Source(Long2ObjectMap<ClientboundLevelChunkWithLightPacket> chunks, PalettedContainerFactory containers, int minSectionY, int sections) {
        private ReplayWorldSnapshot.Chunk chunk(ClientboundLevelChunkWithLightPacket packet) {
            int x = packet.getX(), z = packet.getZ();
            var data = packet.getChunkData();
            LevelChunkSection[] sections = new LevelChunkSection[this.sections];
            var buffer = data.getReadBuffer();
            for (int i = 0; i < sections.length; i++) {
                sections[i] = new LevelChunkSection(this.containers);
                sections[i].read(buffer);
            }
            List<CompoundTag> blockEntities = new ArrayList<>();
            data.getBlockEntitiesTagsConsumer(x, z).accept((pos, type, tag) -> {
                CompoundTag full = tag == null ? new CompoundTag() : tag.copy();
                full.putString("id", BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type).toString());
                full.putInt("x", pos.getX());
                full.putInt("y", pos.getY());
                full.putInt("z", pos.getZ());
                blockEntities.add(full);
            });
            return new ReplayWorldSnapshot.Chunk(x, z, this.minSectionY, sections, blockEntities);
        }
    }

    private static final class Active {
        final MinecraftServer server;
        final ResourceKey<Level> dimension;
        final Source source;
        // Places with terrain, from the beginning or put in since
        final LongOpenHashSet present = new LongOpenHashSet();

        Active(MinecraftServer server, ResourceKey<Level> dimension, Source source) {
            this.server = server;
            this.dimension = dimension;
            this.source = source;
        }
    }

    // Beyond what the player sees
    private static final int MARGIN = 4;
    private static final long TICK_BUDGET_NANOS = 15_000_000L;
    /** From how many chunks before the end of the terrain the player is told. */
    private static final int WARNING_CHUNKS = 3;
    private static volatile @Nullable Active active;
    private static volatile int edgeBlocks = -1;

    private TakeTerrain() {}

    static void register() {
        ServerTickEvents.START_SERVER_TICK.register(TakeTerrain::tick);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            Active current = active;
            if (current != null && current.server == server) stop();
        });
    }

    private static void stop() {
        active = null;
        edgeBlocks = -1;
    }

    /** How many blocks from the player of the take the recorded terrain ends, -1 while that is far. */
    public static int edgeBlocks() {
        return edgeBlocks;
    }

    static void start(MinecraftServer server, ReplayWorldSnapshot snapshot) {
        stop();
        Source source = snapshot.moreTerrain();
        if (source == null) return;
        Active started = new Active(server, snapshot.dimension(), source);
        for (ReplayWorldSnapshot.Chunk chunk : snapshot.chunks()) started.present.add(ChunkPos.pack(chunk.x(), chunk.z()));
        active = started;
    }

    private static void tick(MinecraftServer server) {
        Active current = active;
        if (current == null || current.server != server) return;
        ServerLevel level = server.getLevel(current.dimension);
        if (level == null) return;
        int edge = -1;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.level() != level) continue;
            putAround(current, level, player.chunkPosition(), server.getPlayerList().getViewDistance() + MARGIN);
            if (!(player instanceof com.moulberry.flashback.scene.Actor)) edge = edge(current, player);
        }
        edgeBlocks = edge;
    }

    private static void putAround(Active current, ServerLevel level, ChunkPos center, int radius) {
        if (current.source.chunks.isEmpty()) return;
        LongArrayList wanted = new LongArrayList();
        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                long pos = ChunkPos.pack(center.x() + x, center.z() + z);
                if (current.source.chunks.containsKey(pos)) wanted.add(pos);
            }
        }
        if (wanted.isEmpty()) return;
        wanted.sort((a, b) -> Integer.compare(distance(a, center), distance(b, center)));
        var injector = ReplayWorldExporter.injector(level);
        long until = System.nanoTime() + TICK_BUDGET_NANOS;
        for (int i = 0; i < wanted.size() && (i == 0 || System.nanoTime() < until); i++) {
            long pos = wanted.getLong(i);
            ClientboundLevelChunkWithLightPacket packet = current.source.chunks.remove(pos);
            try {
                injector.put(current.source.chunk(packet));
                current.present.add(pos);
            } catch (RuntimeException exception) {
                Flashback.LOGGER.warn("Unable to add recorded terrain at chunk {} {}", packet.getX(), packet.getZ(), exception);
            }
        }
    }

    private static int distance(long pos, ChunkPos center) {
        int x = ChunkPos.getX(pos) - center.x(), z = ChunkPos.getZ(pos) - center.z();
        return x * x + z * z;
    }

    private static int edge(Active current, ServerPlayer player) {
        ChunkPos center = player.chunkPosition();
        double nearest = Double.MAX_VALUE;
        for (int x = center.x() - WARNING_CHUNKS; x <= center.x() + WARNING_CHUNKS; x++) {
            for (int z = center.z() - WARNING_CHUNKS; z <= center.z() + WARNING_CHUNKS; z++) {
                long pos = ChunkPos.pack(x, z);
                if (current.present.contains(pos) || current.source.chunks.containsKey(pos)) continue;
                double dx = Math.max(0, Math.max((x << 4) - player.getX(), player.getX() - (x << 4) - 16));
                double dz = Math.max(0, Math.max((z << 4) - player.getZ(), player.getZ() - (z << 4) - 16));
                nearest = Math.min(nearest, Math.max(dx, dz));
            }
        }
        return nearest == Double.MAX_VALUE ? -1 : (int) nearest;
    }
}
