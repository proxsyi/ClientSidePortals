package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.pip.PortalPixelPolicy;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToDoubleFunction;

/** Exact convex screen intersections for the development-only, screen-aligned Nether chain. */
final class PipScreenMask {
    private static final double EPSILON = 1e-7;
    private final List<Point> vertices;
    private final PortalPixelPolicy.Mask coverage;

    private record Point(double x, double y) {}

    private PipScreenMask(List<Point> vertices, PortalPixelPolicy.Framebuffer frame) {
        this.vertices = List.copyOf(vertices);
        if (vertices.isEmpty()) {
            coverage = new PortalPixelPolicy.Mask(0, 0, 0, 0, 0);
            return;
        }
        double left = frame.width(), right = 0, top = frame.height(), bottom = 0;
        for (var vertex : vertices) {
            left = Math.min(left, vertex.x);
            right = Math.max(right, vertex.x);
            top = Math.min(top, vertex.y);
            bottom = Math.max(bottom, vertex.y);
        }
        coverage = new PortalPixelPolicy.Mask(left, top, right, bottom,
                Math.min((right - left) * (bottom - top), Math.abs(signedArea(vertices))));
    }

    PortalPixelPolicy.Mask coverage() { return coverage; }

    @Override public boolean equals(Object other) {
        return other instanceof PipScreenMask mask && vertices.equals(mask.vertices);
    }

    @Override public int hashCode() { return vertices.hashCode(); }

    static PipScreenMask project(Matrix4fc clip, List<? extends Vector3fc> quad,
                                 PortalPixelPolicy.Framebuffer frame, PipScreenMask previous) {
        if (quad.size() != 4) return new PipScreenMask(List.of(), frame);
        List<Vector4f> polygon = new ArrayList<>(4);
        for (var vertex : quad) {
            var projected = new Vector4f(vertex, 1).mul(clip);
            if (!projected.isFinite()) return new PipScreenMask(List.of(), frame);
            polygon.add(projected);
        }
        // Match the host's proven camera/near planes. Live OpenGL can report
        // signed depth here; assuming zero-to-one rejects real distant apertures.
        // The render pipeline owns the backend-specific far-depth convention.
        polygon = clip3d(polygon, v -> v.w - EPSILON);
        polygon = clip3d(polygon, v -> v.w + v.x);
        polygon = clip3d(polygon, v -> v.w - v.x);
        polygon = clip3d(polygon, v -> v.w + v.y);
        polygon = clip3d(polygon, v -> v.w - v.y);
        polygon = clip3d(polygon, v -> v.w - v.z);
        List<Point> pixels = new ArrayList<>(polygon.size());
        for (var vertex : polygon) {
            var x = Math.clamp((vertex.x / (double) vertex.w + 1) * .5 * frame.width(), 0, frame.width());
            var y = Math.clamp((1 - vertex.y / (double) vertex.w) * .5 * frame.height(), 0, frame.height());
            pixels.add(new Point(x, y));
        }
        if (previous != null) {
            if (previous.vertices.size() < 3) return new PipScreenMask(List.of(), frame);
            double sign = Math.copySign(1, signedArea(previous.vertices));
            for (int i = 0; i < previous.vertices.size() && !pixels.isEmpty(); i++) {
                var start = previous.vertices.get(i);
                var end = previous.vertices.get((i + 1) % previous.vertices.size());
                pixels = clip2d(pixels, point -> sign * edge(start, end, point));
            }
        }
        return new PipScreenMask(pixels, frame);
    }

    private static double edge(Point a, Point b, Point p) {
        return (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x);
    }

    private static double signedArea(List<Point> vertices) {
        double area = 0;
        for (int i = 0; i < vertices.size(); i++) {
            var a = vertices.get(i);
            var b = vertices.get((i + 1) % vertices.size());
            area += a.x * b.y - b.x * a.y;
        }
        return area * .5;
    }

    private static List<Vector4f> clip3d(List<Vector4f> input, ToDoubleFunction<Vector4f> plane) {
        if (input.isEmpty()) return input;
        var result = new ArrayList<Vector4f>(input.size() + 1);
        Vector4f a = input.getLast();
        double da = plane.applyAsDouble(a);
        for (var b : input) {
            double db = plane.applyAsDouble(b);
            if (da >= 0 != db >= 0) result.add(new Vector4f(a).lerp(b, (float) (da / (da - db))));
            if (db >= 0) result.add(b);
            a = b;
            da = db;
        }
        return result;
    }

    private static List<Point> clip2d(List<Point> input, ToDoubleFunction<Point> plane) {
        if (input.isEmpty()) return input;
        var result = new ArrayList<Point>(input.size() + 1);
        Point a = input.getLast();
        double da = plane.applyAsDouble(a);
        for (var b : input) {
            double db = plane.applyAsDouble(b);
            if (da >= 0 != db >= 0) {
                double t = da / (da - db);
                result.add(new Point(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t));
            }
            if (db >= 0) result.add(b);
            a = b;
            da = db;
        }
        return result;
    }
}
