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
    @Inject(method = "draw", at = @At("RETURN"))
    private static void csp$traceDetachedSky(Minecraft client, CommandEncoder encoder, RenderTarget target,
            Matrix4f clip, Vec3 eye, PortalRasterWindow window, @Coerce Object atmosphere,
            CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValue()) ArrivalAtmosphereTrace.detachedDraw(target, atmosphere);
    }
}
