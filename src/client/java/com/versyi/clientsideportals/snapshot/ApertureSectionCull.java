package com.versyi.clientsideportals.snapshot;

import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;

/** Conservative screen-space section rejection, with extra coverage kept behind the aperture mask. */
final class ApertureSectionCull {
    private static final float NDC_EDGE = 1.2f;
    private static final float MODEL_MARGIN = 0.75f;
    private static final float MIN_W = 1.0e-4f;

    private ApertureSectionCull() {}

    static Bounds fromMask(Matrix4fc view, List<? extends Vector3fc> corners) {
        if (corners.isEmpty()) return Bounds.FULL;
        float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        // Every four corners are one independent aperture quad. Clip a quad
        // touching the camera plane before dividing by W instead of replacing
        // the whole aperture with an unbounded frustum.
        for (int i = 0; i < corners.size(); i += 4) {
            var polygon = new ArrayList<Vector4f>(4);
            for (int j = i; j < Math.min(i + 4, corners.size()); j++) {
                var v = corners.get(j);
                var p = new Vector4f(v.x(), v.y(), v.z(), 1f).mul(view);
                if (!p.isFinite()) return Bounds.FULL;
                polygon.add(p);
            }
            boolean needsClip = polygon.stream().anyMatch(p -> p.w <= MIN_W);
            var visible = needsClip ? clipCameraPlane(polygon) : polygon;
            for (var p : visible) {
                float x = p.x / p.w, y = p.y / p.w;
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
            }
        }
        if (!Float.isFinite(minX)) return Bounds.FULL;
        return new Bounds(Math.clamp(minX - 0.025f, -NDC_EDGE, NDC_EDGE),
                Math.clamp(minY - 0.025f, -NDC_EDGE, NDC_EDGE),
                Math.clamp(maxX + 0.025f, -NDC_EDGE, NDC_EDGE),
                Math.clamp(maxY + 0.025f, -NDC_EDGE, NDC_EDGE));
    }

    private static List<Vector4f> clipCameraPlane(List<Vector4f> polygon) {
        var clipped = new ArrayList<Vector4f>(polygon.size() + 2);
        var previous = polygon.getLast();
        for (var next : polygon) {
            boolean previousFront = previous.w >= MIN_W;
            boolean nextFront = next.w >= MIN_W;
            if (previousFront != nextFront) {
                var intersection = new Vector4f(previous).lerp(next, (MIN_W - previous.w) / (next.w - previous.w));
                intersection.w = MIN_W;
                clipped.add(intersection);
            }
            if (nextFront) clipped.add(next);
            previous = next;
        }
        return clipped;
    }

    static boolean inFrontOfExit(Vector4f exit, float x, float y, float z) {
        return !new Plane(exit.x, exit.y, exit.z, exit.w).inflate(MODEL_MARGIN).outside(x, y, z);
    }

    static Planes compile(Matrix4fc clip, Bounds aperture) {
        var w = new Plane(clip.m03(), clip.m13(), clip.m23(), clip.m33());
        var x = new Plane(clip.m00(), clip.m10(), clip.m20(), clip.m30());
        var y = new Plane(clip.m01(), clip.m11(), clip.m21(), clip.m31());
        var front = w.scaledDifference(1, new Plane(0, 0, 0, MIN_W), 1).inflate(MODEL_MARGIN);
        var left = x.scaledDifference(1, w, aperture.left).inflate(MODEL_MARGIN);
        var right = w.scaledDifference(aperture.right, x, 1).inflate(MODEL_MARGIN);
        var bottom = y.scaledDifference(1, w, aperture.bottom).inflate(MODEL_MARGIN);
        var top = w.scaledDifference(aperture.top, y, 1).inflate(MODEL_MARGIN);
        var nativePlanes = NativeScreenPlanes.available() ? NativeScreenPlanes.compile(
                front.x, front.y, front.z, front.d, left.x, left.y, left.z, left.d,
                right.x, right.y, right.z, right.d, bottom.x, bottom.y, bottom.z, bottom.d,
                top.x, top.y, top.z, top.d) : null;
        return new Planes(front, left, right, bottom, top, nativePlanes);
    }

    record Planes(Plane front, Plane left, Plane right, Plane bottom, Plane top, NativeScreenPlanes nativePlanes) {
        boolean intersects(float x, float y, float z) {
            if (nativePlanes != null) {
                var accepted = nativePlanes.intersects(x, y, z);
                if (accepted != null) return accepted;
            }
            return javaIntersects(x, y, z);
        }

        boolean javaIntersects(float x, float y, float z) {
            return !front.outside(x, y, z) && !left.outside(x, y, z) && !right.outside(x, y, z)
                    && !bottom.outside(x, y, z) && !top.outside(x, y, z);
        }
    }

    /** A plane's greatest dot product is attained at one AABB support corner. */
    private record Plane(double x, double y, double z, double d) {
        Plane scaledDifference(double scale, Plane other, double otherScale) {
            return new Plane(x * scale - other.x * otherScale, y * scale - other.y * otherScale,
                    z * scale - other.z * otherScale, d * scale - other.d * otherScale);
        }

        Plane inflate(double margin) {
            return new Plane(x, y, z, d + margin * (Math.abs(x) + Math.abs(y) + Math.abs(z)));
        }

        boolean outside(float minX, float minY, float minZ) {
            double a = x * (x >= 0 ? minX + 16.0 : minX);
            double b = y * (y >= 0 ? minY + 16.0 : minY);
            double c = z * (z >= 0 ? minZ + 16.0 : minZ);
            double max = a + b + c + d;
            // Keep boundary cells under float clipping roundoff; never discard a nonfinite one.
            double tolerance = 1e-5 + (Math.abs(a) + Math.abs(b) + Math.abs(c) + Math.abs(d)) * 1e-6;
            return max < -tolerance;
        }
    }

    record Bounds(float left, float bottom, float right, float top) {
        Bounds expand(float extra) {
            // Draw bounds stay viewport-clamped, but look-ahead may warm past
            // that edge, especially where a near aperture fills the whole view.
            return new Bounds(left - extra, bottom - extra, right + extra, top + extra);
        }

        private static final Bounds FULL = new Bounds(-1.2f, -1.2f, 1.2f, 1.2f);
    }
}
