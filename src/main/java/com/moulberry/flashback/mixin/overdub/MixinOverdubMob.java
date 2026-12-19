package com.moulberry.flashback.mixin.overdub;

import com.moulberry.flashback.overdub.OverdubGhosts;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Mob.class)
abstract class MixinOverdubMob {
    /** The scene controls the lifetime of mob stand-ins, including hostile actors on Peaceful. */
    @Inject(method = "checkDespawn", at = @At("HEAD"), cancellable = true)
    private void flashback$keepOverdubActor(CallbackInfo ci) {
        if (OverdubGhosts.isGhost((Mob) (Object) this)) ci.cancel();
    }
}
