package com.versyi.clientsideportals.mixin;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = FrontendRenderPass.class, remap = false)
public interface GlShadowRenderPassAccess {
    @Accessor("indexBuffer") GpuBuffer csp$originalIndex();
    @Accessor("vertexBuffers") GpuBufferSlice[] csp$originalVertices();
    @Accessor("backend") RenderPassBackend csp$passBackend();
}
