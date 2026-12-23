package com.moulberry.flashback.playback;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.action.ActionGamePacket;
import com.moulberry.flashback.action.ActionLevelChunkCached;
import com.moulberry.flashback.action.ActionNextTick;
import com.moulberry.flashback.io.ReplayReader;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Which terrain a recording has anywhere in it, not only what is loaded at one tick: the cached level chunk for every
 * place and every time it was sent. It never changes once made. Made once by reading through the recording's files, without playing them. A take
 * uses it to go on where the terrain of its moment ends.
 */
public final class RecordedTerrain {
    private record World(int segment, ResourceKey<Level> dimension) {}

    // World, then place, then the tick a chunk was sent at and its cache index, after each other
    private final Map<World, Long2ObjectOpenHashMap<IntArrayList>> places = new HashMap<>();

    private RecordedTerrain() {}

    /** One file of a recording: another recording, or the same one written again, isn't equal. */
    private record Part(int start, int segment, String recording, String file, long size, long written) {}

    private record Known(List<Part> parts, RecordedTerrain terrain) {}

    // The replay is opened again after every take, and it is the same recording then
    private static volatile @Nullable Known last;

    /** Any thread. */
    static RecordedTerrain of(TreeMap<Integer, PlayableChunk> recording, RegistryAccess registryAccess,
                              StreamCodec<ByteBuf, Packet<? super ClientGamePacketListener>> codec) {
        List<Part> parts = new ArrayList<>();
        try {
            for (Map.Entry<Integer, PlayableChunk> entry : recording.entrySet()) {
                Path file = entry.getValue().path;
                parts.add(new Part(entry.getKey(), entry.getValue().segment, file.getFileSystem().toString(), file.toString(),
                    Files.size(file), Files.getLastModifiedTime(file).toMillis()));
            }
        } catch (Exception exception) {
            return read(recording, registryAccess, codec);
        }
        Known known = last;
        if (known != null && known.parts.equals(parts)) return known.terrain;
        RecordedTerrain terrain = read(recording, registryAccess, codec);
        last = new Known(List.copyOf(parts), terrain);
        return terrain;
    }

    private static RecordedTerrain read(TreeMap<Integer, PlayableChunk> recording, RegistryAccess registryAccess,
                                StreamCodec<ByteBuf, Packet<? super ClientGamePacketListener>> codec) {
        long started = System.nanoTime();
        Reading reading = new Reading(registryAccess, codec);
        for (Map.Entry<Integer, PlayableChunk> entry : recording.entrySet()) {
            PlayableChunk file = entry.getValue();
            reading.begin(entry.getKey(), file);
            try {
                new ReplayReader(Unpooled.wrappedBuffer(Files.readAllBytes(file.path)), registryAccess).forEachAction(reading::action);
            } catch (Exception exception) {
                Flashback.LOGGER.warn("Unable to look for terrain in {}", file.path, exception);
            }
        }
        Flashback.LOGGER.info("Looked for terrain in {} recording files in {} ms", recording.size(), (System.nanoTime() - started) / 1_000_000);
        return reading.terrain;
    }

    private static final class Reading {
        final RecordedTerrain terrain = new RecordedTerrain();
        final RegistryAccess registryAccess;
        final StreamCodec<ByteBuf, Packet<? super ClientGamePacketListener>> codec;
        // Where each cached chunk of a recording is, by the number of the cache file
        final Map<Integer, LongArrayList> positions = new HashMap<>();
        int loginId = -1, respawnId = -1;
        int segment = -1;
        int tick;
        PlayableChunk file;
        @Nullable ResourceKey<Level> dimension;

        Reading(RegistryAccess registryAccess, StreamCodec<ByteBuf, Packet<? super ClientGamePacketListener>> codec) {
            this.registryAccess = registryAccess;
            this.codec = codec;
            GameProtocols.CLIENTBOUND_TEMPLATE.details().listPackets((type, id) -> {
                if (type == GamePacketTypes.CLIENTBOUND_LOGIN) this.loginId = id;
                else if (type == GamePacketTypes.CLIENTBOUND_RESPAWN) this.respawnId = id;
            });
        }

        void begin(int tick, PlayableChunk file) {
            if (file.segment != this.segment) {
                this.positions.clear();
                this.dimension = null;
            }
            this.segment = file.segment;
            this.tick = tick;
            this.file = file;
        }

        void action(Identifier name, ByteBuf data) {
            if (name.equals(ActionNextTick.INSTANCE.name())) {
                this.tick++;
            } else if (name.equals(ActionLevelChunkCached.INSTANCE.name())) {
                if (this.dimension != null) chunk(new FriendlyByteBuf(data).readVarInt());
            } else if (name.equals(ActionGamePacket.INSTANCE.name())) {
                int id = new FriendlyByteBuf(data.duplicate()).readVarInt();
                if (id != this.loginId && id != this.respawnId) return;
                Packet<?> packet = this.codec.decode(new RegistryFriendlyByteBuf(data, this.registryAccess));
                if (packet instanceof ClientboundLoginPacket login) this.dimension = login.commonPlayerSpawnInfo().dimension();
                else if (packet instanceof ClientboundRespawnPacket respawn) this.dimension = respawn.commonPlayerSpawnInfo().dimension();
            }
        }

        private void chunk(int index) {
            LongArrayList cache = this.positions.computeIfAbsent(index / ReplayChunkCache.CHUNK_CACHE_SIZE, this.file.chunkCache::readPositions);
            int at = index % ReplayChunkCache.CHUNK_CACHE_SIZE;
            if (at >= cache.size()) return;
            IntArrayList versions = this.terrain.places.computeIfAbsent(new World(this.segment, this.dimension), ignored -> new Long2ObjectOpenHashMap<>())
                .computeIfAbsent(cache.getLong(at), ignored -> new IntArrayList());
            // Every file of a recording begins with all that is loaded
            if (!versions.isEmpty() && versions.getInt(versions.size() - 1) == index) return;
            versions.add(this.tick);
            versions.add(index);
        }
    }

    /** Every place the recording has terrain for in this world. */
    LongSet places(int segment, ResourceKey<Level> dimension) {
        Long2ObjectOpenHashMap<IntArrayList> found = this.places.get(new World(segment, dimension));
        return found == null ? LongSets.emptySet() : found.keySet();
    }

    /**
     * The cache index of the chunk at a place as the recording had it at {@code tick}: sent last before it, or the
     * first one after it when it came later. -1 when the recording never was there.
     */
    int at(int segment, ResourceKey<Level> dimension, long pos, int tick) {
        Long2ObjectOpenHashMap<IntArrayList> world = this.places.get(new World(segment, dimension));
        IntArrayList versions = world == null ? null : world.get(pos);
        if (versions == null) return -1;
        int index = versions.getInt(1);
        for (int i = 2; i < versions.size() && versions.getInt(i) <= tick; i += 2) index = versions.getInt(i + 1);
        return index;
    }
}
