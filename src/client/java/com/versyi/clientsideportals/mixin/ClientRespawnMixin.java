package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.EndSnapshotCapture;
import com.versyi.clientsideportals.snapshot.NetherSnapshots;
import com.versyi.clientsideportals.snapshot.PreviewMeshProbe;
import com.versyi.clientsideportals.snapshot.PortalCacheScope;
import com.versyi.clientsideportals.transition.PortalTransitions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class ClientRespawnMixin {
    @Inject(method = "handleLogin", at = @At("TAIL"))
    private void clientSidePortals$registerCacheScope(ClientboundLoginPacket packet, CallbackInfo ci) {
        PortalCacheScope.onLogin(Minecraft.getInstance(), (ClientPacketListener) (Object) this,
                packet.commonPlayerSpawnInfo().seed());
    }

    @Inject(method = "handleMovePlayer", at = @At("TAIL"))
    private void clientSidePortals$afterAuthoritativeMove(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        PortalTransitions.onServerPosition(Minecraft.getInstance());
    }

    @Inject(method = "handleRespawn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;setLevel(Lnet/minecraft/client/multiplayer/ClientLevel;)V"))
    private void clientSidePortals$beforeDetach(ClientboundRespawnPacket packet, CallbackInfo ci) {
        ClientPacketListener listener = (ClientPacketListener) (Object) this;
        Minecraft client = Minecraft.getInstance();
        var destination = listener.getLevel();
        EndSnapshotCapture.beforeRespawn(client, destination);
        if (packet.commonPlayerSpawnInfo().portalCooldown() <= 0) return;
        if (NetherSnapshots.isNetherPair(client.level, destination)
                && PreviewMeshProbe.preparedLocalCrossing(client)) {
            var landing = PreviewMeshProbe.predictedNetherLanding(client);
            PortalTransitions.commit(destination, PreviewMeshProbe.preparedNetherFrame(client, landing), landing);
        } else if (PreviewMeshProbe.localCreativeNetherReturn(client, destination)) {
            PortalTransitions.commitCreativeReturn(destination);
        }
        NetherSnapshots.beforeRespawn(client, destination);
    }
}
