package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.transition.PortalTransitions;
import com.versyi.clientsideportals.transition.PortalTransitions.ReloadStage;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class EngineArrivalReloadTraceMixin {
    @Inject(method = "setLevel", at = @At("HEAD"))
    private void csp$beforeEngineReset(CallbackInfo ci) { PortalTransitions.traceReloadStage(ReloadStage.SET_LEVEL, true); }

    @Inject(method = "setLevel", at = @At("RETURN"))
    private void csp$afterEngineReset(CallbackInfo ci) { PortalTransitions.traceReloadStage(ReloadStage.SET_LEVEL, false); }
}
