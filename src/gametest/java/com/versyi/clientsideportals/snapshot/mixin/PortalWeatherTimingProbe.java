package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.ArrivalAtmosphereTrace;

import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.versyi.clientsideportals.render.PortalRasterWindow;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "com.versyi.clientsideportals.snapshot.PortalWeather", remap = false)
abstract class PortalWeatherTimingProbe {
    @Inject(method = "draw(Lnet/minecraft/client/Minecraft;Lcom/mojang/renderpearl/api/commands/CommandEncoder;"
            + "Lcom/versyi/clientsideportals/snapshot/PreviewTarget;Lcom/versyi/clientsideportals/snapshot/SnapshotWeather;"
            + "Lcom/versyi/clientsideportals/snapshot/SnapshotAtmosphere;Lnet/minecraft/world/phys/Vec3;"
            + "Lnet/minecraft/world/phys/Vec3;Lorg/joml/Matrix4f;Lorg/joml/Vector4f;"
            + "Lcom/versyi/clientsideportals/render/PortalRasterWindow;JLcom/versyi/clientsideportals/snapshot/PortalWeather$Timing;)I",
            at = @At("RETURN"))
    private static void csp$observePublishedTiming(Minecraft client, CommandEncoder encoder, @Coerce Object target,
            @Coerce Object weather, @Coerce Object atmosphere, Vec3 origin, Vec3 eye, Matrix4f clip,
            Vector4f exitPlane, PortalRasterWindow window, long animationNanos, @Coerce Object matchingTime,
            CallbackInfoReturnable<Integer> cir) {
        if (matchingTime != null && cir.getReturnValue() > 0)
            ArrivalAtmosphereTrace.matchedWeatherDraw(matchingTime);
    }
}
