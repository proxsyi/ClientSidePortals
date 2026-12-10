package com.versyi.clientsideportals.snapshot.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.versyi.clientsideportals.snapshot.HostDrawMeasurement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observes Sodium 0.9.4 command creation after material/facing tests. No command is cancelled. */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer", remap = false)
abstract class SodiumHostOpaqueCommands {
    @Inject(method = "fillCommandBuffer", at = @At("HEAD"), remap = false)
    private static void cspPrepare(@Coerce Object batch, @Coerce Object region, @Coerce Object storage,
            @Coerce Object sections, @Coerce Object camera, @Coerce Object pass,
            boolean cullFaces, boolean localIndices, CallbackInfo ci) {
        HostDrawMeasurement.beginBatch(batch, pass);
    }

    @Inject(method = "fillCommandBuffer", at = @At(value = "INVOKE", target =
            "Lnet/caffeinemc/mods/sodium/client/render/chunk/DefaultChunkRenderer;addLocalIndexedDrawCommands(Lnet/caffeinemc/mods/sodium/client/gpu/device/batch/MultiDrawBatch;JI)V"), remap = false)
    private static void cspObserveLocal(@Coerce Object batch, @Coerce Object region, @Coerce Object storage,
            @Coerce Object sections, @Coerce Object camera, @Coerce Object pass,
            boolean cullFaces, boolean localIndices, CallbackInfo ci,
            @Local(index = 15) int sectionX, @Local(index = 16) int sectionY, @Local(index = 17) int sectionZ) {
        HostDrawMeasurement.track(batch, sectionX, sectionY, sectionZ);
    }

    @Inject(method = "fillCommandBuffer", at = @At(value = "INVOKE", target =
            "Lnet/caffeinemc/mods/sodium/client/render/chunk/DefaultChunkRenderer;addSharedIndexedDrawCommands(Lnet/caffeinemc/mods/sodium/client/gpu/device/batch/MultiDrawBatch;JI)V"), remap = false)
    private static void cspObserveShared(@Coerce Object batch, @Coerce Object region, @Coerce Object storage,
            @Coerce Object sections, @Coerce Object camera, @Coerce Object pass,
            boolean cullFaces, boolean localIndices, CallbackInfo ci,
            @Local(index = 15) int sectionX, @Local(index = 16) int sectionY, @Local(index = 17) int sectionZ) {
        HostDrawMeasurement.track(batch, sectionX, sectionY, sectionZ);
    }
}
