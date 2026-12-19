package com.moulberry.flashback.mixin.overdub;

import com.moulberry.flashback.overdub.OverdubRecorder;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The stars of a critical or enchanted hit by the player of a take: the server only tells the clients. */
@Mixin(ServerPlayer.class)
public abstract class MixinOverdubPlayerHits {

    @Inject(method = "crit", at = @At("HEAD"))
    private void flashback$noteCrit(Entity target, CallbackInfo ci) {
        OverdubRecorder.noteCrit((ServerPlayer) (Object) this, target, false);
    }

    @Inject(method = "magicCrit", at = @At("HEAD"))
    private void flashback$noteMagicCrit(Entity target, CallbackInfo ci) {
        OverdubRecorder.noteCrit((ServerPlayer) (Object) this, target, true);
    }
}
