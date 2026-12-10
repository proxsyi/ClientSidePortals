package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.PipCrossingVisualTrace;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Disposable fixture only: sample after the normal world and arrival overlay both rendered. */
@Mixin(GameRenderer.class)
abstract class PipFinalFrameProbe {
    @Inject(method = "render", at = @At("TAIL"))
    private void cspFixtureCaptureCompletedFrame(CallbackInfo ci) {
        PipCrossingVisualTrace.afterGameRender();
    }
}
