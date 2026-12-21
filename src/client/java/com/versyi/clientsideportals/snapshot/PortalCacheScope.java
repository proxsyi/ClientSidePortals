package com.versyi.clientsideportals.snapshot;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.IDN;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;

/** Keeps locally observed snapshots in the current world only; it never exchanges data with peers. */
public record PortalCacheScope(Object session, Path directory) {
    private static final Logger LOGGER = LoggerFactory.getLogger("client_side_portals");
    private static final String CACHE_ROOT = "clientsideportals";
    private static final String SAVE_ID_FILE = ".client-side-portals-id";
    private static final String MIGRATION_FILE = ".client-side-portals-migrated-v1";
    private static final String LOOPBACK_FIXTURE = "clientSidePortals.loopbackFixture";
    // Values retain only paths so weak keys do not keep worlds or connections alive.
    private static final WeakHashMap<MinecraftServer, Optional<Path>> LOCAL = new WeakHashMap<>();
    private static final WeakHashMap<ClientPacketListener, Path> REMOTE = new WeakHashMap<>();

    public static void onLogin(Minecraft client, ClientPacketListener listener, long seedFingerprint) {
        REMOTE.remove(listener);
        if (client.getSingleplayerServer() != null) {
            localDirectory(client, client.getSingleplayerServer());
            return;
        }
        if (listener.getServerData() == null
                || !(listener.getConnection().getRemoteAddress() instanceof InetSocketAddress peer)) return;
        var address = ServerAddress.parseString(listener.getServerData().ip);
        String host = normalizeHost(address.getHost());
        if (host == null) return;
        boolean loopbackFixture = FabricLoader.getInstance().isDevelopmentEnvironment()
                && Boolean.getBoolean(LOOPBACK_FIXTURE) && peer.getAddress() != null
                && peer.getAddress().isLoopbackAddress()
                && (host.equals("127.0.0.1") || host.equals("::1"));
        Path dir = loopbackFixture
                ? loopbackDirectory(client.gameDirectory.toPath(), host, address.getPort(), seedFingerprint,
                        UUID.randomUUID())
                : serverDirectory(client.gameDirectory.toPath(), host, address.getPort(), seedFingerprint);
        REMOTE.put(listener, dir);
    }

    public static PortalCacheScope current(Minecraft client) {
        var server = client.getSingleplayerServer();
        if (server != null) {
            Path directory = localDirectory(client, server);
            return directory == null ? null : new PortalCacheScope(server, directory);
        }
        var listener = client.getConnection();
        Path directory = listener == null ? null : REMOTE.get(listener);
        return directory == null ? null : new PortalCacheScope(listener, directory);
    }

    private static Path localDirectory(Minecraft client, MinecraftServer server) {
        synchronized (LOCAL) {
            if (LOCAL.containsKey(server)) return LOCAL.get(server).orElse(null);
            try {
                Path directory = localWorldDirectory(client.gameDirectory.toPath(),
                        server.getWorldPath(LevelResource.ROOT));
                LOCAL.put(server, Optional.of(directory));
                return directory;
            } catch (IOException | RuntimeException failure) {
                LOCAL.put(server, Optional.empty());
                LOGGER.warn("Could not resolve the local portal cache; retaining vanilla rendering", failure);
                return null;
            }
        }
    }

    static Path localWorldDirectory(Path gameDirectory, Path worldRoot) throws IOException {
        return localWorldDirectory(gameDirectory, worldRoot, () -> {});
    }

    static Path localWorldDirectory(Path gameDirectory, Path worldRoot, Runnable afterStageVerified)
            throws IOException {
        Path game = gameDirectory.toAbsolutePath().normalize();
        Path world = worldRoot.toAbsolutePath().normalize();
        Files.createDirectories(game);
        Files.createDirectories(world);
        UUID identity = saveIdentity(world);
        Path directory = game.resolve(CACHE_ROOT).resolve("singleplayer").resolve(identity.toString());
        migrateLegacy(world, game, directory, afterStageVerified);
        return directory;
    }

