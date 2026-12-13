package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;

import java.util.Arrays;
import java.util.Locale;

/** Measures wall-clock time between finished world renders; includes pacing and GPU waits. */
@SuppressWarnings("UnstableApiUsage")
final class FramePacing {
    record Sample(String report, double p95Millis) {}

    private static FramePacing active;
    private static boolean registered;
    private final long[] intervals = new long[80];
    private int count;
    private long last;

    static String measure(ClientGameTestContext context) {
        return measure(context, () -> {});
    }

    static String measure(ClientGameTestContext context, Runnable viewMotion) {
        return measureSample(context, viewMotion).report();
    }

    static Sample measureSample(ClientGameTestContext context) {
        return measureSample(context, () -> {});
    }

    static Sample measureSample(ClientGameTestContext context, Runnable viewMotion) {
        var sample = new FramePacing();
        context.runOnClient(client -> {
            if (!registered) {
                LevelRenderEvents.END_MAIN.register(render -> {
                    if (active != null) active.completed();
                });
                registered = true;
            }
            active = sample;
        });
        try {
            viewMotion.run();
            context.waitFor(client -> sample.count == sample.intervals.length, 200);
            return context.computeOnClient(client -> sample.sample());
        } finally {
            context.runOnClient(client -> active = null);
        }
    }

    private void completed() {
        if (count >= intervals.length) return;
        long now = System.nanoTime();
        if (last != 0) intervals[count++] = now - last;
        last = now;
    }

    private Sample sample() {
        long[] sorted = intervals.clone();
        Arrays.sort(sorted);
        double median = sorted[sorted.length / 2] / 1_000_000.0;
        double p95 = sorted[(int) Math.ceil(sorted.length * 0.95) - 1] / 1_000_000.0;
        double p99 = sorted[(int) Math.ceil(sorted.length * 0.99) - 1] / 1_000_000.0;
        return new Sample(String.format(Locale.ROOT, "%d frame intervals, median %.2f ms, p95 %.2f ms, p99 %.2f ms",
                sorted.length, median, p95, p99), p95);
    }
}
