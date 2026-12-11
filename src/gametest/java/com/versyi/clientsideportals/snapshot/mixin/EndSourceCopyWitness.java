package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.EndLoadingWitness;
import com.versyi.clientsideportals.transition.EndSourceContinuity;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Test-only readback of the actual outgoing host after the one-copy submission. */
@Mixin(EndSourceContinuity.class)
abstract class EndSourceCopyWitness {
    @Inject(method = "capture", at = @At("RETURN"))
    private static void csp$sourceReference(Minecraft client, BlockPos entry, CallbackInfoReturnable<?> ci) {
        if (ci.getReturnValue() != null)
            EndLoadingWitness.captureAcceptedSource(client.gameRenderer.mainRenderTarget());
    }
}
