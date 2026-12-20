package com.moulberry.flashback.mixin.worldbuild;

import com.moulberry.flashback.worldbuild.BuildTools;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** While building in a replay, a click on the selection's frame or on the paste preview doesn't reach the world. */
@Mixin(MouseHandler.class)
public class MixinBuildMouse {
    @Inject(method = "onButton", at = @At("HEAD"), cancellable = true)
    private void flashback$button(long window, MouseButtonInfo button, int action, CallbackInfo ci) {
        if (BuildTools.mouseButton(button.button(), action != GLFW.GLFW_RELEASE)) ci.cancel();
    }

    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void flashback$scroll(long window, double x, double y, CallbackInfo ci) {
        if (BuildTools.scroll(y)) ci.cancel();
    }
}
