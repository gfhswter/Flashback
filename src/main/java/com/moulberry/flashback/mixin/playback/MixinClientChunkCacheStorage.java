package com.moulberry.flashback.mixin.playback;

import com.moulberry.flashback.Flashback;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.client.multiplayer.ClientChunkCache$Storage")
public class MixinClientChunkCacheStorage {

    @Shadow
    @Final
    private LongOpenHashSet[] removedLoadedChunks;

    @Shadow
    private int updatingSetsIndex;

    /**
     * The renderer applies all removals of a frame after all additions, so a chunk that is dropped and sent again
     * between two frames would never be drawn. Jumping to another place or recording does exactly that.
     */
    @Inject(method = "onChunkAdded", at = @At("HEAD"))
    public void onChunkAdded(LevelChunk chunk, CallbackInfo ci) {
        if (Flashback.isInReplay()) {
            this.removedLoadedChunks[this.updatingSetsIndex].remove(chunk.getPos().pack());
        }
    }

}
