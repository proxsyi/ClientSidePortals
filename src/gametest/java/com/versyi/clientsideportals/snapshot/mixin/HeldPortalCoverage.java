package com.versyi.clientsideportals.snapshot.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Only the test client may force a short coverage gap in an established portal view. */
@Mixin(targets = "com.versyi.clientsideportals.snapshot.PreviewSession$Active", remap = false)
abstract class HeldPortalCoverage {
    @Inject(method = "hasCompleteNativeAperture", at = @At("HEAD"), cancellable = true, remap = false)
    private void clientSidePortals$hold(CallbackInfoReturnable<Boolean> ci) {
        if (Boolean.getBoolean("clientSidePortals.testHoldPortalCoverage")) ci.setReturnValue(false);
    }
}
