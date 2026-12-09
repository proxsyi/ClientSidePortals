package com.versyi.clientsideportals.snapshot.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Test-only stall after the vanilla loading screen closes. */
@Mixin(LevelRenderer.class)
abstract class HeldSectionVisibility {
    @Inject(method = "hasRenderedAllSections", at = @At("RETURN"), cancellable = true)
    private void clientSidePortals$holdCreativeScene(CallbackInfoReturnable<Boolean> ci) {
        if (Boolean.getBoolean("clientSidePortals.testHoldCreativeArrivalScene")) ci.setReturnValue(false);
    }

    @Inject(method = "isSectionCompiledAndVisible", at = @At("RETURN"), cancellable = true)
    private void clientSidePortals$hold(BlockPos position, long fadeMillis, CallbackInfoReturnable<Boolean> ci) {
        if (fadeMillis == 0L && Boolean.getBoolean("clientSidePortals.testHoldSectionVisibility"))
            ci.setReturnValue(false);
    }
}
