package com.versyi.clientsideportals.snapshot;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Reproject a short-lived, complete native view over the same aperture while a margin catches up. */
record HeldPortalFrame(Matrix4f clip, Vec3 eye, Vec3 direction, double side, long capturedAt,
                       int width, int height, PortalRasterWindow window) {
    static final long MAX_AGE_NS = 200_000_000L;
    private static final double MAX_DISPLACEMENT_SQ = 0.85 * 0.85;
    private static final double MIN_DIRECTION_DOT = 0.965; // about 15 degrees

    static HeldPortalFrame capture(Matrix4fc clip, Vec3 eye, Vec3 direction, double side, long now,
                                   int width, int height, PortalRasterWindow window) {
        return new HeldPortalFrame(new Matrix4f(clip), eye, direction, side, now, width, height, window);
    }

    Matrix4f projectionFrom(Vec3 currentEye, Vec3 currentDirection, double currentSide, long now,
                            int currentWidth, int currentHeight) {
        if (now < capturedAt || now - capturedAt > MAX_AGE_NS || currentSide != side
                || currentWidth != width || currentHeight != height
                || currentEye.distanceToSqr(eye) > MAX_DISPLACEMENT_SQ
                || currentDirection.dot(direction) < MIN_DIRECTION_DOT) return null;
        Vec3 offset = currentEye.subtract(eye);
        return new Matrix4f(clip).translate((float) offset.x, (float) offset.y, (float) offset.z);
    }

    PortalRasterWindow safeWindow() {
        return window == null ? new PortalRasterWindow(0, 0, width, height) : window;
    }
}
