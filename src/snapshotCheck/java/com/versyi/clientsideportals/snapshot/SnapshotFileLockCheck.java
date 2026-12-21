package com.versyi.clientsideportals.snapshot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** Verifies snapshot sidecar-lock exclusion across independent JVMs. */
final class SnapshotFileLockCheck {
    private SnapshotFileLockCheck() {}

    static void verify() throws Exception {
        Path directory = Files.createTempDirectory("csp-snapshot-file-lock-check-");
        try {
            verifyAcrossProcesses(directory);
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(path);
            }
        }
    }

    private static void verifyAcrossProcesses(Path directory) throws Exception {
        Path scope = directory.resolve("process-lock");
        Files.createDirectories(scope);
        Path target = scope.resolve("snapshot.nbt");
        Files.createFile(target);
        Path lockPath = target.resolveSibling(target.getFileName().toString() + ".lock");
        Path ready = scope.resolve("worker.ready");
        Path release = scope.resolve("worker.release");
        Process worker = null;
        try {
            String javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            worker = new ProcessBuilder(javaExecutable, "-cp", System.getProperty("java.class.path"),
                    SnapshotFileLockProcessProbe.class.getName(), target.toString(), ready.toString(), release.toString())
                    .redirectErrorStream(true).start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (!Files.exists(ready)) {
                if (!worker.isAlive()) {
                    String output = new String(worker.getInputStream().readAllBytes(),
                            java.nio.charset.StandardCharsets.UTF_8);
                    throw new AssertionError("Snapshot lock worker exited before acquiring its lock: " + output);
                }
                if (System.nanoTime() >= deadline)
                    throw new AssertionError("Snapshot lock worker did not acquire its lock");
                Thread.sleep(10);
            }
            try (var channel = java.nio.channels.FileChannel.open(lockPath, java.nio.file.StandardOpenOption.WRITE)) {
                require(channel.tryLock() == null,
                        "a second JVM cannot acquire the snapshot lock while its writer holds it");
            }
            Files.createFile(release);
            require(worker.waitFor(5, TimeUnit.SECONDS), "snapshot lock worker exits after release");
            String output = new String(worker.getInputStream().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            require(worker.exitValue() == 0, "snapshot lock worker succeeds: " + output);
            try (var channel = java.nio.channels.FileChannel.open(lockPath, java.nio.file.StandardOpenOption.WRITE)) {
                var lock = channel.tryLock();
                require(lock != null, "the snapshot lock becomes available after the writer exits");
                lock.release();
            }
        } finally {
            if (worker != null && worker.isAlive()) worker.destroyForcibly();
            Files.deleteIfExists(release);
        }
    }

    private static void require(boolean pass, String message) {
        if (!pass) throw new AssertionError("Snapshot file lock: " + message);
    }
}
