package com.versyi.clientsideportals.snapshot.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.versyi.clientsideportals.snapshot.ArrivalAtmosphereTrace;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "com.versyi.clientsideportals.transition.ArrivalOverlay", remap = false)
abstract class ArrivalAtmosphereAlphaMixin {
    @Inject(method = "draw(Lcom/mojang/blaze3d/pipeline/RenderTarget;Lnet/minecraft/client/gui/GuiGraphicsExtractor;I)Z",
            at = @At("RETURN"))
    private static void csp$traceArrivalOverlay(RenderTarget target, GuiGraphicsExtractor graphics, int alpha,
            CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValue()) ArrivalAtmosphereTrace.overlay(target, alpha);
    }
}