    private static UUID saveIdentity(Path worldRoot) throws IOException {
        Path marker = worldRoot.resolve(SAVE_ID_FILE);
        try {
            return readIdentity(marker);
        } catch (java.nio.file.NoSuchFileException missing) {
            UUID created = UUID.randomUUID();
            try {
                Files.writeString(marker, created.toString(), StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                return created;
            } catch (FileAlreadyExistsException raced) {
                return readIdentity(marker);
            }
        }
    }

    private static UUID readIdentity(Path marker) throws IOException {
        var attributes = Files.readAttributes(marker, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.size() > 64)
            throw new IOException("Local portal save identity is not a small regular file");
        String value = Files.readString(marker, StandardCharsets.UTF_8).trim();
        try {
            UUID identity = UUID.fromString(value);
            if (!identity.toString().equals(value)) throw new IllegalArgumentException("non-canonical UUID");
            return identity;
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Local portal save identity is malformed", invalid);
        }
    }

    private static void migrateLegacy(Path worldRoot, Path trustedGameRoot, Path destination,
                                      Runnable afterStageVerified) throws IOException {
        Path marker = worldRoot.resolve(MIGRATION_FILE);
        try {
            var attributes = Files.readAttributes(marker, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile() || attributes.size() > 16
                    || !Files.readString(marker, StandardCharsets.UTF_8).equals("v1"))
                throw new IOException("Legacy portal cache migration marker is invalid");
            return;
        } catch (java.nio.file.NoSuchFileException missing) {
            // Continue with the one-time migration.
        }

        Path legacy = worldRoot.resolve("client-side-portals");
        if (Files.exists(legacy, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(legacy, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Legacy portal cache is not a real directory");
            copyLegacyTree(legacy, trustedGameRoot, destination, afterStageVerified);
        }
        writeMigrationMarker(worldRoot, marker);
    }

    private static void copyLegacyTree(Path sourceRoot, Path trustedGameRoot, Path destinationRoot,
                                       Runnable afterStageVerified) throws IOException {
        Files.walkFileTree(sourceRoot, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes)
                    throws IOException {
                if (!attributes.isDirectory() || attributes.isSymbolicLink())
                    throw new IOException("Refusing non-directory in legacy portal cache");
                Path output = destinationRoot.resolve(sourceRoot.relativize(directory)).normalize();
                if (!output.startsWith(destinationRoot)) throw new IOException("Legacy cache path escaped its root");
                createDirectoriesWithoutSymlinks(trustedGameRoot, output);
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                if (!attributes.isRegularFile() || attributes.isSymbolicLink())
                    throw new IOException("Refusing non-regular file in legacy portal cache");
                Path output = destinationRoot.resolve(sourceRoot.relativize(file)).normalize();
                if (!output.startsWith(destinationRoot)) throw new IOException("Legacy cache path escaped its root");
                copyVerified(file, trustedGameRoot, output, afterStageVerified);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void copyVerified(Path source, Path trustedGameRoot, Path destination,
                                     Runnable afterStageVerified) throws IOException {
        createDirectoriesWithoutSymlinks(trustedGameRoot, destination.getParent());
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS)
                    || Files.mismatch(source, destination) != -1)
                throw new IOException("Conflicting legacy portal cache file: " + destination.getFileName());
            return;
        }
        Path staged = Files.createTempFile(destination.getParent(), ".csp-migrate-", ".tmp");
        try {
            Files.copy(source, staged, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            if (Files.mismatch(source, staged) != -1) throw new IOException("Legacy cache copy failed verification");
            afterStageVerified.run();
            try {
                Files.move(staged, destination);
            } catch (FileAlreadyExistsException raced) {
                if (!Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS)
                        || Files.mismatch(source, destination) != -1) throw raced;
            }
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static void createDirectoriesWithoutSymlinks(Path trustedRoot, Path target) throws IOException {
        Path root = trustedRoot.toAbsolutePath().normalize();
        Path normalized = target.toAbsolutePath().normalize();
        if (!normalized.startsWith(root) || Files.isSymbolicLink(root)
                || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Legacy cache destination is outside its real game directory");
        Path current = root;
        for (Path component : root.relativize(normalized)) {
            current = current.resolve(component);
            try {
                Files.createDirectory(current);
            } catch (FileAlreadyExistsException exists) {
                // Validate the existing component without following a symbolic link.
            }
            if (Files.isSymbolicLink(current) || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Refusing symbolic link or non-directory in portal cache destination");
        }
    }

    private static void writeMigrationMarker(Path worldRoot, Path marker) throws IOException {
        Path staged = Files.createTempFile(worldRoot, ".csp-migration-marker-", ".tmp");
        try {
            Files.writeString(staged, "v1", StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(staged, marker);
            } catch (FileAlreadyExistsException raced) {
                if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)
                        || !Files.readString(marker, StandardCharsets.UTF_8).equals("v1")) throw raced;
            }
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    static Path loopbackDirectory(Path gameDirectory, String host, int port, long seedFingerprint, UUID session) {
        return gameDirectory.resolve(CACHE_ROOT).resolve("loopback-fixtures")
                .resolve(fingerprint(host, port, seedFingerprint)).resolve("sessions").resolve(session.toString());
    }

    static Path serverDirectory(Path gameDirectory, String host, int port, long seedFingerprint) {
        String normalizedHost = normalizeHost(host);
        if (normalizedHost == null) throw new IllegalArgumentException("Server host is empty or invalid");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Server port is outside 1..65535");
        String identity = fingerprint("csp-server-v1", normalizedHost, port, seedFingerprint);
        return gameDirectory.toAbsolutePath().normalize().resolve(CACHE_ROOT).resolve("servers").resolve(identity);
    }

    static String normalizeHost(String host) {
        if (host == null) return null;
        String normalized = host.trim();
        if (normalized.startsWith("[") && normalized.endsWith("]"))
            normalized = normalized.substring(1, normalized.length() - 1);
        if (normalized.isEmpty() || normalized.startsWith("[") || normalized.endsWith("]")) return null;
        if (normalized.indexOf(':') >= 0) return normalized.toLowerCase(Locale.ROOT);
        if (normalized.endsWith(".")) normalized = normalized.substring(0, normalized.length() - 1);
        if (normalized.isEmpty()) return null;
        try {
            return IDN.toASCII(normalized, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    static String fingerprint(String host, int port, long seedFingerprint) {
        return fingerprint("csp-loopback-v1", host, port, seedFingerprint);
    }

    private static String fingerprint(String namespace, String host, int port, long seedFingerprint) {
        try {
            var bytes = (namespace + "\n" + host + "\n" + port + "\n" + seedFingerprint)
                    .getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}