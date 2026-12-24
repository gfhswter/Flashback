package com.moulberry.flashback.mixin.visuals;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** A film looks the same whatever day it is exported on, so chests are never wrapped as Christmas presents. */
@Mixin(ChestRenderer.class)
public class MixinChestRenderer {

    @ModifyReturnValue(method = "xmasTextures", at = @At("RETURN"))
    private static boolean plainChests(boolean xmas) {
        return false;
    }

}
