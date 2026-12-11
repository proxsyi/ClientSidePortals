package com.versyi.clientsideportals.transition;

import static com.versyi.clientsideportals.transition.PortalTransitions.EndLoadingPhase.*;

public final class EndLoadingForegroundCheck {
    private EndLoadingForegroundCheck() {}

    public static void verify() {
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
