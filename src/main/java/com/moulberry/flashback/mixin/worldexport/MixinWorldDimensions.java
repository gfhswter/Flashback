package com.moulberry.flashback.mixin.worldexport;

import com.moulberry.flashback.worldexport.VoidDimensions;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps worlds exported from a replay from being marked as experimental because of their empty nether and end
 */
@Mixin(WorldDimensions.class)
public class MixinWorldDimensions {

    @Inject(method = "isVanillaLike", at = @At("HEAD"), cancellable = true)
    private static void isVanillaLike(ResourceKey<LevelStem> key, LevelStem dimension, CallbackInfoReturnable<Boolean> cir) {
        if (VoidDimensions.isEmptyDimension(key, dimension)) {
            cir.setReturnValue(true);
        }
    }

}
