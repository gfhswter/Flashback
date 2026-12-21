package com.moulberry.flashback.mixin.terrain;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.concurrent.atomic.AtomicBoolean;

@Mixin(SectionOcclusionGraph.class)
public interface AccessorSectionOcclusionGraph {
    @Accessor("loadedChunks") LongOpenHashSet flashback$getLoadedChunks();
    @Accessor("emptySections") LongOpenHashSet flashback$getEmptySections();
    @Accessor("needsFrustumUpdate") AtomicBoolean flashback$needsFrustumUpdate();
}
