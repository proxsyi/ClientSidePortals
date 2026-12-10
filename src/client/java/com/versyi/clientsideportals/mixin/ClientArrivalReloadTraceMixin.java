package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.transition.PortalTransitions;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class ClientArrivalReloadTraceMixin {
    @Inject(method = "handleRespawn", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V"))
    private void csp$beginRespawnPacket(CallbackInfo ci) { PortalTransitions.traceClientRespawnBegin(); }

    @Inject(method = "handleRespawn", at = @At("TAIL"))
    private void csp$completedRespawn(CallbackInfo ci) { PortalTransitions.traceClientRespawnEnd(); }
}
