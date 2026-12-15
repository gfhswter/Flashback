package com.moulberry.flashback.mixin.visuals;

import net.minecraft.world.entity.WalkAnimationState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(WalkAnimationState.class)
public interface WalkAnimationStateAccessor {

    @Accessor("position")
    float flashback$getPosition();

    @Accessor("position")
    void flashback$setPosition(float position);

    @Accessor("speed")
    float flashback$getSpeed();

    @Accessor("speed")
    void flashback$setSpeed(float speed);

    @Accessor("speedOld")
    float flashback$getSpeedOld();

    @Accessor("speedOld")
    void flashback$setSpeedOld(float speedOld);

}
