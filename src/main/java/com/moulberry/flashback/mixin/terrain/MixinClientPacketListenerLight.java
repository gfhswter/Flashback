package com.moulberry.flashback.mixin.terrain;

import com.moulberry.flashback.visuals.FilmTerrain;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class MixinClientPacketListenerLight {

    @Inject(method = "handleLightUpdatePacket", at = @At("TAIL"))
    private void handleLightUpdatePacket(ClientboundLightUpdatePacket packet, CallbackInfo ci) {
        FilmTerrain.lightCame(packet);
    }
}
