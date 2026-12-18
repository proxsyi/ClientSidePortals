package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.pip.PortalPixelPolicy;
import org.joml.Matrix4fc;
import org.joml.Vector2d;
import org.joml.Vector3d;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.ToDoubleFunction;

/** Exact screen intersections of disjoint portal tiles; only the native renderer owns the final depth test. */
final class PipScreenMask {
    private static final double EPSILON = 1e-7;
    private static final int FIXTURE_FRAGMENT_WORK_BUDGET = 16_384;
    private final List<List<Point>> polygons;
    private final PortalPixelPolicy.Mask coverage;

    private record Point(double x, double y) {}

    private PipScreenMask(List<List<Point>> polygons, PortalPixelPolicy.Framebuffer frame) {
        this.polygons = List.copyOf(polygons);
        if (polygons.isEmpty()) {
            coverage = new PortalPixelPolicy.Mask(0, 0, 0, 0, 0);
            return;
        }
        double left = frame.width(), right = 0, top = frame.height(), bottom = 0, area = 0;
        for (var polygon : polygons) {
            for (var vertex : polygon) {
                left = Math.min(left, vertex.x);
                right = Math.max(right, vertex.x);
                top = Math.min(top, vertex.y);
                bottom = Math.max(bottom, vertex.y);
            }
            area += Math.abs(signedArea(polygon));
        }
        coverage = new PortalPixelPolicy.Mask(left, top, right, bottom, Math.min((right - left) * (bottom - top), area));
    }

    PortalPixelPolicy.Mask coverage() { return coverage; }

    /** Sample the interior of one genuine non-degenerate clipped fragment. */
    Vector2d interiorSample() {
        for (var polygon : polygons) {
            if (Math.abs(signedArea(polygon)) <= EPSILON) continue;
            var point = new Vector2d();
            for (var vertex : polygon) point.add(vertex.x, vertex.y);
            return point.div(polygon.size());
        }
        return null;
    }

    /** Test the physical pixel center, preserving holes between native aperture tiles. */
    boolean containsPixel(int x, int y) {
        double px = x + 0.5, py = y + 0.5;
        if (px < coverage.left() || px > coverage.right() || py < coverage.top() || py > coverage.bottom())
            return false;
        for (var polygon : polygons) {
            double area = signedArea(polygon);
            if (Math.abs(area) <= EPSILON) continue;
            double sign = Math.copySign(1, area);
            boolean inside = true;
            for (int i = 0; i < polygon.size(); i++) {
                var a = polygon.get(i);
                var b = polygon.get((i + 1) % polygon.size());
                if (sign * ((b.x - a.x) * (py - a.y) - (b.y - a.y) * (px - a.x)) < -EPSILON) {
                    inside = false;
                    break;
                }
            }
            if (inside) return true;
        }
        return false;
    }

    @Override public boolean equals(Object other) {
        return other instanceof PipScreenMask mask && polygons.equals(mask.polygons);
    }

    @Override public int hashCode() { return polygons.hashCode(); }

    /** Bounds for the existing sight ray in the parent's local view, not a root-screen bounding rectangle. */
    ApertureSectionCull.Bounds boundsIn(PipProjectiveWindow window, PortalPixelPolicy.Framebuffer frame) {
        if (!coverage.onScreen()) return null;
        double left = 1, right = -1, bottom = 1, top = -1;
        for (var polygon : polygons)
            for (var pixel : polygon) {
                var ndc = window.back(pixel.x * 2 / frame.width() - 1, 1 - pixel.y * 2 / frame.height());
                if (!ndc.isFinite() || Math.abs(ndc.z) < EPSILON) return null;
                var x = Math.clamp(ndc.x / ndc.z, -1, 1);
                var y = Math.clamp(ndc.y / ndc.z, -1, 1);
                left = Math.min(left, x);
                right = Math.max(right, x);
                bottom = Math.min(bottom, y);
                top = Math.max(top, y);
            }
        return left >= right || bottom >= top ? null
                : new ApertureSectionCull.Bounds((float) left, (float) bottom, (float) right, (float) top);
    }

    static PipScreenMask project(Matrix4fc clip, List<? extends Vector3fc> quad,
                                 PortalPixelPolicy.Framebuffer frame, PipScreenMask previous) {
        return projectTiles(clip, List.of(quad), frame, previous, PipProjectiveWindow.ROOT);
    }

    /**
     * Every tile is clipped in local source space and in root space, then intersected with
     * ancestor fragments. For real End tiles the interiors are disjoint, so areas can be summed.
     * An exceeded experimental work budget is unknown, never an invented visible rectangle.
     */
    static PipScreenMask projectTiles(Matrix4fc clip, List<? extends List<? extends Vector3fc>> quads,
                                      PortalPixelPolicy.Framebuffer frame, PipScreenMask previous,
                                      PipProjectiveWindow window) {
        return projectTiles(clip, quads, frame, previous, window, null);
    }

