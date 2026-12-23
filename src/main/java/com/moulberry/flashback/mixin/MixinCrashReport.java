package com.moulberry.flashback.mixin;

import net.minecraft.CrashReport;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CrashReport.class)
public class MixinCrashReport {

    @Unique
    private static final String flashback$THREAD = "Crash report preload";

    /**
     * Before anything else the game writes a crash report for practice, which asks Windows about the hardware and its
     * performance counters for 1.5 seconds. That works just as well next to the start of the game.
     */
    @Inject(method = "preload", at = @At("HEAD"), cancellable = true)
    private static void preload(CallbackInfo ci) {
        if (!Thread.currentThread().getName().equals(flashback$THREAD)) {
            Thread thread = new Thread(CrashReport::preload, flashback$THREAD);
            thread.setDaemon(true);
            thread.start();
            ci.cancel();
        }
    }

}
