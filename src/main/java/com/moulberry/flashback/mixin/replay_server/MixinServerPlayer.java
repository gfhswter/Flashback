package com.moulberry.flashback.mixin.replay_server;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.moulberry.flashback.playback.ReplayPlayer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ServerPlayer.class)
public class MixinServerPlayer {

    /**
     * The game takes two levels of the same dimension for one and only moves the player within it. A replay can replace
     * a level by a new one of the same dimension, then the viewer really has to change over to it.
     */
    @ModifyExpressionValue(method = "teleport(Lnet/minecraft/world/level/portal/TeleportTransition;)Lnet/minecraft/server/level/ServerPlayer;",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;dimension()Lnet/minecraft/resources/ResourceKey;", ordinal = 1))
    public ResourceKey<Level> teleport_dimension(ResourceKey<Level> dimension, @Local(argsOnly = true) TeleportTransition transition) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        if (self instanceof ReplayPlayer && transition.newLevel() != self.level()) {
            return null;
        }
        return dimension;
    }

}
