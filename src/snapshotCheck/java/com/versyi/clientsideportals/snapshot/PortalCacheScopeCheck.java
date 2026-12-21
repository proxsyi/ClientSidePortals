package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import com.mojang.serialization.Codec;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;

final class PortalCacheScopeCheck {
    private PortalCacheScopeCheck() {}

    static void verify() throws Exception {
        Path root = Files.createTempDirectory("csp-cache-scope-");
        try {
            var opening = new PortalOpening("minecraft:overworld", new BlockPos(0, 64, 0),
                    Direction.Axis.X, 2, 3);
            Path game = root.resolve("game");
            Path saveA = root.resolve("saves/world-a");
            Path saveB = root.resolve("saves/world-b");
            Files.createDirectories(saveA);
            Files.createDirectories(saveB);
            Path legacy = saveA.resolve("client-side-portals");
            Files.createDirectories(legacy.resolve("end-routes"));
            Path legacyNether = NetherSnapshots.fileFor(legacy, opening);
            Path legacyEnd = NetherSnapshots.fileFor(legacy.resolve("end-routes"), "legacy-end-route");
            Files.write(legacyNether, new byte[]{1, 2, 3});
            Files.write(legacyEnd, new byte[]{4, 5, 6});

            Path localDirectory = PortalCacheScope.localWorldDirectory(game, saveA);
            var localA = new PortalCacheScope(new Object(), localDirectory);
            var localAReopened = new PortalCacheScope(new Object(),
                    PortalCacheScope.localWorldDirectory(game, saveA));
            var localB = new PortalCacheScope(new Object(), PortalCacheScope.localWorldDirectory(game, saveB));
            Path localFile = NetherSnapshots.fileFor(localA.directory(), opening);
            require(localDirectory.startsWith(game.resolve("clientsideportals"))
                    && Files.isRegularFile(localFile)
                    && java.util.Arrays.equals(Files.readAllBytes(localFile), new byte[]{1, 2, 3})
                    && java.util.Arrays.equals(Files.readAllBytes(
                            NetherSnapshots.fileFor(localA.directory().resolve("end-routes"), "legacy-end-route")),
                            new byte[]{4, 5, 6}),
                    "legacy Nether and End snapshots migrate intact into the shared game cache root");
            require(localFile.equals(NetherSnapshots.fileFor(localAReopened.directory(), opening)),
                    "same local save reuses its cache after a new session");
            require(!localDirectory.equals(localB.directory())
                    && !Files.exists(NetherSnapshots.fileFor(localB.directory(), opening)),
                    "different local saves receive isolated cache directories");

            Path renamedSave = root.resolve("saves/renamed-world");
            Files.move(saveA, renamedSave);
            require(localDirectory.equals(PortalCacheScope.localWorldDirectory(game, renamedSave)),
                    "singleplayer cache identity follows the save across a folder rename");
            Path renamedLegacyNether = renamedSave.resolve("client-side-portals")
                    .resolve(legacy.relativize(legacyNether));
            Path renamedLegacyEnd = renamedSave.resolve("client-side-portals")
                    .resolve(legacy.relativize(legacyEnd));
            require(Files.isRegularFile(renamedLegacyNether)
                    && java.util.Arrays.equals(Files.readAllBytes(renamedLegacyNether), new byte[]{1, 2, 3})
                    && Files.isRegularFile(renamedLegacyEnd)
                    && java.util.Arrays.equals(Files.readAllBytes(renamedLegacyEnd), new byte[]{4, 5, 6}),
                    "legacy source data remains intact after migration");
            checkMigrationConflictCanRetry(root);
            checkMigrationRefusesSymbolicLinks(root);
            checkMigrationRefusesDestinationSymbolicLinks(root);
            checkCrashAfterStagingCanResume(root);
            checkConcurrentMigrationAcrossProcesses(root);

            UUID firstLogin = UUID.fromString("00000000-0000-0000-0000-000000000001");
            UUID secondLogin = UUID.fromString("00000000-0000-0000-0000-000000000002");
            Path firstSession = PortalCacheScope.loopbackDirectory(game, "127.0.0.1", 25565, 77L, firstLogin);
            Path secondSession = PortalCacheScope.loopbackDirectory(game, "127.0.0.1", 25565, 77L, secondLogin);
            require(!firstSession.equals(secondSession),
                    "same endpoint and seed in a different server session gets a fresh cache scope");
            Path remoteA = PortalCacheScope.serverDirectory(game, "Example.COM.", 25565, 77L);
            Path remoteNormalized = PortalCacheScope.serverDirectory(game, "example.com", 25565, 77L);
            Path remoteOtherPort = PortalCacheScope.serverDirectory(game, "example.com", 25566, 77L);
            Path remoteOtherSeed = PortalCacheScope.serverDirectory(game, "example.com", 25565, 78L);
            require(remoteA.equals(remoteNormalized) && !remoteA.equals(remoteOtherPort)
                    && !remoteA.equals(remoteOtherSeed)
                    && remoteA.startsWith(game.resolve("clientsideportals")),
                    "remote vanilla-server cache identity normalizes the host and isolates port and seed");
            Path oldNether = NetherSnapshots.fileFor(firstSession, opening);
            Files.createDirectories(oldNether.getParent());
            Files.write(oldNether, new byte[]{4, 5, 6});
            require(CachedPortalRoute.NETHER.prepare(secondSession, opening, null) == null,
                    "unverifiable prior-session Nether cache falls back without a cache hit");

            var endOpening = new EndPortalPatch("minecraft:the_end", java.util.List.of(BlockPos.ZERO));
            Path firstEnd = NetherSnapshots.fileFor(firstSession.resolve("end-routes"), endOpening.key());
            Path secondEnd = NetherSnapshots.fileFor(secondSession.resolve("end-routes"), endOpening.key());
            Files.createDirectories(firstEnd.getParent());
            Files.write(firstEnd, new byte[]{7, 8, 9});
            require(!Files.exists(secondEnd) && CachedPortalRoute.END.prepare(secondSession, endOpening, null) == null,
                    "unverifiable prior-session End return preview falls back without exposing arrival data");
            require(firstEnd.startsWith(firstSession.resolve("end-routes"))
                    && !firstEnd.startsWith(game.resolve("shared")),
                    "End arrival cache remains inside the private session scope");
            System.out.println("Portal cache scopes preserve same-save paths and isolate unverifiable loopback sessions");
        } finally {
            try (var files = Files.walk(root)) {
                for (var path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void checkMigrationConflictCanRetry(Path root) throws Exception {
        Path game = root.resolve("game");
        Path save = root.resolve("saves/migration-conflict");
        Files.createDirectories(save);
        var identity = UUID.fromString("00000000-0000-0000-0000-000000000004");
        Files.writeString(save.resolve(".client-side-portals-id"), identity.toString(),
                java.nio.charset.StandardCharsets.UTF_8);

        Path source = save.resolve("client-side-portals/retry.nbt");
        Path alreadyCopiedSource = save.resolve("client-side-portals/already-copied.nbt");
        Files.createDirectories(source.getParent());
        byte[] legacy = new byte[]{9, 8, 7};
        byte[] alreadyCopied = new byte[]{6, 5, 4};
        Files.write(source, legacy);
        Files.write(alreadyCopiedSource, alreadyCopied);
        Path destination = game.resolve("clientsideportals/singleplayer").resolve(identity.toString())
                .resolve("retry.nbt");
        Path alreadyCopiedDestination = destination.resolveSibling("already-copied.nbt");
        Files.createDirectories(destination.getParent());
        byte[] conflicting = new byte[]{1, 2, 3};
        Files.write(destination, conflicting);
        Files.write(alreadyCopiedDestination, alreadyCopied);

        boolean rejected = false;
        try {
            PortalCacheScope.localWorldDirectory(game, save);
        } catch (java.io.IOException expected) {
            rejected = true;
        }
        Path marker = save.resolve(".client-side-portals-migrated-v1");
        require(rejected && !Files.exists(marker)
                        && java.util.Arrays.equals(Files.readAllBytes(source), legacy)
                        && java.util.Arrays.equals(Files.readAllBytes(destination), conflicting)
                        && java.util.Arrays.equals(Files.readAllBytes(alreadyCopiedSource), alreadyCopied)
                        && java.util.Arrays.equals(Files.readAllBytes(alreadyCopiedDestination), alreadyCopied),
                "a partial legacy copy survives a later conflict without marking migration complete");

        Files.write(destination, legacy);
        Path recovered = PortalCacheScope.localWorldDirectory(game, save);
        require(recovered.equals(destination.getParent()) && Files.readString(marker).equals("v1")
                        && java.util.Arrays.equals(Files.readAllBytes(destination), legacy)
                        && java.util.Arrays.equals(Files.readAllBytes(alreadyCopiedDestination), alreadyCopied)
                        && java.util.Arrays.equals(Files.readAllBytes(source), legacy)
                        && java.util.Arrays.equals(Files.readAllBytes(alreadyCopiedSource), alreadyCopied),
                "resolving a migration conflict resumes intact partial data without removing legacy sources");
    }

    private static void checkMigrationRefusesSymbolicLinks(Path root) throws Exception {
        Path game = root.resolve("game-symlink");
        Path save = root.resolve("saves/migration-symlink");
        Path legacy = save.resolve("client-side-portals");
        Path outside = root.resolve("outside-legacy-root");
        Files.createDirectories(legacy);
        Files.createDirectories(outside);
        byte[] secret = new byte[]{11, 12, 13};
        Files.write(outside.resolve("outside.nbt"), secret);
        Files.createSymbolicLink(legacy.resolve("external"), outside);

        boolean rejected = false;
        try {
            PortalCacheScope.localWorldDirectory(game, save);
        } catch (java.io.IOException expected) {
            rejected = true;
        }
        UUID identity = UUID.fromString(Files.readString(save.resolve(".client-side-portals-id"),
                java.nio.charset.StandardCharsets.UTF_8));
        Path destination = game.resolve("clientsideportals/singleplayer").resolve(identity.toString());
        require(rejected && !Files.exists(save.resolve(".client-side-portals-migrated-v1"))
                        && Files.isSymbolicLink(legacy.resolve("external"))
                        && !Files.exists(destination.resolve("external/outside.nbt"))
                        && java.util.Arrays.equals(Files.readAllBytes(outside.resolve("outside.nbt")), secret),
                "legacy migration refuses symbolic links without following them or marking success");
    }

    private static void checkMigrationRefusesDestinationSymbolicLinks(Path root) throws Exception {
        Path game = root.resolve("game-destination-symlink");
        Path save = root.resolve("saves/migration-destination-symlink");
        Path source = save.resolve("client-side-portals/external/payload.nbt");
        Path outside = root.resolve("outside-destination-root");
        UUID identity = UUID.fromString("00000000-0000-0000-0000-000000000005");
        Files.createDirectories(source.getParent());
        Files.createDirectories(outside);
        byte[] payload = new byte[]{21, 34, 55};
        Files.write(source, payload);
        Files.writeString(save.resolve(".client-side-portals-id"), identity.toString(),
                java.nio.charset.StandardCharsets.UTF_8);
        Path destinationRoot = game.resolve("clientsideportals/singleplayer").resolve(identity.toString());
        Files.createDirectories(destinationRoot);
        Files.createSymbolicLink(destinationRoot.resolve("external"), outside);

        boolean rejected = false;
        try {
            PortalCacheScope.localWorldDirectory(game, save);
        } catch (java.io.IOException expected) {
            rejected = true;
        }
        require(rejected && Files.isSymbolicLink(destinationRoot.resolve("external"))
                        && !Files.exists(outside.resolve("payload.nbt"))
                        && !Files.exists(save.resolve(".client-side-portals-migrated-v1"))
                        && java.util.Arrays.equals(Files.readAllBytes(source), payload),
                "legacy migration refuses destination symlinks without writing outside the cache root");
    }

    private static void checkCrashAfterStagingCanResume(Path root) throws Exception {
        Path game = root.resolve("game-migration-interrupted");
        Path save = root.resolve("saves/migration-interrupted");
        Path source = save.resolve("client-side-portals/nested/restart.bin");
        Path coordination = root.resolve("migration-interruption-coordination");
        Files.createDirectories(source.getParent());
        Files.createDirectories(coordination);
        byte[] payload = new byte[2 * 1024 * 1024];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i * 17 + 3);
        Files.write(source, payload);

        Path ready = coordination.resolve("worker.ready");
        Path gate = coordination.resolve("start");
        Process worker = null;
        try {
            String javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            String classPath = System.getProperty("java.class.path");
            worker = new ProcessBuilder(javaExecutable, "-cp", classPath,
                    PortalCacheMigrationProcessProbe.class.getName(), save.toString(), game.toString(),
                    ready.toString(), gate.toString(), "halt-after-stage")
                    .redirectErrorStream(true).start();
            awaitMigrationWorkers(java.util.List.of(worker), java.util.List.of(ready));
            Files.createFile(gate);
            if (!worker.waitFor(20, java.util.concurrent.TimeUnit.SECONDS))
                throw new AssertionError("Interrupted migration worker did not halt at the staged-file boundary");
            String output = new String(worker.getInputStream().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            require(worker.exitValue() == 73, "migration worker is forcibly terminated after stage verification: " + output);

            UUID identity = UUID.fromString(Files.readString(save.resolve(".client-side-portals-id"),
                    java.nio.charset.StandardCharsets.UTF_8));
            Path destination = game.resolve("clientsideportals/singleplayer").resolve(identity.toString());
            Path target = destination.resolve("nested/restart.bin");
            Path marker = save.resolve(".client-side-portals-migrated-v1");
            Path staged;
            try (var files = Files.list(target.getParent())) {
                staged = files.filter(path -> path.getFileName().toString().startsWith(".csp-migrate-"))
                        .findFirst().orElse(null);
            }
            require(!Files.exists(marker) && !Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                            && staged != null && Files.isRegularFile(staged) && Files.mismatch(source, staged) == -1
                            && Files.isRegularFile(source) && Files.size(source) == payload.length,
                    "crash after stage verification leaves source intact without publishing target or completion marker");

            Path resumed = PortalCacheScope.localWorldDirectory(game, save);
            require(resumed.equals(destination) && Files.readString(marker).equals("v1")
                            && Files.isRegularFile(target) && Files.mismatch(source, target) == -1,
                    "restarting an interrupted migration copies intact legacy data before publishing completion");
            System.out.println("Portal cache migration resumed safely after staged-file process termination");
        } finally {
            if (worker != null && worker.isAlive()) worker.destroyForcibly();
        }
    }

    private static void checkConcurrentMigrationAcrossProcesses(Path root) throws Exception {
        Path game = root.resolve("game-migration-process-race");
        Path save = root.resolve("saves/migration-process-race");
        Path legacy = save.resolve("client-side-portals");
        Path legacyFiles = legacy.resolve("nested");
        Path coordination = root.resolve("migration-process-race-coordination");
        Files.createDirectories(legacyFiles);
        Files.createDirectories(coordination);
        var payloads = new java.util.ArrayList<byte[]>();
        for (int file = 0; file < 16; file++) {
            byte[] payload = new byte[512 * 1024];
            for (int offset = 0; offset < payload.length; offset++)
                payload[offset] = (byte) (offset * 31 + file);
            payloads.add(payload);
            Files.write(legacyFiles.resolve("snapshot-" + file + ".bin"), payload);
        }

        Path gate = coordination.resolve("start");
        var ready = java.util.List.of(coordination.resolve("worker-1.ready"),
                coordination.resolve("worker-2.ready"));
        var workers = new java.util.ArrayList<Process>();
        try {
            String javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            String classPath = System.getProperty("java.class.path");
            for (Path signal : ready) {
                workers.add(new ProcessBuilder(javaExecutable, "-cp", classPath,
                        PortalCacheMigrationProcessProbe.class.getName(), save.toString(), game.toString(),
                        signal.toString(), gate.toString()).redirectErrorStream(true).start());
            }
            awaitMigrationWorkers(workers, ready);
            Files.createFile(gate);
            for (Process worker : workers) {
                if (!worker.waitFor(30, java.util.concurrent.TimeUnit.SECONDS))
                    throw new AssertionError("Concurrent migration worker did not finish");
            }

            UUID identity = UUID.fromString(Files.readString(save.resolve(".client-side-portals-id"),
                    java.nio.charset.StandardCharsets.UTF_8));
            Path destination = game.resolve("clientsideportals/singleplayer").resolve(identity.toString());
            for (int i = 0; i < workers.size(); i++) {
                Process worker = workers.get(i);
                String output = new String(worker.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                require(worker.exitValue() == 0
                                && output.contains("CSP_MIGRATION_PROCESS_OK=" + destination.toAbsolutePath()),
                        "independent migration process succeeds into the shared save scope: " + output);
            }
            require(Files.readString(save.resolve(".client-side-portals-migrated-v1").toAbsolutePath())
                            .equals("v1"),
                    "concurrent migration processes publish one valid completion marker");
            for (int file = 0; file < payloads.size(); file++) {
                Path source = legacyFiles.resolve("snapshot-" + file + ".bin");
                Path copied = destination.resolve("nested/snapshot-" + file + ".bin");
                require(Files.isRegularFile(copied) && Files.mismatch(source, copied) == -1,
                        "concurrent migration preserves file " + file + " byte-for-byte");
            }
            try (var paths = Files.walk(destination)) {
                require(paths.noneMatch(path -> path.getFileName().toString().startsWith(".csp-migrate-")),
                        "concurrent migration leaves no staged data files");
            }
            try (var paths = Files.list(save)) {
                require(paths.noneMatch(path -> path.getFileName().toString().startsWith(".csp-migration-marker-")),
                        "concurrent migration leaves no staged completion markers");
            }
            System.out.println("Portal cache migration succeeded in two concurrent JVMs with all legacy files intact");
        } finally {
            for (Process worker : workers) if (worker.isAlive()) worker.destroyForcibly();
        }
    }

    private static void awaitMigrationWorkers(java.util.List<Process> workers, java.util.List<Path> ready)
            throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            boolean allReady = true;
            for (int i = 0; i < workers.size(); i++) {
                if (!workers.get(i).isAlive()) {
                    String output = new String(workers.get(i).getInputStream().readAllBytes(),
                            java.nio.charset.StandardCharsets.UTF_8);
                    throw new AssertionError("Migration worker exited before the shared start gate: " + output);
                }
                if (!Files.exists(ready.get(i))) allReady = false;
            }
            if (allReady) return;
            Thread.sleep(10);
        }
        throw new AssertionError("Concurrent migration workers did not reach the start gate");
    }

    static void verifyEndRoute(EndPortalPatch opening, CompoundTag snapshot,
            Codec<PalettedContainer<BlockState>> codec) throws Exception {
        Path worldRoot = Files.createTempDirectory("csp-end-route-scope-");
        try {
            Path gameDirectory = worldRoot.resolve("game");
            Path saveRoot = worldRoot.resolve("save");
            Files.createDirectories(saveRoot);
            Path worldDirectory = PortalCacheScope.localWorldDirectory(gameDirectory, saveRoot);
            Path file = NetherSnapshots.fileFor(worldDirectory.resolve("end-routes"), opening.key());
            Files.createDirectories(file.getParent());
            net.minecraft.nbt.NbtIo.writeCompressed(snapshot, file);

            var reopenedWorld = new PortalCacheScope(new Object(),
                    PortalCacheScope.localWorldDirectory(gameDirectory, saveRoot));
            require(CachedPortalRoute.END.prepare(reopenedWorld.directory(), opening, codec) != null,
                    "a valid same-save End return preview warms after a new local session");

            Path remoteDirectory = PortalCacheScope.serverDirectory(gameDirectory, "example.invalid", 25565, 77L);
            Path remoteDirectoryAfterReconnect = PortalCacheScope.serverDirectory(
                    gameDirectory, "example.invalid", 25565, 77L);
            Path remoteEndFile = NetherSnapshots.fileFor(remoteDirectory.resolve("end-routes"), opening.key());
            Files.createDirectories(remoteEndFile.getParent());
            net.minecraft.nbt.NbtIo.writeCompressed(snapshot, remoteEndFile);
            require(remoteDirectory.equals(remoteDirectoryAfterReconnect)
                            && CachedPortalRoute.END.prepare(remoteDirectoryAfterReconnect, opening, codec) != null,
                    "a same-endpoint and same-seed remote End snapshot remains readable after reconnect");
            var arrival = SnapshotRegion.readEnd(file, opening, codec);
            var savedArrival = snapshot.getCompoundOrEmpty("arrival");
            require(arrival.position().x == savedArrival.getDouble("x").orElseThrow()
                    && arrival.position().y == savedArrival.getDouble("y").orElseThrow()
                    && arrival.position().z == savedArrival.getDouble("z").orElseThrow()
                    && file.startsWith(worldDirectory.resolve("end-routes")),
                    "observed End return anchor remains in the private local route file");

            Path otherSession = PortalCacheScope.loopbackDirectory(worldRoot, "127.0.0.1", 25565, 77L,
                    UUID.fromString("00000000-0000-0000-0000-000000000003"));
            require(CachedPortalRoute.END.prepare(otherSession, opening, codec) == null,
                    "a different loopback session cannot warm a previous End arrival preview");
            System.out.println("End return cache warms only within its owning save or persistent remote scope and keeps arrival data private");
        } finally {
            try (var files = Files.walk(worldRoot)) {
                for (var path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void require(boolean state, String expectation) {
        if (!state) throw new AssertionError(expectation);
    }
}