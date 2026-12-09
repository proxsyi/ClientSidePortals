package com.versyi.clientsideportals.mixin;

import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.versyi.clientsideportals.snapshot.PortalTexts;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class PortalTextFrameMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void csp$openTextFrame(GraphicsResourceAllocator alloc, boolean outline, CameraRenderState camera,
                                   GpuBufferSlice fog, Vector4f fogColor, boolean renderSky, boolean debug,
                                   CallbackInfo ci) {
        PortalTexts.beginHost(camera);
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void csp$clearTextFrame(CallbackInfo ci) {
        PortalTexts.endHost();
    }
}
