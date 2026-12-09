package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.HostProjection;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Observe the projection Minecraft actually uploads, without changing camera state or options. */
@Mixin(GameRenderer.class)
abstract class HostProjectionMixin {
    @ModifyArg(method = "renderLevel", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
    private Matrix4f csp$rememberEffectiveProjection(Matrix4f projection) {
        HostProjection.capture(projection);
        return projection;
    }
}
