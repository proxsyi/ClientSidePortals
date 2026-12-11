package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.EndLoadingWitness;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Test-only order witness; does not change camera, extraction, or submission. */
@Mixin(GameRenderer.class)
abstract class EndLoadingRenderOrderWitness {
    @Inject(method = "extract", at = @At("HEAD"))
    private void clientSidePortals$beginExtraction(DeltaTracker delta, boolean flag, CallbackInfo ci) {
        Minecraft client = Minecraft.getInstance();
        EndLoadingWitness.beforeExtraction(client.level == null ? null : client.level.dimension(),
                flag && client.isGameLoadFinished() && client.gui.screen() == null);
    }

    @Inject(method = "render", at = @At("TAIL"))
    private void clientSidePortals$endRender(CallbackInfo ci) {
        EndLoadingWitness.afterRender(((GameRenderer) (Object) this).mainRenderTarget());
    }
}
