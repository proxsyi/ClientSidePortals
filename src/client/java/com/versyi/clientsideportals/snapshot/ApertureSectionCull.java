package com.versyi.clientsideportals.snapshot;

import org.joml.Matrix4f;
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
    private static final float NEAR_CLIP_GUARD = 1.0e-6f;

    private ApertureSectionCull() {}

    static Bounds fromMask(Matrix4fc view, List<? extends Vector3fc> corners) {
        return maskBounds(view, corners, false);
    }

    /**
     * Bounds for an aperture actually rasterized by the reversed-depth
     * host view. Null means the given finite faces are all clipped; an explicit
     * empty list still means the caller requested an unrestricted view.
     */
    static Bounds fromVisibleNetherMask(Matrix4fc view, List<? extends Vector3fc> corners) {
        return fromVisibleMask(view, corners);
    }

    static Bounds fromVisibleMask(Matrix4fc view, List<? extends Vector3fc> corners) {
        return maskBounds(view, corners, true);
    }

    private static Bounds maskBounds(Matrix4fc view, List<? extends Vector3fc> corners, boolean clipNear) {
        if (corners.isEmpty() || clipNear && corners.size() % 4 != 0) return Bounds.FULL;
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
            List<Vector4f> visible = polygon.stream().anyMatch(p -> p.w <= MIN_W)
                    ? clipCameraPlane(polygon) : polygon;
            // W alone admits vertices between the eye and Minecraft's near
            // clip plane. At a grazing angle one such invisible face can
            // inflate the proof to the full viewport. Clip where the GPU
            // does (with a small outward guard), before dividing by W.
            if (clipNear && visible.stream().anyMatch(p -> reversedNearDistance(p) < 0)) {
                visible = clipReversedNearPlane(visible);
            }
            for (var p : visible) {
                float x = p.x / p.w, y = p.y / p.w;
                if (!Float.isFinite(x) || !Float.isFinite(y)) return Bounds.FULL;
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
            }
        }
        if (!Float.isFinite(minX)) return clipNear ? null : Bounds.FULL;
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

    private static float reversedNearDistance(Vector4f p) {
        return p.w - p.z + NEAR_CLIP_GUARD;
    }

    private static List<Vector4f> clipReversedNearPlane(List<Vector4f> polygon) {
        if (polygon.isEmpty()) return polygon;
        var clipped = new ArrayList<Vector4f>(polygon.size() + 2);
        var previous = polygon.getLast();
        float previousDistance = reversedNearDistance(previous);
        for (var next : polygon) {
            float nextDistance = reversedNearDistance(next);
            if ((previousDistance >= 0) != (nextDistance >= 0)) {
                float t = previousDistance / (previousDistance - nextDistance);
                clipped.add(new Vector4f(previous).lerp(next, t));
            }
            if (nextDistance >= 0) clipped.add(next);
            previous = next;
            previousDistance = nextDistance;
        }
        return clipped;
    }

    static boolean inFrontOfExit(Vector4f exit, float x, float y, float z) {
        return compile(new Matrix4f(), Bounds.FULL, exit, true).intersects(x, y, z);
    }

    static Planes compile(Matrix4fc clip, Bounds aperture) {
        return compile(clip, aperture, new Vector4f(0, 0, 0, 1));
    }

    static Planes compile(Matrix4fc clip, Bounds aperture, Vector4f exit) {
        return compile(clip, aperture, exit, false);
    }

    private static Planes compile(Matrix4fc clip, Bounds aperture, Vector4f exit, boolean exitOnly) {
        var w = new Plane(clip.m03(), clip.m13(), clip.m23(), clip.m33());
        var x = new Plane(clip.m00(), clip.m10(), clip.m20(), clip.m30());
        var y = new Plane(clip.m01(), clip.m11(), clip.m21(), clip.m31());
        var empty = new Plane(0, 0, 0, 0);
        var front = exitOnly ? empty : w.scaledDifference(1, new Plane(0, 0, 0, MIN_W), 1).inflate(MODEL_MARGIN);
        var left = exitOnly ? empty : x.scaledDifference(1, w, aperture.left).inflate(MODEL_MARGIN);
        var right = exitOnly ? empty : w.scaledDifference(aperture.right, x, 1).inflate(MODEL_MARGIN);
        var bottom = exitOnly ? empty : y.scaledDifference(1, w, aperture.bottom).inflate(MODEL_MARGIN);
        var top = exitOnly ? empty : w.scaledDifference(aperture.top, y, 1).inflate(MODEL_MARGIN);
        var back = new Plane(exit.x, exit.y, exit.z, exit.w).inflate(MODEL_MARGIN);
        return new Planes(NativeScreenPlanes.compile(
                front.x, front.y, front.z, front.d, left.x, left.y, left.z, left.d,
                right.x, right.y, right.z, right.d, bottom.x, bottom.y, bottom.z, bottom.d,
                top.x, top.y, top.z, top.d, back.x, back.y, back.z, back.d));
    }

    record Planes(NativeScreenPlanes nativePlanes) {
        boolean intersects(float x, float y, float z) {
            return nativePlanes == null || nativePlanes.intersects(x, y, z);
        }
    }

    private record Plane(double x, double y, double z, double d) {
        Plane scaledDifference(double scale, Plane other, double otherScale) {
            return new Plane(x * scale - other.x * otherScale, y * scale - other.y * otherScale,
                    z * scale - other.z * otherScale, d * scale - other.d * otherScale);
        }

        Plane inflate(double margin) {
            return new Plane(x, y, z, d + margin * (Math.abs(x) + Math.abs(y) + Math.abs(z)));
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
