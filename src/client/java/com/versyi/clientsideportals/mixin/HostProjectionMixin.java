package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.HostProjection;
import com.versyi.clientsideportals.compat.iris.IrisHostResolve;
import com.versyi.clientsideportals.transition.EndSourceContinuity;
import com.versyi.clientsideportals.transition.PortalTransitions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe the projection Minecraft actually uploads, without changing camera state or options. */
@Mixin(GameRenderer.class)
abstract class HostProjectionMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void csp$beginSourceContinuityEpoch(CallbackInfo ci) {
        EndSourceContinuity.beforeRender();
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void csp$finishSourceContinuityEpoch(CallbackInfo ci) {
        EndSourceContinuity.afterRender(Minecraft.getInstance(), (GameRenderer) (Object) this);
    }

    @Inject(method = "close", at = @At("TAIL"))
    private void csp$closeSourceContinuity(CallbackInfo ci) {
        PortalTransitions.closeEndSourcePresentation();
    }

    @ModifyArg(method = "renderLevel", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
    private Matrix4f csp$rememberEffectiveProjection(Matrix4f projection) {
        HostProjection.capture(projection);
        return projection;
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", shift = At.Shift.BEFORE, target =
            "Lnet/minecraft/client/renderer/LevelRenderer;render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lorg/joml/Vector4f;ZZ)V"))
    private void csp$clearUnfinishedPortalFrame(CallbackInfo ci) {
        IrisHostResolve.clear();
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/minecraft/client/renderer/LevelRenderer;render(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lorg/joml/Vector4f;ZZ)V"))
    private void csp$renderPortalAfterIrisResolve(CallbackInfo ci) {
        IrisHostResolve.compose();
    }
}
