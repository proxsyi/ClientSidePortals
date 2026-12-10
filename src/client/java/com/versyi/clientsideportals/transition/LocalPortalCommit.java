package com.versyi.clientsideportals.transition;

import com.versyi.clientsideportals.snapshot.NetherLanding;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceKey;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;

import java.lang.ref.WeakReference;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** The private integrated server publishes the delay actually used and the resolved pose, never world data. */
public record LocalPortalCommit(boolean instant, NetherLanding landing, Kind kind, BlockPos entryTile) {
    public enum Kind { NETHER, END }
    private static final long EXPIRES_NS = 2_000_000_000L;
    private static final AtomicReference<Pending> PENDING = new AtomicReference<>();

    public static void publish(ServerLevel source, ServerPlayer player, TeleportTransition destination, int delay,
                               Kind kind, BlockPos entryTile) {
        if (!FabricLoader.getInstance().isDevelopmentEnvironment()) return;
        MinecraftServer server = source.getServer();
        var origin = source.dimension();
        var target = destination.newLevel().dimension();
        if (server.isDedicatedServer() || server.isPublished() || entryTile == null) return;
        boolean supported = switch (kind) {
            case NETHER -> origin.equals(Level.NETHER) && target.equals(Level.OVERWORLD)
                    || origin.equals(Level.OVERWORLD) && target.equals(Level.NETHER);
            case END -> origin.equals(Level.END) != target.equals(Level.END);
        };
        if (!supported) return;
        var pose = PositionMoveRotation.calculateAbsolute(PositionMoveRotation.of(player),
                PositionMoveRotation.of(destination), destination.relatives());
        var landing = new NetherLanding(pose.position(), pose.yRot(), pose.xRot());
        PENDING.set(new Pending(new WeakReference<>(server), player.getUUID(), origin, target, System.nanoTime(),
                new LocalPortalCommit(delay <= 0, landing, kind, entryTile.immutable())));
    }

    // Used only while the authoritative instant transfer has committed on the server,
    // but the current client frame still draws the source aperture.
    public static boolean instantPending(Minecraft client) {
        Pending pending = PENDING.get();
        return pending != null && pending.commit.kind == Kind.NETHER && pending.commit.instant && client.level != null && client.player != null
                && System.nanoTime() - pending.created <= EXPIRES_NS
                && client.getSingleplayerServer() != null && client.getSingleplayerServer() == pending.server.get()
                && pending.player.equals(client.player.getUUID()) && client.level.dimension().equals(pending.source);
    }

    public static LocalPortalCommit take(Minecraft client, ClientLevel source, ClientLevel destination) {
        if (source == null || destination == null || client.player == null || client.getSingleplayerServer() == null) {
            return null;
        }
        Pending pending = PENDING.getAndSet(null);
        if (pending == null || System.nanoTime() - pending.created > EXPIRES_NS
                || client.getSingleplayerServer() != pending.server.get() || !pending.player.equals(client.player.getUUID())
                || !source.dimension().equals(pending.source) || !destination.dimension().equals(pending.destination)) {
            return null;
        }
        return pending.commit;
    }

    private record Pending(WeakReference<MinecraftServer> server, UUID player, ResourceKey<Level> source,
                           ResourceKey<Level> destination, long created, LocalPortalCommit commit) {}
}