    /** Optional eye-relative destination exit plane; a straddling aperture is clipped, not dropped. */
    static PipScreenMask projectTiles(Matrix4fc clip, List<? extends List<? extends Vector3fc>> quads,
                                      PortalPixelPolicy.Framebuffer frame, PipScreenMask previous,
                                      PipProjectiveWindow window, Vector4fc exit) {
        var fragments = new ArrayList<List<Point>>();
        int work = 0;
        for (var quad : quads) {
            var projected = projectTile(clip, quad, frame, window, exit);
            if (projected.size() < 3) continue;
            if (previous == null) {
                fragments.add(List.copyOf(projected));
                continue;
            }
            for (var parent : previous.polygons) {
                work += parent.size() * projected.size();
                if (work > FIXTURE_FRAGMENT_WORK_BUDGET) return null;
                var overlap = intersect(projected, parent);
                if (overlap.size() >= 3 && Math.abs(signedArea(overlap)) > EPSILON) fragments.add(List.copyOf(overlap));
            }
        }
        return new PipScreenMask(fragments, frame);
    }

    /** Fixture-requested projection funnel; ordinary rendering remains on the lean overload above. */
    static PipScreenMask projectTiles(Matrix4fc clip, List<? extends List<? extends Vector3fc>> quads,
                                      PortalPixelPolicy.Framebuffer frame, PipScreenMask previous,
                                      PipProjectiveWindow window, Vector4fc exit, Consumer<String> diagnostic) {
        if (diagnostic == null) return projectTiles(clip, quads, frame, previous, window, exit);
        var counts = new int[17];
        var fragments = new ArrayList<List<Point>>();
        var projectedShapes = new ArrayList<List<Point>>();
        int work = 0;
        for (var quad : quads) {
            var projected = projectTileDetailed(clip, quad, frame, window, exit, counts);
            if (projected.size() < 3) continue;
            projectedShapes.add(List.copyOf(projected));
            if (previous == null) {
                fragments.add(List.copyOf(projected));
                counts[15]++;
                continue;
            }
            boolean admitted = false;
            for (var parent : previous.polygons) {
                work += parent.size() * projected.size();
                if (work > FIXTURE_FRAGMENT_WORK_BUDGET) {
                    counts[16]++;
                    diagnostic.accept(projectionSummary(quads.size(), counts) + ";projected-shape="
                            + shapeSummary(projectedShapes) + ";ancestor-shape=" + shapeSummary(previous.polygons));
                    return null;
                }
                var overlap = intersect(projected, parent);
                if (overlap.size() >= 3 && Math.abs(signedArea(overlap)) > EPSILON) {
                    fragments.add(List.copyOf(overlap));
                    admitted = true;
                }
            }
            if (admitted) counts[15]++;
            else counts[14]++;
        }
        diagnostic.accept(projectionSummary(quads.size(), counts) + ";projected-shape="
                + shapeSummary(projectedShapes) + ";ancestor-shape="
                + (previous == null ? "none" : shapeSummary(previous.polygons)));
        return new PipScreenMask(fragments, frame);
    }

    private static String shapeSummary(List<List<Point>> polygons) {
        if (polygons.isEmpty()) return "none";
        var result = new StringBuilder();
        int polygonCount = Math.min(4, polygons.size());
        for (int i = 0; i < polygonCount; i++) {
            if (i > 0) result.append('|');
            result.append('[');
            var polygon = polygons.get(i);
            int pointCount = Math.min(8, polygon.size());
            for (int j = 0; j < pointCount; j++) {
                if (j > 0) result.append(' ');
                var point = polygon.get(j);
                result.append(Math.round(point.x * 10) / 10d).append(',').append(Math.round(point.y * 10) / 10d);
            }
            if (polygon.size() > pointCount) result.append(" …");
            result.append(']');
        }
        if (polygons.size() > polygonCount) result.append("+more");
        return result.toString();
    }

    private static String projectionSummary(int tiles, int[] counts) {
        String[] stages = {"invalid-quad", "exit-plane", "non-finite", "camera-near", "camera-left",
                "camera-right", "camera-bottom", "camera-top", "camera-far", "root-near", "root-left",
                "root-right", "root-bottom", "root-top", "ancestor-mask", "visible", "fragment-budget"};
        var summary = new StringBuilder("projection=tiles:").append(tiles);
        for (int i = 0; i < stages.length; i++) summary.append(';').append(stages[i]).append(':').append(counts[i]);
        return summary.toString();
    }

