package com.moulberry.flashback.mixin.terrain;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LevelRenderer.class)
public interface AccessorLevelRenderer {
    @Accessor("viewArea") ViewArea flashback$getViewArea();
    @Accessor("viewArea") void flashback$setViewArea(ViewArea area);
    @Accessor("sectionOcclusionGraph") SectionOcclusionGraph flashback$getGraph();
    @Mutable @Accessor("sectionOcclusionGraph") void flashback$setGraph(SectionOcclusionGraph graph);
    @Accessor("visibleSections") ObjectArrayList<SectionRenderDispatcher.RenderSection> flashback$getVisible();
    @Mutable @Accessor("visibleSections") void flashback$setVisible(ObjectArrayList<SectionRenderDispatcher.RenderSection> sections);
    @Accessor("nearbyVisibleSections") ObjectArrayList<SectionRenderDispatcher.RenderSection> flashback$getNearby();
    @Mutable @Accessor("nearbyVisibleSections") void flashback$setNearby(ObjectArrayList<SectionRenderDispatcher.RenderSection> sections);
    @Accessor("lastTranslucentSortBlockPos") BlockPos flashback$getLastSort();
    @Accessor("lastTranslucentSortBlockPos") void flashback$setLastSort(BlockPos pos);
    @Accessor("translucencyResortIterationIndex") int flashback$getSortIndex();
    @Accessor("translucencyResortIterationIndex") void flashback$setSortIndex(int index);
    @Invoker("repositionCamera") void flashback$repositionCamera(CameraRenderState camera);
}
