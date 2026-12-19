package com.moulberry.flashback.mixin.overdub;

import com.moulberry.flashback.packet.FlashbackOverdubAnimation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
public abstract class MixinClientLevelAnimation {
    @Inject(method = "tickNonPassenger", at = @At("RETURN"))
    private void flashback$restoreOverdubAnimation(Entity entity, CallbackInfo ci) {
        FlashbackOverdubAnimation.afterClientTick(entity);
    }

    @Inject(method = "tickPassenger", at = @At("RETURN"))
    private void flashback$restorePassengerOverdubAnimation(Entity vehicle, Entity passenger, CallbackInfo ci) {
        FlashbackOverdubAnimation.afterClientTick(passenger);
    }
}
