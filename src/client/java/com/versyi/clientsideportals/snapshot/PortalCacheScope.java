package com.versyi.clientsideportals.snapshot;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.world.level.storage.LevelResource;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.WeakHashMap;

/** Keeps locally observed snapshots in the current world only; it never exchanges data with peers. */
public record PortalCacheScope(Object session, Path directory) {
    private static final String LOOPBACK_FIXTURE = "clientSidePortals.loopbackFixture";
    // Used on the client thread only. Values retain the directory, never the listener key.
    private static final WeakHashMap<ClientPacketListener, Path> LOOPBACK = new WeakHashMap<>();

    public static void onLogin(Minecraft client, ClientPacketListener listener, long seedFingerprint) {
        LOOPBACK.remove(listener);
        if (!FabricLoader.getInstance().isDevelopmentEnvironment() || !Boolean.getBoolean(LOOPBACK_FIXTURE)
                || client.getSingleplayerServer() != null || listener.getServerData() == null
                || !(listener.getConnection().getRemoteAddress() instanceof InetSocketAddress peer)
                || peer.getAddress() == null || !peer.getAddress().isLoopbackAddress()) return;
        var address = ServerAddress.parseString(listener.getServerData().ip);
        String host = address.getHost();
        if (!host.equals("127.0.0.1") && !host.equals("::1")) return;
        Path dir = loopbackDirectory(client.gameDirectory.toPath(), host, address.getPort(), seedFingerprint,
                UUID.randomUUID());
        LOOPBACK.put(listener, dir);
    }

    public static PortalCacheScope current(Minecraft client) {
        var server = client.getSingleplayerServer();
        if (server != null) return new PortalCacheScope(server,
                localWorldDirectory(server.getWorldPath(LevelResource.ROOT)));
        var listener = client.getConnection();
        Path directory = listener == null ? null : LOOPBACK.get(listener);
        return directory == null ? null : new PortalCacheScope(listener, directory);
    }

    static Path localWorldDirectory(Path worldRoot) {
        return worldRoot.resolve("client-side-portals");
    }

    static Path loopbackDirectory(Path gameDirectory, String host, int port, long seedFingerprint, UUID session) {
        return gameDirectory.resolve("client-side-portals").resolve("loopback-fixtures")
                .resolve(fingerprint(host, port, seedFingerprint)).resolve("sessions").resolve(session.toString());
    }

    static String fingerprint(String host, int port, long seedFingerprint) {
        try {
            var bytes = ("csp-loopback-v1\n" + host + "\n" + port + "\n" + seedFingerprint)
                    .getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
