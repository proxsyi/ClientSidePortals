package com.versyi.clientsideportals.snapshot;

import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.joml.Vector4f;

import java.util.List;

/** Conservative screen-space section rejection, with extra coverage kept behind the aperture mask. */
final class ApertureSectionCull {
    private static final float LOOK_AHEAD = 0.18f;
    private static final float MIN_W = 1.0e-4f;

    private ApertureSectionCull() {}

    static Bounds fromMask(Matrix4fc view, List<? extends Vector3fc> corners) {
        if (corners.isEmpty()) return Bounds.FULL;
        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        var p = new Vector4f();
        for (var v : corners) {
            p.set(v.x(), v.y(), v.z(), 1.0f).mul(view);
            if (p.w <= MIN_W || !p.isFinite()) return Bounds.FULL;
            float x = p.x / p.w, y = p.y / p.w;
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
        }
        return new Bounds(Math.max(-1.2f, minX - LOOK_AHEAD), Math.max(-1.2f, minY - LOOK_AHEAD),
                Math.min(1.2f, maxX + LOOK_AHEAD), Math.min(1.2f, maxY + LOOK_AHEAD));
    }

    static boolean intersects(Matrix4fc clip, Bounds aperture, float x, float y, float z) {
        int allOutside = 0b1_1111;
        var p = new Vector4f();
        for (int corner = 0; corner < 8; corner++) {
            p.set(x + ((corner & 1) == 0 ? 0 : 16), y + ((corner & 2) == 0 ? 0 : 16),
                    z + ((corner & 4) == 0 ? 0 : 16), 1).mul(clip);
            if (!p.isFinite()) return true;
            int outside = p.w <= MIN_W ? 16 : 0;
            if (p.x < aperture.left * p.w) outside |= 1;
            if (p.x > aperture.right * p.w) outside |= 2;
            if (p.y < aperture.bottom * p.w) outside |= 4;
            if (p.y > aperture.top * p.w) outside |= 8;
            allOutside &= outside;
            if (allOutside == 0) return true;
        }
        return false;
    }

    record Bounds(float left, float bottom, float right, float top) {
        private static final Bounds FULL = new Bounds(-1.2f, -1.2f, 1.2f, 1.2f);
    }
}
