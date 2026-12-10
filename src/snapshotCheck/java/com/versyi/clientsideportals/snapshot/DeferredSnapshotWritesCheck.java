package com.versyi.clientsideportals.snapshot;

final class DeferredSnapshotWritesCheck {
    private static final long MS = 1_000_000L;

    private DeferredSnapshotWritesCheck() {}

    static void verify() {
        var queue = new DeferredSnapshotWrites<String, String>(2);
        queue.offer("big", "big-1", true, MS);
        queue.offer("small", "small-1", false, 2 * MS);
        require(new DeferredSnapshotWrites.Dispatch<>("small-1", DeferredSnapshotWrites.Release.IMMEDIATE)
                        .equals(queue.poll(2 * MS, value -> false)),
                "small snapshot is not blocked behind large hidden snapshot");
        require(queue.poll(90 * MS, value -> false) == null, "offscreen snapshot waits");
        queue.offer("big", "big-latest", true, 91 * MS);
        require(queue.poll(100 * MS, "big-1"::equals) == null, "superseded view cannot authorize newest write");
        for (long now = 101; now <= 167; now += 16) queue.frame(now * MS);
        require(queue.poll(170 * MS, "big-latest"::equals) == null, "first reveal alone does not start the writer");
        queue.frame(292 * MS);
        require(queue.poll(292 * MS, "big-latest"::equals) == null, "a new hitch clears the quiet-frame gate");
        for (long now = 308; now <= 340; now += 16) queue.frame(now * MS);
        require(new DeferredSnapshotWrites.Dispatch<>("big-latest", DeferredSnapshotWrites.Release.QUIET_AFTER_REVEAL)
                        .equals(queue.poll(340 * MS, value -> false)),
                "only the latest staged version is written after reveal and quiet frames");
        require(queue.isEmpty(), "superseded version never resurfaces");

        queue.offer("offscreen", "old", true, 500 * MS);
        queue.offer("offscreen", "new", true, 1_500 * MS);
        require(queue.poll(2_999 * MS, value -> false) == null, "timeout is bounded but not early");
        require(new DeferredSnapshotWrites.Dispatch<>("new", DeferredSnapshotWrites.Release.TIMEOUT)
                        .equals(queue.poll(3_000 * MS, value -> false)),
                "timeout writes latest visit even if player never looks and replacement joins the queue");

        queue.offer("a", "a", true, 4_000 * MS);
        queue.offer("b", "b", true, 4_001 * MS);
        queue.offer("c", "c", false, 4_002 * MS);
        require(new DeferredSnapshotWrites.Dispatch<>("c", DeferredSnapshotWrites.Release.IMMEDIATE)
                        .equals(queue.poll(4_002 * MS, value -> false)), "new work can run without unbounded staging");
        require(new DeferredSnapshotWrites.Dispatch<>("b", DeferredSnapshotWrites.Release.TIMEOUT)
                        .equals(queue.poll(7_000 * MS, value -> false)) && queue.isEmpty(),
                "bounded overflow sheds only the oldest waiting work");
    }

    private static void require(boolean pass, String scenario) {
        if (!pass) throw new AssertionError("Deferred portal cache: " + scenario);
    }
}
