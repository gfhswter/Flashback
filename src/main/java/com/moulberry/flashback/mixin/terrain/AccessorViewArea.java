package com.moulberry.flashback.mixin.terrain;

import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ViewArea.class)
public interface AccessorViewArea {
    @Invoker("getRenderSection") SectionRenderDispatcher.RenderSection flashback$getRenderSection(long node);
}
