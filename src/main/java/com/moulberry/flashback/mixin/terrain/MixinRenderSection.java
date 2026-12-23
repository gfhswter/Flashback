package com.moulberry.flashback.mixin.terrain;

import com.moulberry.flashback.ext.RenderSectionExt;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(SectionRenderDispatcher.RenderSection.class)
public class MixinRenderSection implements RenderSectionExt {

    @Shadow private SectionRenderDispatcher.RenderSection.CompileTask lastCompileTask;

    @Override
    public boolean flashback$isBeingBuilt() {
        SectionRenderDispatcher.RenderSection.CompileTask task = this.lastCompileTask;
        return task != null && !task.isCompleted.get() && !task.isCancelled.get();
    }
}
