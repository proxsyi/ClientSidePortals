package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.transition.PortalTransitions;
import com.versyi.clientsideportals.transition.PortalTransitions.ReloadStage;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelExtractor.class)
abstract class SectionsArrivalReloadTraceMixin {
    @Inject(method = "allChanged()V", at = @At("HEAD"))
    private void csp$beforeSections(CallbackInfo ci) { PortalTransitions.traceReloadStage(ReloadStage.SECTION_INVALIDATION, true); }

    @Inject(method = "allChanged()V", at = @At("RETURN"))
    private void csp$afterSections(CallbackInfo ci) { PortalTransitions.traceReloadStage(ReloadStage.SECTION_INVALIDATION, false); }
}
