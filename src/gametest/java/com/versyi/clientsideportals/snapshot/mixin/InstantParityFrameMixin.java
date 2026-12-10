package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.InstantParityCapture;
import com.versyi.clientsideportals.snapshot.NaturalFirstTurnbackTest;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class InstantParityFrameMixin {
    // One callback at completion of every real game render, even a screen-only
    // frame that never emitted a level-render event.
    @Inject(method = "render", at = @At("RETURN"))
    private void csp$instantParityFrame(CallbackInfo ci) {
        InstantParityCapture.frame();
        NaturalFirstTurnbackTest.finalRender();
    }
}
