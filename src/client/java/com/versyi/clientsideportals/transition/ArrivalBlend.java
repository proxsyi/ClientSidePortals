package com.versyi.clientsideportals.transition;

/** Monotonic scene weights sampled only on frames that have a live snapshot render. */
final class ArrivalBlend {
    private static final long DURATION_NS = 200_000_000L;
    private static final long MAX_STEP_NS = 60_000_000L;
    private static final long HARD_CAP_NS = 750_000_000L;

    private long lastFrame;
    private long shownTime;

    int sample(long startedAt, long now) {
        if (now - startedAt >= HARD_CAP_NS) return 0;
        if (lastFrame != 0) shownTime += Math.clamp(now - lastFrame, 0, MAX_STEP_NS);
        lastFrame = now;
        float t = Math.clamp(shownTime / (float) DURATION_NS, 0, 1);
        return Math.round(255 * (1 - t * t * (3 - 2 * t)));
    }
}
