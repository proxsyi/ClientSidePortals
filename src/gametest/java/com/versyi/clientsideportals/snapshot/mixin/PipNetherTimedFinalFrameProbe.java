package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.PipTimedNetherTrace;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Test mod only; observe frame after normal rendering and the real arrival overlay. */
@Mixin(GameRenderer.class)
abstract class PipNetherTimedFinalFrameProbe {
    @Inject(method = "render", at = @At("TAIL"))
    private void cspFixtureTimedNetherFinalFrame(CallbackInfo ci) {
        PipTimedNetherTrace.afterGameRenderer();
    }
}
