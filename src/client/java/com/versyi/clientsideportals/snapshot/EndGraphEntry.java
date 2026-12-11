package com.versyi.clientsideportals.snapshot;

import java.util.Objects;

/** One borrowed publication descriptor, not an owner or an alternative renderer. */
final class EndGraphEntry<I, T> {
    private static final long MAX_FRAMES = 2;
    private static final long MAX_NANOS = 150_000_000L;
    private record Pending<I, T>(I identity, T submitted, long frame, long time) {}
    private Pending<I, T> pending;

    boolean pending() { return pending != null; }
    void clear() { pending = null; }

    void reserve(I identity, T submitted, long submittedFrame, long submittedTime,
                 boolean exactContact, long frame, long time) {
        clear();
        if (identity != null && submitted != null && exactContact && fresh(submittedFrame, submittedTime, frame, time))
            pending = new Pending<>(identity, submitted, submittedFrame, submittedTime);
    }

    void validate(I identity, boolean exactContact, long frame, long time) {
        if (pending != null && (!exactContact || !Objects.equals(pending.identity, identity)
                || !fresh(pending.frame, pending.time, frame, time))) clear();
    }

    T take(I identity, boolean exactContact, long frame, long time) {
        validate(identity, exactContact, frame, time);
        var value = pending;
        clear();
        return value == null ? null : value.submitted;
    }

    static boolean fresh(long submittedFrame, long submittedTime, long frame, long time) {
        long frames = frame - submittedFrame, nanos = time - submittedTime;
        return frames >= 0 && frames <= MAX_FRAMES && nanos >= 0 && nanos <= MAX_NANOS;
    }
}
