package com.moulberry.flashback.mixin.overdub;

import com.moulberry.flashback.overdub.OverdubRecorder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class MixinOverdubLevelChunk {
    @Shadow @Final private Level level;

    @Inject(method = "setBlockState", at = @At("HEAD"))
    private void flashback$rememberOverdubBlock(BlockPos pos, BlockState state, int flags,
                                                CallbackInfoReturnable<BlockState> cir) {
        com.moulberry.flashback.scene.SceneBlocks.changing(this.level, pos, (LevelChunk) (Object) this);
        if (OverdubRecorder.isRecording()) {
            OverdubRecorder.blockChanging(this.level, pos, (LevelChunk) (Object) this);
        }
    }

    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void flashback$captureOverdubBlock(BlockPos pos, BlockState state, int flags,
                                               CallbackInfoReturnable<BlockState> cir) {
        if (cir.getReturnValue() != null) {
            OverdubRecorder.blockChanged(this.level, pos);
        }
    }
}