    private static List<Point> projectTileDetailed(Matrix4fc clip, List<? extends Vector3fc> quad,
            PortalPixelPolicy.Framebuffer frame, PipProjectiveWindow window, Vector4fc exit, int[] counts) {
        if (quad.size() != 4) { counts[0]++; return List.of(); }
        List<Vector4f> local = new ArrayList<>(4);
        for (var vertex : quad) local.add(new Vector4f(vertex, 1));
        if (exit != null) {
            local = clipPolygon(local, v -> v.dot(exit), PipScreenMask::mixClip);
            if (local.size() < 3) { counts[1]++; return List.of(); }
        }
        for (var projected : local) {
            projected.mul(clip);
            if (!projected.isFinite()) { counts[2]++; return List.of(); }
        }
        List<ToDoubleFunction<Vector4f>> cameraPlanes = List.of(
                v -> v.w - EPSILON, v -> v.w + v.x, v -> v.w - v.x,
                v -> v.w + v.y, v -> v.w - v.y, v -> v.w - v.z);
        for (int i = 0; i < cameraPlanes.size(); i++) {
            local = clipPolygon(local, cameraPlanes.get(i), PipScreenMask::mixClip);
            if (local.size() < 3) { counts[3 + i]++; return List.of(); }
        }
        List<Vector3d> root = new ArrayList<>(local.size());
        for (var vertex : local) root.add(window.project(vertex.x, vertex.y, vertex.w));
        List<ToDoubleFunction<Vector3d>> rootPlanes = List.of(
                v -> v.z - EPSILON, v -> v.z + v.x, v -> v.z - v.x,
                v -> v.z + v.y, v -> v.z - v.y);
        for (int i = 0; i < rootPlanes.size(); i++) {
            root = clipPolygon(root, rootPlanes.get(i), PipScreenMask::mixRoot);
            if (root.size() < 3) { counts[9 + i]++; return List.of(); }
        }
        var result = new ArrayList<Point>(root.size());
        for (var vertex : root) {
            double x = Math.clamp((vertex.x / vertex.z + 1) * .5 * frame.width(), 0, frame.width());
            double y = Math.clamp((1 - vertex.y / vertex.z) * .5 * frame.height(), 0, frame.height());
            result.add(new Point(x, y));
        }
        return result;
    }

    private static List<Point> projectTile(Matrix4fc clip, List<? extends Vector3fc> quad,
                                           PortalPixelPolicy.Framebuffer frame, PipProjectiveWindow window, Vector4fc exit) {
        if (quad.size() != 4) return List.of();
        List<Vector4f> local = new ArrayList<>(4);
        for (var vertex : quad) local.add(new Vector4f(vertex, 1));
        if (exit != null) local = clipPolygon(local, v -> v.dot(exit), PipScreenMask::mixClip);
        for (var projected : local) {
            projected.mul(clip);
            if (!projected.isFinite()) return List.of();
        }
        // Match the host's camera/near planes; the renderer owns backend far-depth.
        local = clipPolygon(local, v -> v.w - EPSILON, PipScreenMask::mixClip);
        local = clipPolygon(local, v -> v.w + v.x, PipScreenMask::mixClip);
        local = clipPolygon(local, v -> v.w - v.x, PipScreenMask::mixClip);
        local = clipPolygon(local, v -> v.w + v.y, PipScreenMask::mixClip);
        local = clipPolygon(local, v -> v.w - v.y, PipScreenMask::mixClip);
        local = clipPolygon(local, v -> v.w - v.z, PipScreenMask::mixClip);
        List<Vector3d> root = new ArrayList<>(local.size());
        for (var vertex : local) root.add(window.project(vertex.x, vertex.y, vertex.w));
        root = clipPolygon(root, v -> v.z - EPSILON, PipScreenMask::mixRoot);
        root = clipPolygon(root, v -> v.z + v.x, PipScreenMask::mixRoot);
        root = clipPolygon(root, v -> v.z - v.x, PipScreenMask::mixRoot);
        root = clipPolygon(root, v -> v.z + v.y, PipScreenMask::mixRoot);
        root = clipPolygon(root, v -> v.z - v.y, PipScreenMask::mixRoot);
        var result = new ArrayList<Point>(root.size());
        for (var vertex : root) {
            double x = Math.clamp((vertex.x / vertex.z + 1) * .5 * frame.width(), 0, frame.width());
            double y = Math.clamp((1 - vertex.y / vertex.z) * .5 * frame.height(), 0, frame.height());
            result.add(new Point(x, y));
        }
        return result;
    }

    private static List<Point> intersect(List<Point> pixels, List<Point> parent) {
        double sign = Math.copySign(1, signedArea(parent));
        for (int i = 0; i < parent.size() && !pixels.isEmpty(); i++) {
            var a = parent.get(i);
            var b = parent.get((i + 1) % parent.size());
            pixels = clipPolygon(pixels, p -> sign * ((b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)),
                    (p, q, t) -> new Point(p.x + (q.x - p.x) * t, p.y + (q.y - p.y) * t));
        }
        return pixels;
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

    @FunctionalInterface private interface Mix<P> { P interpolate(P a, P b, double t); }

    private static Vector4f mixClip(Vector4f a, Vector4f b, double t) { return new Vector4f(a).lerp(b, (float) t); }

    private static Vector3d mixRoot(Vector3d a, Vector3d b, double t) { return new Vector3d(a).lerp(b, t); }

    private static <P> List<P> clipPolygon(List<P> input, ToDoubleFunction<P> plane, Mix<P> mix) {
        if (input.isEmpty()) return input;
        var result = new ArrayList<P>(input.size() + 1);
        P a = input.getLast();
        double da = plane.applyAsDouble(a);
        for (var b : input) {
            double db = plane.applyAsDouble(b);
            if ((da >= 0) != (db >= 0)) result.add(mix.interpolate(a, b, da / (da - db)));
            if (db >= 0) result.add(b);
            a = b;
            da = db;
        }
        return result;
    }
}
