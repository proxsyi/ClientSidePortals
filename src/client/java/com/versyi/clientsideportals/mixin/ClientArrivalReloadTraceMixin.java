package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.transition.PortalTransitions;
import com.versyi.clientsideportals.transition.PortalTransitions.ReloadStage;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class ClientArrivalReloadTraceMixin {
    @Inject(method = "handleRespawn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;setLevel(Lnet/minecraft/client/multiplayer/ClientLevel;)V", shift = At.Shift.BEFORE),
            order = 1100)
    private void csp$beforeEngineReset(CallbackInfo ci) { PortalTransitions.traceReloadStage(ReloadStage.SET_LEVEL, true); }

    @Inject(method = "handleRespawn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;setLevel(Lnet/minecraft/client/multiplayer/ClientLevel;)V", shift = At.Shift.AFTER))
    private void csp$afterEngineReset(CallbackInfo ci) { PortalTransitions.traceReloadStage(ReloadStage.SET_LEVEL, false); }

    @Inject(method = "handleRespawn", at = @At("TAIL"))
    private void csp$completedRespawn(CallbackInfo ci) { PortalTransitions.traceClientRespawnEnd(); }
}
