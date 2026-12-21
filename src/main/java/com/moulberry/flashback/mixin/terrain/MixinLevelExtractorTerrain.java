package com.moulberry.flashback.mixin.terrain;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.visuals.FilmTerrain;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelExtractor.class)
public class MixinLevelExtractorTerrain {

    @WrapMethod(method = "extract")
    private void extract(DeltaTracker deltaTracker, Camera camera, float partialTick, Operation<Void> original) {
        original.call(deltaTracker, camera, partialTick);
        if (Flashback.isInReplay()) {
            FilmTerrain.finish(Minecraft.getInstance(), () -> original.call(deltaTracker, camera, partialTick));
        }
    }

    @Inject(method = "setSectionDirty(IIIZ)V", at = @At("TAIL"))
    private void setSectionDirty(int x, int y, int z, boolean byPlayer, CallbackInfo ci) {
        FilmTerrain.changed(x, y, z, byPlayer);
    }
}
