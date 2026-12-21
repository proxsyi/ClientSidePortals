package com.versyi.clientsideportals.snapshot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.TimeUnit;

/** Child JVM entry point for the snapshot sidecar-lock check. */
public final class SnapshotFileLockProcessProbe {
    private SnapshotFileLockProcessProbe() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 3) throw new IllegalArgumentException("Expected target, ready signal, and release gate");
        Path target = Path.of(args[0]);
        Path ready = Path.of(args[1]);
        Path release = Path.of(args[2]);
        try (SnapshotFileLock ignored = SnapshotFileLock.acquire(target)) {
            Files.writeString(ready, "locked", StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!Files.exists(release)) {
                if (System.nanoTime() >= deadline) throw new IllegalStateException("Timed out at snapshot-lock gate");
                Thread.sleep(10);
            }
        }
    }
}