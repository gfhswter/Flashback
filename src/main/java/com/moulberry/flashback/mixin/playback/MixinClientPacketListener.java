package com.moulberry.flashback.mixin.playback;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.moulberry.flashback.Flashback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ClientPacketListener.class, priority = 1100)
public class MixinClientPacketListener {

    /*
     * When in a replay, sometimes the replay will have recorded a packet which opens a screen on the client
     * This doesn't happen in vanilla, but it can happen with mods (e.g. Traveler's Backpack)
     * This code will essentially prevent a custom payload from opening a screen while in a replay
     */

    @Unique
    private Screen screenBeforeHandleCustomPayload = null;

    /**
     * The other half of MixinServerPlayer: a level of the same dimension but of another type (e.g. another height)
     * needs a new level on the client too.
     */
    @ModifyExpressionValue(method = "handleRespawn", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;dimension()Lnet/minecraft/resources/ResourceKey;"))
    public ResourceKey<Level> handleRespawn_dimension(ResourceKey<Level> shown, @Local(argsOnly = true) ClientboundRespawnPacket packet) {
        ClientLevel level = Minecraft.getInstance().level;
        if (Flashback.isInReplay() && level != null && !level.dimensionType().equals(packet.commonPlayerSpawnInfo().dimensionType().value())) {
            return null;
        }
        return shown;
    }

    @Inject(method = "handleCustomPayload", at = @At("HEAD"))
    public void handleCustomPayloadHead(CallbackInfo ci) {
        if (Flashback.isInReplay()) {
            this.screenBeforeHandleCustomPayload = Minecraft.getInstance().gui.screen();
        }
    }

    @Inject(method = "handleCustomPayload", at = @At("RETURN"))
    public void handleCustomPayloadReturn(CallbackInfo ci) {
        if (Flashback.isInReplay()) {
            Minecraft.getInstance().gui.setScreen(this.screenBeforeHandleCustomPayload);
        }
    }

}
