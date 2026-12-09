package com.versyi.clientsideportals.mixin;

import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.versyi.clientsideportals.snapshot.IrisRenderBridge;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** This entry occurs inside Iris's view-bob wrapper but before shadow rendering. */
@Mixin(LevelRenderer.class)
abstract class LevelRendererIrisPreflightMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void csp$measureEffectiveCamera(GraphicsResourceAllocator allocator, boolean outline, CameraRenderState state,
                                           GpuBufferSlice fog, Vector4f fogColor, boolean sky, boolean postEffects,
                                           CallbackInfo ci) {
        IrisRenderBridge.measureEffectiveCamera(state);
    }
}
