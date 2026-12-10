package com.versyi.clientsideportals.snapshot;

import net.fabricmc.loader.api.FabricLoader;

/** Render-thread-only diagnostic, inactive outside the disposable PIP benchmark. */
final class PipPerfCounters {
    static final boolean ON = System.getProperty("clientSidePortals.testPipPerf") != null
            && FabricLoader.getInstance().isDevelopmentEnvironment();
    private static long allocations, allocated, live, peak, terrainPasses, terrainDraws, pipComposites;
    private static double maskPixels;
    private static long lookupReady;

    private PipPerfCounters() {}

    record Sample(long allocations, long allocatedBytes, long liveBytes, long peakBytes,
                  long terrainPasses, long terrainDraws, long pipComposites, double pipMaskPixels) {}

    static void reset() {
        allocations = allocated = terrainPasses = terrainDraws = pipComposites = 0;
        peak = live;
        maskPixels = 0;
        lookupReady = 0;
    }

    // Detached frame attachments are RGBA8 + D32, both single-sample. Excludes driver overhead.
    static long bytes(int width, int height) { return 8L * width * height; }
    static void allocate(int w, int h) {
        allocations++;
        long bytes = bytes(w, h);
        allocated += bytes;
        live += bytes;
        peak = Math.max(live, peak);
    }
    static void free(int w, int h) { live -= bytes(w, h); }
    static void terrain(int draws) { terrainPasses++; terrainDraws += draws; }
    static void composite(double pixels) { pipComposites++; maskPixels += pixels; }
    static void lookup() { if (lookupReady == 0) lookupReady = System.nanoTime(); }
    static long lookupReady() { return lookupReady; }
    static Sample sample() {
        return new Sample(allocations, allocated, live, peak, terrainPasses, terrainDraws, pipComposites, maskPixels);
    }
}
