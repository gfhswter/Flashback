package com.moulberry.flashback.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The map of loaded chunks is drawn as one rectangle for every chunk, and the game compares each of them with those
 * before it. That took half of the time of the whole screen, which is shown whenever a replay or a take opens.
 * Neighbours of one colour are drawn as one rectangle here, the picture is the same.
 */
@Mixin(LevelLoadingScreen.class)
public class MixinLevelLoadingScreen {

    // The rectangle that isn't drawn yet. Only the render thread draws
    @Unique
    private static boolean flashback$waiting;
    @Unique
    private static int flashback$x0, flashback$y0, flashback$x1, flashback$y1, flashback$color;

    @WrapOperation(method = "extractChunksForRendering", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;fill(IIIII)V", ordinal = 1))
    private static void extractChunksForRendering_fill(GuiGraphicsExtractor graphics, int x0, int y0, int x1, int y1, int color, Operation<Void> original) {
        if (flashback$waiting && x0 == flashback$x0 && x1 == flashback$x1 && y0 == flashback$y1 && color == flashback$color) {
            flashback$y1 = y1;
            return;
        }
        if (flashback$waiting) {
            original.call(graphics, flashback$x0, flashback$y0, flashback$x1, flashback$y1, flashback$color);
        }
        flashback$waiting = true;
        flashback$x0 = x0;
        flashback$y0 = y0;
        flashback$x1 = x1;
        flashback$y1 = y1;
        flashback$color = color;
    }

    @Inject(method = "extractChunksForRendering", at = @At("RETURN"))
    private static void extractChunksForRendering_last(GuiGraphicsExtractor graphics, int x, int y, int size, int margin,
            net.minecraft.server.level.progress.ChunkLoadStatusView view, CallbackInfo ci) {
        if (flashback$waiting) {
            flashback$waiting = false;
            graphics.fill(flashback$x0, flashback$y0, flashback$x1, flashback$y1, flashback$color);
        }
    }

}
