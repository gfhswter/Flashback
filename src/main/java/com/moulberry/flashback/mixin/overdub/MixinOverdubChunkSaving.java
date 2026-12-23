package com.moulberry.flashback.mixin.overdub;

import com.moulberry.flashback.overdub.OverdubSession;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ChunkMap.class)
public class MixinOverdubChunkSaving {

    @Shadow
    @Final
    private ServerLevel level;

    /** The world of a finished take is deleted right after it is closed, so its terrain isn't written before that. */
    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void save(CallbackInfoReturnable<Boolean> cir) {
        if (OverdubSession.isThrowingAway(this.level.getServer())) {
            cir.setReturnValue(false);
        }
    }

}
