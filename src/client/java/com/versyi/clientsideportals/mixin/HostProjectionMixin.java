package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.HostProjection;
import com.versyi.clientsideportals.snapshot.IrisRenderBridge;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe the projection Minecraft actually uploads, without changing camera state or options. */
@Mixin(GameRenderer.class)
abstract class HostProjectionMixin {
    @ModifyArg(method = "renderLevel", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
    private Matrix4f csp$rememberEffectiveProjection(Matrix4f projection) {
        HostProjection.capture(projection);
        return projection;
    }

    @ModifyArg(method = "renderLevel", index = 2, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/LevelRenderer;render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lorg/joml/Vector4f;ZZ)V"))
    private net.minecraft.client.renderer.state.level.CameraRenderState csp$measureBeforeIrisShadows(
            net.minecraft.client.renderer.state.level.CameraRenderState camera) {
        IrisRenderBridge.beforeLevelRender(camera);
        return camera;
    }

    // Iris resolves the shader pack inside LevelRenderer.render. GameRenderer then
    // clears the main depth attachment for its 3D HUD, so TAIL has lost terrain depth.
    @Inject(method = "renderLevel", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/minecraft/client/renderer/LevelRenderer;render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lorg/joml/Vector4f;ZZ)V"))
    private void csp$renderAfterIrisResolve(CallbackInfo ci) {
        IrisRenderBridge.afterLevelRender();
    }
}
