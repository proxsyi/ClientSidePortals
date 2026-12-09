package com.versyi.clientsideportals.snapshot;

/** Tracks the entry side across a physical walk-through, independently of the teleport timer. */
final class ApertureTraversal {
    private static final double DEAD_ZONE = 0.045;
    private static final double REVEAL_START = 0.08;
    private static final double REVEAL_END = 0.72;
    private static final double CLEAR = 1.05;
    private double side;

    void reset() { side = 0; }

    Sample sample(double signedDistance) {
        return sample(signedDistance, true);
    }

    Sample sample(double signedDistance, boolean insideOpening) {
        if (!Double.isFinite(signedDistance)) return new Sample(0, 1);
        // Walking around the frame is not a walk through the opening. Always face
        // the correct side after passing the plane outside its footprint.
        if (!insideOpening && Math.abs(signedDistance) > 1.0e-5) {
            side = Math.copySign(1, signedDistance);
            return new Sample(side, 0);
        }
        if (side == 0) {
            if (Math.abs(signedDistance) < DEAD_ZONE) return new Sample(0, 1);
            side = Math.copySign(1, signedDistance);
        }
        double entry = side;
        double travel = -signedDistance * entry;
        if (travel >= CLEAR) {
            side = Math.copySign(1, signedDistance);
            // This pass still belongs to the departing side; the next approach uses the new side.
            return new Sample(entry, 1);
        }
        double t = Math.clamp((travel - REVEAL_START) / (REVEAL_END - REVEAL_START), 0, 1);
        return new Sample(entry, (float) (t * t * (3 - 2 * t)));
    }

    record Sample(double entrySide, float reveal) {}
}
