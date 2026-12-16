package com.moulberry.flashback.playback;

import com.moulberry.flashback.io.ReplayReader;
import com.moulberry.flashback.record.FlashbackChunkMeta;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;

import java.io.IOException;
import java.lang.ref.SoftReference;
import java.nio.file.Files;
import java.nio.file.Path;

public class PlayableChunk {

    public final FlashbackChunkMeta chunkMeta;
    public final Path path;
    /** Which recording of a project this belongs to, 0 in a normal replay. */
    public final int segment;
    public final ReplayChunkCache chunkCache;
    private SoftReference<ReplayReader> replayReader;

    public PlayableChunk(FlashbackChunkMeta chunkMeta, Path path, int segment, ReplayChunkCache chunkCache) {
        this.chunkMeta = chunkMeta;
        this.path = path;
        this.segment = segment;
        this.chunkCache = chunkCache;
    }

    /** Two recordings number their cached level chunks from 0, this tells them apart. */
    public int uniqueCachedChunkId(int index) {
        return (this.segment << 24) + index;
    }

    public ReplayReader getOrLoadReplayReader(RegistryAccess registryAccess) {
        ReplayReader replayReader = this.replayReader == null ? null : this.replayReader.get();

        if (replayReader == null) {
            try {
                byte[] bytes = Files.readAllBytes(this.path);
                replayReader = new ReplayReader(Unpooled.wrappedBuffer(bytes), registryAccess);
                this.replayReader = new SoftReference<>(replayReader);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }

        replayReader.changeRegistryAccess(registryAccess);
        return replayReader;
    }



}
