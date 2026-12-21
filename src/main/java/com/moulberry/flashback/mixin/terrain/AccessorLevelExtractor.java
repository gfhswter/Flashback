package com.moulberry.flashback.mixin.terrain;

import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LevelExtractor.class)
public interface AccessorLevelExtractor {
    @Accessor("sectionUpdateTracker") SectionUpdateTracker flashback$getTracker();
    @Accessor("sectionUpdateTracker") void flashback$setTracker(SectionUpdateTracker tracker);
    @Accessor("prevCamRotX") double flashback$getRotX();
    @Accessor("prevCamRotX") void flashback$setRotX(double value);
    @Accessor("prevCamRotY") double flashback$getRotY();
    @Accessor("prevCamRotY") void flashback$setRotY(double value);
    @Accessor("lastViewDistance") int flashback$getLastViewDistance();
    @Accessor("shouldInvalidateCompiledGeometry") boolean flashback$shouldInvalidate();
    @Accessor("shouldResetLevelRenderData") boolean flashback$shouldReset();
    @Accessor("levelRenderState") LevelRenderState flashback$getState();
}
