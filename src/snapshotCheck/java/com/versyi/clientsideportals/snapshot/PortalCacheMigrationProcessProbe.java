package com.versyi.clientsideportals.snapshot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.TimeUnit;

/** Child JVM entry point for the concurrent legacy-cache migration check. */
public final class PortalCacheMigrationProcessProbe {
    private PortalCacheMigrationProcessProbe() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 4 || args.length > 5)
            throw new IllegalArgumentException("Expected save, game, ready, gate, and optional mode");
        Path save = Path.of(args[0]);
        Path game = Path.of(args[1]);
        Path ready = Path.of(args[2]);
        Path gate = Path.of(args[3]);
        boolean haltAfterStage = args.length == 5 && "halt-after-stage".equals(args[4]);
        if (args.length == 5 && !haltAfterStage) throw new IllegalArgumentException("Unknown migration probe mode");
        Files.writeString(ready, "ready", StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!Files.exists(gate)) {
            if (System.nanoTime() >= deadline) throw new IllegalStateException("Timed out at migration start gate");
            Thread.sleep(10);
        }
        if (haltAfterStage) {
            PortalCacheScope.localWorldDirectory(game, save, () -> Runtime.getRuntime().halt(73));
            throw new AssertionError("Migration returned instead of halting after stage verification");
        }
        Path directory = PortalCacheScope.localWorldDirectory(game, save);
        System.out.println("CSP_MIGRATION_PROCESS_OK=" + directory.toAbsolutePath().normalize());
    }
}