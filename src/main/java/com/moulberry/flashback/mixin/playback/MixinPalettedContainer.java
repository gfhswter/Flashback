package com.moulberry.flashback.mixin.playback;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(PalettedContainer.class)
public class MixinPalettedContainer {

    /**
     * The game writes the blocks of a chunk packet over the old ones when they need as much room. Only a client gets
     * such packets, its light is computed on the same thread. A replay's server gets them too, often several for one
     * chunk in a jump, while its light thread still reads the blocks of the one before: it found blocks that aren't in
     * the palette, and the game crashed. With a new array the light thread sees either the old blocks or the new ones.
     */
    @ModifyArg(method = "read", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/chunk/PalettedContainer;createOrReuseData(Lnet/minecraft/world/level/chunk/PalettedContainer$Data;I)Lnet/minecraft/world/level/chunk/PalettedContainer$Data;"), index = 0)
    private PalettedContainer.Data<?> read_newData(PalettedContainer.Data<?> old) {
        ReplayServer replayServer = Flashback.getReplayServer();
        return replayServer != null && replayServer.isSameThread() ? null : old;
    }

}
