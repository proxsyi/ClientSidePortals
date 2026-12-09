package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.PreviewAnimatedSprites;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.FluidStateModelSet;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(FluidStateModelSet.class)
abstract class PreviewFluidSpriteMixin {
    @Inject(method = "get", at = @At("RETURN"))
    private void csp$captureFluidSprites(FluidState state, CallbackInfoReturnable<FluidModel> callback) {
        var model = callback.getReturnValue();
        if (model == null) return;
        PreviewAnimatedSprites.captureSprite(model.stillMaterial().sprite());
        PreviewAnimatedSprites.captureSprite(model.flowingMaterial().sprite());
        var overlay = model.overlayMaterial();
        if (overlay != null) PreviewAnimatedSprites.captureSprite(overlay.sprite());
    }
}
