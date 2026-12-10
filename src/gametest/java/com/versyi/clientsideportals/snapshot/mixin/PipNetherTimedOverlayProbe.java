package com.versyi.clientsideportals.snapshot.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.versyi.clientsideportals.snapshot.PipTimedNetherTrace;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Test-only observation of what the real timed overlay selected and submitted. */
@Mixin(targets = "com.versyi.clientsideportals.transition.ArrivalOverlay", remap = false)
abstract class PipNetherTimedOverlayProbe {
    @Inject(method = "draw(Lcom/mojang/blaze3d/pipeline/RenderTarget;Lnet/minecraft/client/gui/GuiGraphicsExtractor;I)Z",
            at = @At("RETURN"))
    private static void cspFixtureTimedBase(RenderTarget source, GuiGraphicsExtractor gui, int opacity,
                                            CallbackInfoReturnable<Boolean> ci) {
        if (ci.getReturnValueZ()) PipTimedNetherTrace.noteBase(opacity, source, gui.guiWidth(), gui.guiHeight(),
                String.valueOf(gui.pose()));
    }

    @Inject(method = "drawTimedPixels", at = @At("TAIL"))
    private static void cspFixtureTimedPeel(RenderTarget source, GuiGraphicsExtractor gui, int remaining, CallbackInfo ci) {
        PipTimedNetherTrace.notePeel(remaining);
    }
}
