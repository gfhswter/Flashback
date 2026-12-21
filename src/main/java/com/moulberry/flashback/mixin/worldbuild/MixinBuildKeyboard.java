package com.moulberry.flashback.mixin.worldbuild;

import com.moulberry.flashback.review.ReviewMode;
import com.moulberry.flashback.worldbuild.BuildTools;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.KeyEvent;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The keys of the paste preview (G, R, Enter, Escape) do nothing else while it is open, and those for drawing notes neither. */
@Mixin(KeyboardHandler.class)
public class MixinBuildKeyboard {
    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void flashback$key(long window, int action, KeyEvent event, CallbackInfo ci) {
        if (BuildTools.key(event.key(), action == GLFW.GLFW_PRESS) || ReviewMode.key(event.key(), action)) ci.cancel();
    }
}
