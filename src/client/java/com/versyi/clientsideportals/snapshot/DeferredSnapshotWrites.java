package com.versyi.clientsideportals.snapshot;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;

/** Render-thread staging policy. Entries contain captured data, never a live level. */
final class DeferredSnapshotWrites<K, V> {
    private static final long MAX_DEFERRAL_NS = 2_500_000_000L;
    private static final long AFTER_REVEAL_NS = 120_000_000L;
    private static final long QUIET_FRAME_NS = 60_000_000L;
    private static final int QUIET_FRAMES = 3;

    private final int capacity;
    private final Map<K, Waiting<V>> waiting = new LinkedHashMap<>();
    private long lastFrame;
    private int quietFrames;

    DeferredSnapshotWrites(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("Snapshot write capacity must be positive");
        this.capacity = capacity;
    }

    boolean isEmpty() {
        return waiting.isEmpty();
    }

    void offer(K key, V value, boolean defer, long now) {
        if (waiting.isEmpty()) {
            lastFrame = 0;
            quietFrames = 0;
        }
        Waiting<V> superseded = waiting.remove(key);
        if (waiting.size() == capacity) {
            // Keep the latest paths on rapid crossings, preserving all prior verified disk files.
            Iterator<K> keys = waiting.keySet().iterator();
            keys.next();
            keys.remove();
        }
        // A never-ending stream of replacements cannot reset the path's deadline.
        long queuedAt = superseded == null ? now : superseded.queuedAt;
        waiting.put(key, new Waiting<>(value, defer, queuedAt));
    }

    void frame(long now) {
        long delta = now - lastFrame;
        quietFrames = lastFrame != 0 && delta > 0 && delta <= QUIET_FRAME_NS
                ? Math.min(QUIET_FRAMES, quietFrames + 1) : 0;
        lastFrame = now;
    }

    enum Release { IMMEDIATE, QUIET_AFTER_REVEAL, TIMEOUT }
    record Dispatch<V>(V value, Release release) {}

    Dispatch<V> poll(long now, Predicate<V> revealed) {
        Iterator<Waiting<V>> entries = waiting.values().iterator();
        while (entries.hasNext()) {
            Waiting<V> next = entries.next();
            if (next.defer && !next.observedReveal && revealed.test(next.value)) {
                next.observedReveal = true;
                next.revealedAt = now;
            }
            var release = Release.IMMEDIATE;
            if (next.defer) {
                if (next.observedReveal && now - next.revealedAt >= AFTER_REVEAL_NS
                        && quietFrames >= QUIET_FRAMES && now - lastFrame <= QUIET_FRAME_NS) {
                    release = Release.QUIET_AFTER_REVEAL;
                } else if (now - next.queuedAt >= MAX_DEFERRAL_NS) {
                    release = Release.TIMEOUT;
                } else continue;
            }
            entries.remove();
            return new Dispatch<>(next.value, release);
        }
        return null;
    }

    private static final class Waiting<V> {
        final V value;
        final boolean defer;
        final long queuedAt;
        boolean observedReveal;
        long revealedAt;

        Waiting(V value, boolean defer, long queuedAt) {
            this.value = value;
            this.defer = defer;
            this.queuedAt = queuedAt;
        }
    }
}
