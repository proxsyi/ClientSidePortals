package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.HostDrawMeasurement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe actual submission, covering both freshly built and cached opaque batches. */
@Pseudo
@Mixin(targets = {
        "net.caffeinemc.mods.sodium.client.gpu.device.batch.GLDrawBatch",
        "net.caffeinemc.mods.sodium.client.gpu.device.batch.VKMultiDrawBatch",
        "net.caffeinemc.mods.sodium.client.gpu.device.batch.VKIndirectDrawBatch"
}, remap = false)
abstract class SodiumHostBatchDraw {
    @Inject(method = "draw", at = @At("HEAD"), remap = false)
    private void cspObserveDraw(CallbackInfo ci) {
        HostDrawMeasurement.draw(this);
    }
}
