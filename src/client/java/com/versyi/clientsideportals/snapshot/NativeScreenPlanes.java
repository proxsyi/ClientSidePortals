package com.versyi.clientsideportals.snapshot;

import org.slf4j.LoggerFactory;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;

/** Explicit local development adapter. The Java geometry remains the portable fallback. */
final class NativeScreenPlanes {
    private static MethodHandle accept = load();
    private static long calls;
    private final MemorySegment coefficients;

    private NativeScreenPlanes(MemorySegment coefficients) {
        this.coefficients = coefficients;
    }

    static boolean available() { return accept != null; }

    static NativeScreenPlanes compile(double... values) {
        if (accept == null || values.length != 20) return null;
        for (double value : values) if (!Double.isFinite(value)) return null;
        var memory = Arena.ofAuto().allocateFrom(JAVA_DOUBLE, values);
        return new NativeScreenPlanes(memory);
    }

    // A null decision means the caller must use the portable Java path.
    Boolean intersects(float x, float y, float z) {
        var nativeAccept = accept;
        if (nativeAccept == null) return null;
        try {
            int result = (int) nativeAccept.invokeExact(coefficients, x, y, z);
            if (result != 0 && result != 1) throw new IllegalStateException("Unexpected native culling result");
            calls++;
            return result == 1;
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            accept = null;
            LoggerFactory.getLogger("client_side_portals").warn("Falling back to Java portal geometry", failure);
            return null;
        }
    }

    static long callCount() { return calls; }

    private static MethodHandle load() {
        String path = System.getProperty("clientSidePortals.nativeGeometry", "");
        if (path.isBlank()) return null;
        try {
            Path file = Path.of(path);
            if (!file.isAbsolute() || !Files.isRegularFile(file))
                throw new IllegalArgumentException("Native geometry needs an existing absolute library path");
            var linker = Linker.nativeLinker();
            var library = SymbolLookup.libraryLookup(file, Arena.global());
            var abi = linker.downcallHandle(library.findOrThrow("csp_screen_planes_abi"), FunctionDescriptor.of(JAVA_INT));
            if ((int) abi.invokeExact() != 1) throw new IllegalStateException("Unsupported portal geometry ABI");
            return linker.downcallHandle(library.findOrThrow("csp_screen_planes_accept"),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_FLOAT, JAVA_FLOAT, JAVA_FLOAT));
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            LoggerFactory.getLogger("client_side_portals").warn("Native portal geometry unavailable; using Java", failure);
            return null;
        }
    }
}
