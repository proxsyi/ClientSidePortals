package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

/** Tracks the entry side across a physical walk-through, independently of the teleport timer. */
final class ApertureTraversal {
    private static final double DEAD_ZONE = 0.045;
    private static final double REVEAL_START = 0.08;
    private static final double REVEAL_END = 0.72;
    private static final double CLEAR = 1.05;
    private double side;
    private ViewPoint previous;
    private boolean crossedOpening;

    void reset() {
        side = 0;
        previous = null;
        crossedOpening = false;
    }

    Sample sample(PortalOpening opening, Vec3 camera, double signedDistance) {
        var corner = opening.corner();
        double across = opening.axis() == Direction.Axis.X ? camera.x - corner.getX() : camera.z - corner.getZ();
        var next = new ViewPoint(across, camera.y - corner.getY(), signedDistance);
        if (!Double.isFinite(next.across) || !Double.isFinite(next.height) || !Double.isFinite(next.signed)) {
            reset();
            return new Sample(0, 1);
        }
        if (previous != null && Math.signum(previous.signed) != Math.signum(next.signed)) {
            // Check where the path crosses the plane, even if the latest pose
            // has already moved laterally beyond the aperture after a jump.
            double t = previous.signed / (previous.signed - next.signed);
            var intersection = new ViewPoint(Math.fma(next.across - previous.across, t, previous.across),
                    Math.fma(next.height - previous.height, t, previous.height), 0);
            crossedOpening = intersection.inside(opening);
            if (!crossedOpening && signedDistance != 0) {
                // A genuine bypass around or above the frame initializes the
                // new side immediately, including in the near-zero sign guard.
                side = Math.copySign(1, signedDistance);
            }
        }
        previous = next;
        var sample = sample(signedDistance, next.inside(opening) || crossedOpening);
        double travel = -signedDistance * sample.entrySide();
        if (travel >= CLEAR || travel < -DEAD_ZONE) crossedOpening = false;
        return sample;
    }

    private record ViewPoint(double across, double height, double signed) {
        boolean inside(PortalOpening opening) {
            return across >= 0 && across <= opening.width() && height >= 0 && height <= opening.height();
        }
    }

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
