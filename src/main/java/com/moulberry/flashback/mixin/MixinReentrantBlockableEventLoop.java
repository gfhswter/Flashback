package com.moulberry.flashback.mixin;

import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.util.thread.ReentrantBlockableEventLoop;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ReentrantBlockableEventLoop.class)
public abstract class MixinReentrantBlockableEventLoop<R extends Runnable> extends BlockableEventLoop<R> {

    protected MixinReentrantBlockableEventLoop(String name, boolean propagatesCrashes) {
        super(name, propagatesCrashes);
    }

    /**
     * A server that is stopping lets other threads run what they have for it themselves. The game counts running tasks
     * in a plain field, so a light thread and the server thread counting at once can lose a step. The server then
     * believes for good that a task is running, and never gets past waiting for its next tick: leaving a take froze.
     * The count is there for tasks within tasks of the server's own thread, those of others don't belong in it.
     */
    @Inject(method = "doRunTask", at = @At("HEAD"), cancellable = true)
    public void doRunTask(R task, CallbackInfo ci) {
        if (!this.isSameThread()) {
            super.doRunTask(task);
            ci.cancel();
        }
    }

}
