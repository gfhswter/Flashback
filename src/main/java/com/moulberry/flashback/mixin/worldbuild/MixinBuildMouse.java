package com.moulberry.flashback.mixin.worldbuild;

import com.moulberry.flashback.review.ReviewMode;
import com.moulberry.flashback.worldbuild.BuildTools;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** While building in a replay, a click on the selection's frame or on the paste preview doesn't reach the world. Neither does one that draws a note. */
@Mixin(MouseHandler.class)
public class MixinBuildMouse {
    @Inject(method = "onButton", at = @At("HEAD"), cancellable = true)
    private void flashback$button(long window, MouseButtonInfo button, int action, CallbackInfo ci) {
        boolean down = action != GLFW.GLFW_RELEASE;
        if (BuildTools.mouseButton(button.button(), down) || ReviewMode.mouseButton(button.button(), down)) ci.cancel();
    }

    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void flashback$scroll(long window, double x, double y, CallbackInfo ci) {
        if (BuildTools.scroll(y) || ReviewMode.scroll(y)) ci.cancel();
    }
}
