package com.versyi.clientsideportals.transition;

/** CPU-only strict expiry; repeated extraction cannot renew a GPU bridge. */
final class EndSourceBridgeBudget {
    private static final long MAX_AGE_NS = 100_000_000L;

    private EndSourceBridgeBudget() {}

    static boolean recent(long ageNs) {
        return ageNs >= 0 && ageNs < MAX_AGE_NS;
    }

    static boolean sameExtraction(long queuedEpoch, Object queuedExtractor, long currentEpoch,
                                  Object currentExtractor) {
        return queuedEpoch == currentEpoch && queuedExtractor != null && queuedExtractor == currentExtractor;
    }

    static boolean permits(long renderEpochsSinceSource, long ageSinceCopy) {
        return renderEpochsSinceSource >= 0 && renderEpochsSinceSource < 2 && recent(ageSinceCopy);
    }
}
