package com.moulberry.flashback.mixin.overdub;

import com.moulberry.flashback.overdub.OverdubRecorder;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The player of a take picks something up: its flight to the hand and its sound exist only on the clients. */
@Mixin(LivingEntity.class)
public abstract class MixinOverdubPickup {

    @Inject(method = "take", at = @At("HEAD"))
    private void flashback$notePickup(Entity item, int count, CallbackInfo ci) {
        if ((Object) this instanceof ServerPlayer player) OverdubRecorder.notePickup(player, item, count);
    }
}
