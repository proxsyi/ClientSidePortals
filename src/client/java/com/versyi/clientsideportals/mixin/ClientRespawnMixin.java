package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.NetherSnapshots;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class ClientRespawnMixin {
    @Inject(method = "handleRespawn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;setLevel(Lnet/minecraft/client/multiplayer/ClientLevel;)V"))
    private void clientSidePortals$beforeDetach(ClientboundRespawnPacket packet, CallbackInfo ci) {
        if (packet.commonPlayerSpawnInfo().portalCooldown() <= 0) return;
        ClientPacketListener listener = (ClientPacketListener) (Object) this;
        NetherSnapshots.beforeRespawn(Minecraft.getInstance(), listener.getLevel());
    }
}
