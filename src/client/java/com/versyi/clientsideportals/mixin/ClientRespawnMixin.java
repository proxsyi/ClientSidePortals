package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.EndSnapshotCapture;
import com.versyi.clientsideportals.snapshot.NetherSnapshots;
import com.versyi.clientsideportals.snapshot.PreviewMeshProbe;
import com.versyi.clientsideportals.snapshot.PortalCacheScope;
import com.versyi.clientsideportals.transition.PortalTransitions;
import com.versyi.clientsideportals.config.PortalSettings;
import com.versyi.clientsideportals.transition.LocalPortalCommit;
import net.minecraft.util.Mth;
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
        if (NetherSnapshots.isNetherPair(client.level, destination)) {
            var commit = LocalPortalCommit.take(client, client.level, destination);
            var predicted = PreviewMeshProbe.predictedNetherLanding(client);
            if (commit != null) {
                var authoritative = commit.landing();
                boolean sameLink = predicted != null && predicted.position().distanceToSqr(authoritative.position()) <= 2.25
                        && Math.abs(Mth.wrapDegrees(predicted.yaw() - authoritative.yaw())) <= 35
                        && Math.abs(predicted.pitch() - authoritative.pitch()) <= 30;
                boolean snapshot = sameLink && PortalTransitions.commitSnapshot(client, destination, authoritative,
                        commit.instant());
                if (!snapshot && commit.instant()) {
                    PortalTransitions.useNativeInstantArrival(destination);
                } else if (!snapshot && (PreviewMeshProbe.preparedLocalCrossing(client) || predicted != null)) {
                    if (PortalSettings.legacyTransitionTest()) {
                        PortalTransitions.commit(destination, PreviewMeshProbe.preparedNetherFrame(client, predicted), predicted);
                    } else if (PortalSettings.snapshotArrival()) {
                        PortalTransitions.commit(destination, null, predicted);
                    }
                }
            }
        }
        NetherSnapshots.beforeRespawn(client, destination);
    }
}
