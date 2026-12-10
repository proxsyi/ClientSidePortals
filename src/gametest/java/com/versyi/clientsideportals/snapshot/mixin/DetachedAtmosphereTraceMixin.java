package com.versyi.clientsideportals.snapshot.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.versyi.clientsideportals.render.PortalRasterWindow;
import com.versyi.clientsideportals.snapshot.ArrivalAtmosphereTrace;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "com.versyi.clientsideportals.snapshot.DetachedSky", remap = false)
abstract class DetachedAtmosphereTraceMixin {
    @org.spongepowered.asm.mixin.Unique private static com.mojang.renderpearl.api.buffers.GpuBufferSlice recordedFog, recordedProjection;
    @org.spongepowered.asm.mixin.Unique private static com.mojang.blaze3d.ProjectionType recordedProjectionType;
    @org.spongepowered.asm.mixin.Unique private static Matrix4f recordedView;

    @Inject(method = "drawMatching", at = @At("HEAD"))
    private static void csp$beforeDisc(Minecraft client, CommandEncoder encoder, RenderTarget target, Matrix4f clip,
            Vec3 eye, @Coerce Object atmosphere, com.versyi.clientsideportals.transition.ArrivalSkyFrame live,
            CallbackInfoReturnable<Boolean> cir) {
        recordedFog = com.mojang.blaze3d.systems.RenderSystem.getShaderFog();
        recordedProjection = com.mojang.blaze3d.systems.RenderSystem.getProjectionMatrixBuffer();
        recordedProjectionType = com.mojang.blaze3d.systems.RenderSystem.getProjectionType();
        recordedView = com.mojang.blaze3d.systems.RenderSystem.getModelViewMatrixCopy();
    }

    @Inject(method = "drawMatching", at = @At("RETURN"))
    private static void csp$afterDisc(Minecraft client, CommandEncoder encoder, RenderTarget target, Matrix4f clip,
            Vec3 eye, @Coerce Object atmosphere, com.versyi.clientsideportals.transition.ArrivalSkyFrame live,
            CallbackInfoReturnable<Boolean> cir) {
        if (recordedFog != com.mojang.blaze3d.systems.RenderSystem.getShaderFog()
                || recordedProjection != com.mojang.blaze3d.systems.RenderSystem.getProjectionMatrixBuffer()
                || recordedProjectionType != com.mojang.blaze3d.systems.RenderSystem.getProjectionType()
                || !recordedView.equals(com.mojang.blaze3d.systems.RenderSystem.getModelViewMatrixCopy()))
            throw new AssertionError("Native arrival disc leaked host shader bindings or view transform");
        if (cir.getReturnValue()) ArrivalAtmosphereTrace.detachedNativeDraw(target, live);
    }

    @Inject(method = "draw", at = @At("RETURN"))
    private static void csp$traceDetachedSky(Minecraft client, CommandEncoder encoder, RenderTarget target,
            Matrix4f clip, Vec3 eye, PortalRasterWindow window, @Coerce Object atmosphere,
            CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValue()) ArrivalAtmosphereTrace.detachedDraw(target, atmosphere);
    }
}
