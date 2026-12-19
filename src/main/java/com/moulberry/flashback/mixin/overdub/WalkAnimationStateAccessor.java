package com.moulberry.flashback.mixin.overdub;

import net.minecraft.world.entity.WalkAnimationState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Allows a synthetic actor's locomotion phase to follow replay time after seeks and export ticks. */
@Mixin(WalkAnimationState.class)
public interface WalkAnimationStateAccessor {
    @Accessor("speedOld") void flashback$setPreviousSpeed(float value);
    @Accessor("speed") void flashback$setSpeed(float value);
    @Accessor("position") void flashback$setPosition(float value);
    @Accessor("positionScale") void flashback$setPositionScale(float value);
}
