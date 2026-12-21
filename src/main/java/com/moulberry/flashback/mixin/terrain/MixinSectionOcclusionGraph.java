package com.moulberry.flashback.mixin.terrain;

import com.moulberry.flashback.visuals.FilmTerrain;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.ChunkLoadingRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SectionOcclusionGraph.class)
public class MixinSectionOcclusionGraph {

    @Inject(method = "update", at = @At("HEAD"))
    private void update(CameraRenderState camera, int fov, ChunkLoadingRenderState chunks, CallbackInfo ci) {
        FilmTerrain.chunksChanged((SectionOcclusionGraph) (Object) this, chunks);
    }

    @Inject(method = "schedulePropagationFrom", at = @At("HEAD"), cancellable = true)
    private void schedulePropagationFrom(SectionRenderDispatcher.RenderSection section, CallbackInfo ci) {
        if (FilmTerrain.builtForOther((SectionOcclusionGraph) (Object) this, section)) {
            ci.cancel();
        }
    }
}
