package com.moulberry.flashback.mixin.packs;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.moulberry.flashback.Flashback;
import net.minecraft.client.resources.server.ServerPackManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ServerPackManager.class)
public class MixinServerPackManager {

    /** One pack that is no longer there to download must not take the packs of the other recordings with it. */
    @WrapWithCondition(method = "onDownload", at = @At(value = "INVOKE", ordinal = 1,
        target = "Lnet/minecraft/client/resources/server/ServerPackManager$ServerPackData;setRemovalReasonIfNotSet(Lnet/minecraft/client/resources/server/ServerPackManager$RemovalReason;)V"))
    private boolean discardOthers(ServerPackManager.ServerPackData pack, ServerPackManager.RemovalReason reason) {
        return !Flashback.isInReplay();
    }

}
