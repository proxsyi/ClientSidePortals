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
            var localA = new PortalCacheScope(new Object(), PortalCacheScope.localWorldDirectory(saveA));
            var localAReopened = new PortalCacheScope(new Object(), PortalCacheScope.localWorldDirectory(saveA));
            var localB = new PortalCacheScope(new Object(), PortalCacheScope.localWorldDirectory(saveB));
            Path localFile = NetherSnapshots.fileFor(localA.directory(), opening);
            Files.createDirectories(localFile.getParent());
            Files.write(localFile, new byte[]{1, 2, 3});
            require(localFile.equals(NetherSnapshots.fileFor(localAReopened.directory(), opening))
                    && Files.isRegularFile(NetherSnapshots.fileFor(localAReopened.directory(), opening)),
                    "same local save reuses its scoped snapshot path after a new session");
            require(!Files.exists(NetherSnapshots.fileFor(localB.directory(), opening)),
                    "different local save cannot see another world's snapshot");

            UUID firstLogin = UUID.fromString("00000000-0000-0000-0000-000000000001");
            UUID secondLogin = UUID.fromString("00000000-0000-0000-0000-000000000002");
            Path firstSession = PortalCacheScope.loopbackDirectory(game, "127.0.0.1", 25565, 77L, firstLogin);
            Path secondSession = PortalCacheScope.loopbackDirectory(game, "127.0.0.1", 25565, 77L, secondLogin);
            require(!firstSession.equals(secondSession),
                    "same endpoint and seed in a different server session gets a fresh cache scope");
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

    static void verifyEndRoute(EndPortalPatch opening, CompoundTag snapshot,
            Codec<PalettedContainer<BlockState>> codec) throws Exception {
        Path worldRoot = Files.createTempDirectory("csp-end-route-scope-");
        try {
            Path worldDirectory = PortalCacheScope.localWorldDirectory(worldRoot);
            Path file = NetherSnapshots.fileFor(worldDirectory.resolve("end-routes"), opening.key());
            Files.createDirectories(file.getParent());
            net.minecraft.nbt.NbtIo.writeCompressed(snapshot, file);

            var reopenedWorld = new PortalCacheScope(new Object(),
                    PortalCacheScope.localWorldDirectory(worldRoot));
            require(CachedPortalRoute.END.prepare(reopenedWorld.directory(), opening, codec) != null,
                    "a valid same-save End return preview warms after a new local session");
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
            System.out.println("End return cache reloads only from its local save and keeps arrival data private");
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
