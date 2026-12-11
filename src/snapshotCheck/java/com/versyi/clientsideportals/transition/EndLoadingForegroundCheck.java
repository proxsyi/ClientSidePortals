package com.versyi.clientsideportals.transition;

import static com.versyi.clientsideportals.transition.PortalTransitions.EndLoadingPhase.*;

public final class EndLoadingForegroundCheck {
    private EndLoadingForegroundCheck() {}

    public static void verify() {
        var gui = new Object();
        if (!EndSourceBridgeBudget.permits(0, 0) || !EndSourceBridgeBudget.permits(1, 99_999_999)
                || EndSourceBridgeBudget.permits(2, 1) || EndSourceBridgeBudget.permits(-1, 1)
                || EndSourceBridgeBudget.permits(0, -1) || EndSourceBridgeBudget.permits(1, 100_000_000)
                || EndSourceBridgeBudget.recent(100_000_000))
            throw new AssertionError("source continuity exceeded its two-frame or real-time budget");
        if (!EndSourceBridgeBudget.sameExtraction(17, gui, 17, gui)
                || EndSourceBridgeBudget.sameExtraction(17, gui, 18, gui)
                || EndSourceBridgeBudget.sameExtraction(17, gui, 17, new Object())
                || EndSourceBridgeBudget.sameExtraction(17, null, 17, null))
            throw new AssertionError("source continuity tried to replace a foreground it did not cover");
        check(false, false, false, false, NO_MATCHING_HOLD);
        check(false, false, true, true, NO_MATCHING_HOLD);
        check(true, true, true, true, NO_MATCHING_HOLD);
        check(true, false, false, true, AWAITING_POSE);
        check(true, false, false, false, AWAITING_POSE);
        check(true, false, true, false, AWAITING_FRAME);
        check(true, false, true, true, COVERED);
    }

    private static void check(boolean match, boolean rejected, boolean confirmed, boolean submitted,
                              PortalTransitions.EndLoadingPhase expected) {
        var phase = PortalTransitions.classifyEndLoading(match, rejected, confirmed, submitted);
        if (phase != expected) throw new AssertionError("End loading foreground phase: " + phase + " != " + expected);
    }
}
