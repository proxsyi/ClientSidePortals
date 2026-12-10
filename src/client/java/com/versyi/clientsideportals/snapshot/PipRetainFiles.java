package com.versyi.clientsideportals.snapshot;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;

/** One bounded check at authoritative End commit. Never used by a render draw or tick. */
final class PipRetainFiles {
    static final int MAX_UNIQUE_FILES = 8;
    static final long METADATA_BUDGET_NANOS = 2_500_000L;

    record Route(Object opening, CachedPortalRoute.CacheStamp publishedStamp) {}
    record Result(boolean accepted, int checks, long elapsedNanos) {}

    private PipRetainFiles() {}

    static Result current(PortalCacheScope scope, List<Route> submitted) {
        long begin = System.nanoTime();
        int checks = 0;
        if (scope == null || submitted.isEmpty() || submitted.size() > 16) return reject(checks, begin);
        var exact = new LinkedHashMap<Path, CachedPortalRoute.CacheStamp>();
        for (var route : submitted) {
            var expected = switch (route.opening) {
                case PortalOpening nether -> NetherSnapshots.fileFor(scope.directory(), nether);
                case EndPortalPatch end -> NetherSnapshots.fileFor(scope.directory().resolve("end-routes"), end.key());
                case null, default -> null;
            };
            var stamp = route.publishedStamp;
            if (expected == null || stamp == null || stamp.identity() == null
                    || !stamp.file().normalize().equals(expected.normalize())) return reject(checks, begin);
            var previous = exact.putIfAbsent(expected.normalize(), stamp);
            if (previous != null && !previous.equals(stamp) || exact.size() > MAX_UNIQUE_FILES)
                return reject(checks, begin);
        }
        for (var stamp : exact.values()) {
            if (System.nanoTime() - begin >= METADATA_BUDGET_NANOS) return reject(checks, begin);
            checks++;
            if (!stamp.current()) return reject(checks, begin);
        }
        long elapsed = System.nanoTime() - begin;
        return new Result(elapsed <= METADATA_BUDGET_NANOS, checks, elapsed);
    }

    private static Result reject(int checks, long begin) {
        return new Result(false, checks, System.nanoTime() - begin);
    }
}
