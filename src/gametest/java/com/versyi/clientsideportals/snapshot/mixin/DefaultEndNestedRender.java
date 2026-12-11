package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.DefaultEndNestedCrossingTest;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class DefaultEndNestedRender {
    @Inject(method = "render", at = @At("RETURN"))
    private void csp$testFinalEndNestedFrame(CallbackInfo ci) {
        DefaultEndNestedCrossingTest.finalFrame();
    }
}
