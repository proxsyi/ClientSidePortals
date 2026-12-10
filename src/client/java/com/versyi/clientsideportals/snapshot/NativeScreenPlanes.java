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

/** Loads the client-only Rust candidate test from the platform resource. */
final class NativeScreenPlanes {
    private static MethodHandle accept = load();
    private static long calls;
    private final MemorySegment coefficients;

    private NativeScreenPlanes(MemorySegment coefficients) {
        this.coefficients = coefficients;
    }

    static boolean available() { return accept != null; }

    static NativeScreenPlanes compile(double... values) {
        if (accept == null || values.length != 24) return null;
        for (double value : values) if (!Double.isFinite(value)) return null;
        var memory = Arena.ofAuto().allocateFrom(JAVA_DOUBLE, values);
        return new NativeScreenPlanes(memory);
    }

    // Indeterminate tests must retain the candidate, never erase terrain.
    boolean intersects(float x, float y, float z) {
        var nativeAccept = accept;
        if (nativeAccept == null) return true;
        try {
            int result = (int) nativeAccept.invokeExact(coefficients, x, y, z);
            if (result != 0 && result != 1) throw new IllegalStateException("Unexpected native culling result");
            calls++;
            return result == 1;
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            accept = null;
            LoggerFactory.getLogger("client_side_portals").warn("Rust portal visibility stopped; using vanilla portals", failure);
            return true;
        }
    }

    static long callCount() { return calls; }

    private static MethodHandle load() {
        String override = System.getProperty("clientSidePortals.nativeGeometry", "");
        try {
            Path file = override.isBlank() ? extractBundledLibrary() : Path.of(override);
            if (!file.isAbsolute() || !Files.isRegularFile(file))
                throw new IOException("Native geometry needs an existing absolute library path");
            var linker = Linker.nativeLinker();
            var library = SymbolLookup.libraryLookup(file, Arena.global());
            var abi = linker.downcallHandle(library.findOrThrow("csp_screen_planes_abi"), FunctionDescriptor.of(JAVA_INT));
            if ((int) abi.invokeExact() != 2) throw new IOException("Unsupported portal geometry ABI");
            return linker.downcallHandle(library.findOrThrow("csp_screen_planes_accept"),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_FLOAT, JAVA_FLOAT, JAVA_FLOAT),
                    // A fixed six-plane leaf call, no allocation, blocking, or callbacks.
                    Linker.Option.critical(false));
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
