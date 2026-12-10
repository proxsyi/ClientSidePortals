package com.versyi.clientsideportals.compat.iris.mixin;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.systems.RenderSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read the same vanilla resources selected before Iris's return hook. */
@Mixin(RenderSystem.class)
public interface NativeArrivalPipelineCacheAccess {
    @Accessor("currentPipelineCache")
    static PipelineCache csp$currentPipelineCache() { throw new AssertionError(); }
    @Accessor("fallbackPipelineCache")
    static PipelineCache csp$fallbackPipelineCache() { throw new AssertionError(); }
}
