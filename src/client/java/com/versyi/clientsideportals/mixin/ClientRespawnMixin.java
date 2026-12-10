package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.EndSnapshotCapture;
import com.versyi.clientsideportals.snapshot.NetherSnapshots;
import com.versyi.clientsideportals.snapshot.PreviewMeshProbe;
import com.versyi.clientsideportals.snapshot.PortalCacheScope;
import com.versyi.clientsideportals.snapshot.PassiveDestinationUpdates;
import com.versyi.clientsideportals.transition.PortalTransitions;
import com.versyi.clientsideportals.config.PortalSettings;
import com.versyi.clientsideportals.transition.LocalPortalCommit;
import net.minecraft.util.Mth;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.SectionPos;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class ClientRespawnMixin {
    @Inject(method = "handleLogin", at = @At("TAIL"))
    private void clientSidePortals$registerCacheScope(ClientboundLoginPacket packet, CallbackInfo ci) {
        var listener = (ClientPacketListener) (Object) this;
        var spawn = packet.commonPlayerSpawnInfo();
        PortalCacheScope.onLogin(Minecraft.getInstance(), listener, spawn.seed());
        PassiveDestinationUpdates.login(listener, spawn.seed());
    }

    @Inject(method = "handleSetTime", at = @At("TAIL"))
    private void clientSidePortals$observeClock(ClientboundSetTimePacket packet, CallbackInfo ci) {
        PassiveDestinationUpdates.clock((ClientPacketListener) (Object) this, packet);
    }

    @Inject(method = "handleGameEvent", at = @At("TAIL"))
    private void clientSidePortals$observeWeather(ClientboundGameEventPacket packet, CallbackInfo ci) {
        PassiveDestinationUpdates.weather((ClientPacketListener) (Object) this, packet);
    }

    @Inject(method = "handleRespawn", at = @At("TAIL"))
    private void clientSidePortals$trackDestination(ClientboundRespawnPacket packet, CallbackInfo ci) {
        var spawn = packet.commonPlayerSpawnInfo();
        PassiveDestinationUpdates.visit((ClientPacketListener) (Object) this, spawn.seed());
    }

    @Inject(method = "handleMovePlayer", at = @At("TAIL"))
    private void clientSidePortals$afterAuthoritativeMove(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        var client = Minecraft.getInstance();
        PortalTransitions.onServerPosition(client);
        NetherSnapshots.onArrivalPosition(client);
        EndSnapshotCapture.onArrivalPosition(client, packet);
    }

    @Inject(method = "handleLevelChunkWithLight", at = @At("TAIL"))
    private void clientSidePortals$chunkArrived(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        PortalTransitions.onVisualArrival(Minecraft.getInstance(), packet.x(), packet.z(),
                PortalTransitions.VisualArrival.CHUNK);
    }

    @Inject(method = "handleAddEntity", at = @At("TAIL"))
    private void clientSidePortals$entityArrived(ClientboundAddEntityPacket packet, CallbackInfo ci) {
        PortalTransitions.onVisualArrival(Minecraft.getInstance(), SectionPos.posToSectionCoord(packet.getX()),
                SectionPos.posToSectionCoord(packet.getZ()), PortalTransitions.VisualArrival.ENTITY);
    }

    @Inject(method = "handleBlockUpdate", at = @At("TAIL"))
    private void clientSidePortals$blockArrived(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
        var position = packet.getPos();
        PortalTransitions.onVisualArrival(Minecraft.getInstance(), position.getX() >> 4, position.getZ() >> 4,
                PortalTransitions.VisualArrival.BLOCK);
    }

    @Inject(method = "handleChunkBlocksUpdate", at = @At("TAIL"))
    private void clientSidePortals$sectionChanged(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
        var section = ((SectionBlockUpdatePosition) packet).clientSidePortals$sectionPosition();
        PortalTransitions.onVisualArrival(Minecraft.getInstance(), section.x(), section.z(),
                PortalTransitions.VisualArrival.BLOCK);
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
            boolean trace = net.fabricmc.loader.api.FabricLoader.getInstance().isDevelopmentEnvironment()
                    && Boolean.getBoolean("clientSidePortals.testPipNetherHandoff");
            if (trace) org.slf4j.LoggerFactory.getLogger("client_side_portals_test")
                    .info("PIP Nether actual native intent: commit={}, predicted={}", commit, predicted);
            if (commit != null && commit.kind() == LocalPortalCommit.Kind.NETHER) {
                var authoritative = commit.landing();
                boolean sameLink = predicted != null && predicted.position().distanceToSqr(authoritative.position()) <= 2.25
                        && Math.abs(Mth.wrapDegrees(predicted.yaw() - authoritative.yaw())) <= 35
                        && Math.abs(predicted.pitch() - authoritative.pitch()) <= 30;
                boolean snapshot = sameLink && PortalTransitions.commitSnapshot(client, destination, authoritative,
                        commit.instant());
                if (trace) org.slf4j.LoggerFactory.getLogger("client_side_portals_test")
                        .info("PIP Nether native gates sameLink={} snapshotCommitted={}", sameLink, snapshot);
                if (!snapshot && commit.instant()) {
                    PortalTransitions.useNativeInstantArrival(destination);
                } else if (!snapshot && PortalSettings.legacyTransitionTest()
                        && (PreviewMeshProbe.preparedLocalCrossing(client) || predicted != null)) {
                    PortalTransitions.commit(destination, PreviewMeshProbe.preparedNetherFrame(client, predicted), predicted);
                } else if (!snapshot) {
                    PortalTransitions.useNativeSurvivalArrival(destination);
                }
            }
        } else if (client.level != null && destination != null
                && (client.level.dimension().equals(Level.END) != destination.dimension().equals(Level.END))) {
            var commit = LocalPortalCommit.take(client, client.level, destination);
            if (commit != null && commit.kind() == LocalPortalCommit.Kind.END) {
                PortalTransitions.commitEndSnapshot(client, destination, commit);
            }
            // The native first exit credits need no special case here: that
            // path never supplies a private PortalProcessor witness at all.
        }
        NetherSnapshots.beforeRespawn(client, destination);
    }
}
