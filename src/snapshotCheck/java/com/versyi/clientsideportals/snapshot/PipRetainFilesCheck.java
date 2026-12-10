package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class PipRetainFilesCheck {
    private PipRetainFilesCheck() {}

    static void verify() throws Exception {
        var directory = Files.createTempDirectory("csp-pip-retain-");
        try {
            var scope = new PortalCacheScope(new Object(), directory);
            var firstOpening = opening(0);
            var deeperOpening = opening(16);
            var first = file(scope, firstOpening);
            var deeper = file(scope, deeperOpening);
            var firstStamp = CachedPortalRoute.CacheStamp.read(first);
            var deeperStamp = CachedPortalRoute.CacheStamp.read(deeper);
            var one = new PipRetainFiles.Route(firstOpening, firstStamp);
            var two = new PipRetainFiles.Route(deeperOpening, deeperStamp);
            if (firstStamp.identity() != null && deeperStamp.identity() != null) {
                Files.write(directory.resolve("unrelated-cache.nbt"), new byte[] {7, 6, 5, 4});
                var positive = PipRetainFiles.current(scope, List.of(one, two, two));
                // The elapsed cap may conservatively reject a preempted or cold run.
                for (int attempt = 0; !positive.accepted() && attempt < 3; attempt++)
                    positive = PipRetainFiles.current(scope, List.of(one, two, two));
                require(positive.accepted() && positive.checks() == 2, "deduped valid metadata ignores unrelated churn");

                var moved = directory.resolve("staged-replacement.nbt");
                Files.write(moved, new byte[] {9, 8, 7, 6});
                Files.setLastModifiedTime(moved, deeperStamp.modified());
                Files.move(moved, deeper, StandardCopyOption.REPLACE_EXISTING);
                var replacement = CachedPortalRoute.CacheStamp.read(deeper);
                require(replacement.size() == deeperStamp.size() && replacement.modified().equals(deeperStamp.modified())
                        && !replacement.identity().equals(deeperStamp.identity()), "same-size/time new file identity");
                require(!PipRetainFiles.current(scope, List.of(one, two)).accepted()
                        && firstStamp.current(), "reject only affected submitted subtree");
            }
            var wrong = new PipRetainFiles.Route(deeperOpening, firstStamp);
            require(PipRetainFiles.current(scope, List.of(wrong)).checks() == 0,
                    "wrong route path rejected before filesystem stats");
            require(!PipRetainFiles.current(new PortalCacheScope(new Object(), directory.resolve("elsewhere")),
                    List.of(one)).accepted(), "other scope rejected");
            var tooMany = new ArrayList<PipRetainFiles.Route>();
            for (int i = 0; i <= PipRetainFiles.MAX_UNIQUE_FILES; i++) {
                var opening = opening(32 * (i + 1));
                tooMany.add(new PipRetainFiles.Route(opening, new CachedPortalRoute.CacheStamp(
                        NetherSnapshots.fileFor(directory, opening), new Object(), firstStamp.modified(), firstStamp.size())));
            }
            var saturated = PipRetainFiles.current(scope, tooMany);
            require(!saturated.accepted() && saturated.checks() == 0, "over-budget asset count rejected before I/O");
            System.out.println("PIP retention checks exact scoped file identities once, rejects stale inode and IO over-budget safely");
        } finally {
            try (var files = Files.walk(directory)) {
                for (var path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static PortalOpening opening(int x) {
        return new PortalOpening("minecraft:overworld", new BlockPos(x, 70, 5), Direction.Axis.X, 3, 3);
    }

    private static Path file(PortalCacheScope scope, PortalOpening opening) throws Exception {
        var path = NetherSnapshots.fileFor(scope.directory(), opening);
        Files.write(path, new byte[] {1, 2, 3, 4});
        return path;
    }

    private static void require(boolean state, String expectation) {
        if (!state) throw new AssertionError(expectation);
    }
}
