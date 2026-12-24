package com.moulberry.flashback.mixin.packs;

import com.moulberry.flashback.packs.ReplayPacks;
import net.minecraft.client.resources.model.ModelManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelManager.class)
public class MixinModelManager {

    @Inject(method = "apply", at = @At("RETURN"))
    private void apply(CallbackInfo ci) {
        ReplayPacks.loaded();
    }

}
