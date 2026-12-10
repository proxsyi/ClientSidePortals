package com.versyi.clientsideportals.snapshot;

import java.util.Arrays;
import java.util.Locale;

/** Opt-in CPU instrumentation. It never blocks the renderer or waits for the GPU. */
final class PreviewTiming {
    private static final int WINDOW = 256;
    private static final PreviewTiming TIMER = new PreviewTiming();
    private final Samples draw = new Samples();
    private final Samples decoratedDraw = new Samples();
    private final Samples compile = new Samples();
    private final Samples effect = new Samples();
    private final Samples terrain = new Samples();
    private final Samples decor = new Samples();
    private final Samples submit = new Samples();
    private boolean enabled;

    private PreviewTiming() {}

    static long start() {
        return TIMER.enabled ? System.nanoTime() : 0;
    }

    static void draw(long start, boolean decorated) { (decorated ? TIMER.decoratedDraw : TIMER.draw).add(start); }
    static void section(long start) { TIMER.compile.add(start); }
    // Publish CPU-worker durations here on the client thread, like other samples.
    static void sectionDuration(long elapsed) { if (TIMER.enabled) TIMER.compile.addDuration(elapsed); }
    static void effect(long start) { TIMER.effect.add(start); }
    static void terrain(long start) { TIMER.terrain.add(start); }
    static void decor(long start) { TIMER.decor.add(start); }
    static void submit(long start) { TIMER.submit.add(start); }

    static String startOrRead() { return startOrRead(false); }

    static String startOrRead(boolean includeTail) {
        if (!TIMER.enabled) {
            TIMER.draw.clear();
            TIMER.decoratedDraw.clear();
            TIMER.compile.clear();
            TIMER.effect.clear();
            TIMER.terrain.clear();
            TIMER.decor.clear();
            TIMER.submit.clear();
            TIMER.enabled = true;
            return "Collecting portal CPU timings. Run the command again to read and stop.";
        }
        TIMER.enabled = false;
        return "Portal CPU only — plain draw " + TIMER.draw.report(includeTail) + ", draw with overlay " + TIMER.decoratedDraw.report(includeTail)
                + ", section " + TIMER.compile.report(includeTail) + ", overlay recording " + TIMER.effect.report(includeTail)
                + ", terrain recording " + TIMER.terrain.report(includeTail) + ", decoration recording " + TIMER.decor.report(includeTail)
                + ", encoder submit " + TIMER.submit.report(includeTail);
    }

    private static final class Samples {
        private final long[] values = new long[WINDOW];
        private long written;

        void add(long start) {
            if (start == 0) return;
            addDuration(System.nanoTime() - start);
        }

        void addDuration(long elapsed) {
            values[(int) (written++ % WINDOW)] = elapsed;
        }

        void clear() { written = 0; }

        String report(boolean includeTail) {
            int count = (int) Math.min(written, WINDOW);
            if (count == 0) return "no samples";
            long[] sorted = Arrays.copyOf(values, count);
            Arrays.sort(sorted);
            long p95 = sorted[Math.max(0, (int) Math.ceil(count * 0.95) - 1)];
            var p95Report = String.format(Locale.ROOT, "%d samples, p95 %.2f ms", count, p95 / 1_000_000.0);
            if (!includeTail) return p95Report;
            long p99 = sorted[(int) Math.ceil(count * 0.99) - 1];
            return p95Report + String.format(Locale.ROOT, ", p99 %.2f ms", p99 / 1_000_000.0);
        }
    }
}
