package com.versyi.clientsideportals.snapshot;

import org.slf4j.LoggerFactory;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.nio.file.Path;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/** Loads the client-only Rust candidate test from the platform resource. */
final class NativeScreenPlanes {
    private static Kernels kernels = load();
    private record Kernels(MethodHandle scalar, MethodHandle batch) {}
    static final int BATCH_CAPACITY = Long.SIZE;
    private static long calls;
    private static long batches;
    private final MemorySegment coefficients;

    private NativeScreenPlanes(MemorySegment coefficients) {
        this.coefficients = coefficients;
    }

    static boolean available() { return kernels != null; }

    static NativeScreenPlanes compile(double... values) {
        if (kernels == null || values.length != 24) return null;
        for (double value : values) if (!Double.isFinite(value)) return null;
        var memory = Arena.ofAuto().allocateFrom(JAVA_DOUBLE, values);
        return new NativeScreenPlanes(memory);
    }

    // Indeterminate tests must retain the candidate, never erase terrain.
    boolean intersects(float x, float y, float z) {
        var kernel = kernels;
        if (kernel == null) return true;
        try {
            int result = (int) kernel.scalar.invokeExact(coefficients, x, y, z);
            if (result != 0 && result != 1) throw new IllegalStateException("Unexpected native culling result");
            calls++;
            return result == 1;
        } catch (Throwable failure) {
            disable(failure);
            return true;
        }
    }

    long visibleMask(MemorySegment points, int offset, int count) {
        var kernel = kernels;
        if (kernel == null) return -1L;
        try {
            long mask = (long) kernel.batch.invokeExact(coefficients, points, offset, count);
            calls += count;
            batches++;
            return mask;
        } catch (Throwable failure) {
            disable(failure);
            return -1L;
        }
    }

    private static void disable(Throwable failure) {
        if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
        kernels = null;
        LoggerFactory.getLogger("client_side_portals").warn("Rust portal visibility stopped; using vanilla portals", failure);
    }

    static long callCount() { return calls; }

    static long batchCount() { return batches; }

    private static Kernels load() {
        String override = System.getProperty("clientSidePortals.nativeGeometry", "");
        try {
            Path file = override.isBlank() ? extractBundledLibrary() : Path.of(override);
            if (!file.isAbsolute() || !Files.isRegularFile(file))
                throw new IOException("Native geometry needs an existing absolute library path");
            var linker = Linker.nativeLinker();
            var library = SymbolLookup.libraryLookup(file, Arena.global());
            var abi = linker.downcallHandle(library.findOrThrow("csp_screen_planes_abi"), FunctionDescriptor.of(JAVA_INT));
            if ((int) abi.invokeExact() != 3) throw new IOException("Unsupported portal geometry ABI");
            var scalar = linker.downcallHandle(library.findOrThrow("csp_screen_planes_accept"),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_FLOAT, JAVA_FLOAT, JAVA_FLOAT),
                    Linker.Option.critical(false));
            // The leaf pins the Java position array only for one bounded block: no copies,
            // allocations, blocking, callbacks, or ownership transfer across the FFM call.
            var batch = linker.downcallHandle(library.findOrThrow("csp_screen_planes_accept_batch"),
                    FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT),
                    Linker.Option.critical(true));
            return new Kernels(scalar, batch);
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            LoggerFactory.getLogger("client_side_portals").warn("Rust portal visibility unavailable; using vanilla portals ({})",
                    failure.toString());
            return null;
        }
    }

    private static Path extractBundledLibrary() throws IOException {
        String arch = switch (System.getProperty("os.arch", "").toLowerCase(Locale.ROOT)) {
            case "aarch64", "arm64" -> "aarch64";
            case "amd64", "x86_64" -> "x86_64";
            default -> throw new IOException("Unsupported CPU architecture");
        };
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String platform = os.startsWith("mac") ? "macos" : os.startsWith("windows") ? "windows"
                : os.startsWith("linux") ? "linux" : "";
        if (platform.isEmpty()) throw new IOException("Unsupported operating system");
        String library = System.mapLibraryName("portal_core");
        String resource = "/native/portal-core/" + platform + "-" + arch + "/" + library;
        try (var bytes = NativeScreenPlanes.class.getResourceAsStream(resource)) {
            if (bytes == null) throw new IOException("Mod archive has no Rust library for " + platform + "-" + arch);
            Path directory = Files.createTempDirectory("csp-geometry-");
            directory.toFile().deleteOnExit();
            Path target = directory.resolve(library);
            target.toFile().deleteOnExit();
            Files.copy(bytes, target, StandardCopyOption.REPLACE_EXISTING);
            return target;
        }
    }
}
