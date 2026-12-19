package com.moulberry.flashback.mixin.overdub;

import com.moulberry.flashback.overdub.OverdubWorlds;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.file.Path;

/**
 * Minecraft flushes every chunk to the disk by default on Windows. The playable world of a take is deleted right after
 * it, so its chunks don't need that. Every other world keeps the player's setting.
 */
@Mixin(IntegratedServer.class)
public abstract class MixinOverdubWorldWrites {

    @Inject(method = "forceSynchronousWrites", at = @At("HEAD"), cancellable = true)
    private void flashback$temporaryWorldSkipsFlush(CallbackInfoReturnable<Boolean> result) {
        Path folder = ((MinecraftServer) (Object) this).getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        if (folder != null && OverdubWorlds.isTemporary(folder.toString())) {
            result.setReturnValue(false);
        }
    }
}
