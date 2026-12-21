package com.moulberry.flashback.mixin.terrain;

import com.moulberry.flashback.visuals.FilmTerrain;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public class MixinLevelRendererTerrain {

    @Inject(method = {"invalidateCompiledGeometry", "resetLevelRenderData"}, at = @At("HEAD"))
    private void startOver(CallbackInfo ci) {
        FilmTerrain.dispose();
    }
}
