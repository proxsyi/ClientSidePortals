package com.versyi.clientsideportals.snapshot.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Isolate the old discovery path for a paired hidden-approach control. */
@Mixin(targets = "com.versyi.clientsideportals.snapshot.DistantPortalWarmup", remap = false)
abstract class HeldDistantWarmup {
    @Inject(method = "sighting", at = @At("HEAD"), cancellable = true, remap = false)
    private void cspHoldDistantSighting(CallbackInfoReturnable<Object> cir) {
        if (Boolean.getBoolean("clientSidePortals.testHoldDistantWarmup")) cir.setReturnValue(null);
    }
}
