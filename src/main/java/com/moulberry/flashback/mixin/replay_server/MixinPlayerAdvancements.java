package com.moulberry.flashback.mixin.replay_server;

import com.moulberry.flashback.playback.ReplayServer;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerAdvancements.class)
public class MixinPlayerAdvancements {

    @Shadow
    @Final
    private PlayerList playerList;

    /**
     * Nobody earns an advancement in a replay, but every player in it had its own progress in all 1688 of them set up. In
     * a recording with many players that was a third of every jump on the timeline and of every cut in an export.
     */
    @Inject(method = "load", at = @At("HEAD"), cancellable = true)
    private void load(CallbackInfo ci) {
        if (this.playerList.getServer() instanceof ReplayServer) {
            ci.cancel();
        }
    }

}
