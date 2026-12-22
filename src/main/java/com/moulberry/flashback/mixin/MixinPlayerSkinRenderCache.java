package com.moulberry.flashback.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.moulberry.flashback.exporting.PerfectFrames;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Player heads show a default face until their skin is loaded. An export has to know which ones are still on their way. */
@Mixin(PlayerSkinRenderCache.class)
public class MixinPlayerSkinRenderCache {

    @ModifyExpressionValue(method = "lookup", at = @At(value = "INVOKE", target = "Lcom/google/common/cache/LoadingCache;getUnchecked(Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object lookup_getUnchecked(Object skin) {
        PerfectFrames.headSkinNeeded(skin);
        return skin;
    }

    @ModifyExpressionValue(method = "createLookup", at = @At(value = "INVOKE", target = "Lcom/google/common/cache/LoadingCache;getUnchecked(Ljava/lang/Object;)Ljava/lang/Object;", ordinal = 1))
    private Object createLookup_getUnchecked(Object skin) {
        PerfectFrames.headSkinNeeded(skin);
        return skin;
    }

}
