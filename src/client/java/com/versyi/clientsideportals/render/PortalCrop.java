package com.versyi.clientsideportals.render;

import org.joml.Matrix4d;
import org.joml.Matrix4dc;

/** Pure crop coordinates; never authorizes a draw, a route or a target allocation. */
public final class PortalCrop {
    private PortalCrop() {}

    public enum Status { CLOSED, FULL_VIEW, CROPPED }
    public enum VOrigin { TOP, BOTTOM }

    public record Extent(int width, int height) {
        public Extent {
            if (width < 1 || height < 1) throw new IllegalArgumentException("Expected nonempty extent");
        }
        public long bytes() { return Math.multiplyExact(8L, (long) width * height); }
    }

    /** Origin is upper-left, bounds enclose pixel cells, extent is local to this scene. */
    public record Rect(int x, int y, Extent extent) {}

    public record Uv(double u, double v) {}

    /**
     * Exact 1:1 reference texel lattice in OpenGL's bottom-origin framebuffer coordinates.
     * Every crop retains the reference raster's density, including previously reduced deep views.
     */
    public record ScreenTexels(Extent parentReference, int parentX, int parentY,
                               Extent sourceReference, int sourceX, int sourceY) {
        public int sourceX(int localX) { return nearest(localX + parentX, parentReference.width, sourceReference.width) - sourceX; }
        public int sourceY(int localY) { return nearest(localY + parentY, parentReference.height, sourceReference.height) - sourceY; }
        private static int nearest(int position, int output, int input) {
            return (int) (((2L * position + 1) * input) / (2L * output));
        }
    }

    public static ScreenTexels screenTexels(Extent parentRaster, Plan parent, Extent sourceRaster, Plan source) {
        var p = parent == null ? new Rect(0, 0, parentRaster) : parent.source;
        var pr = parent == null ? parentRaster : parent.reference;
        var s = source == null ? new Rect(0, 0, sourceRaster) : source.source;
        var sr = source == null ? sourceRaster : source.reference;
        if (!parentRaster.equals(p.extent) || !sourceRaster.equals(s.extent))
            throw new IllegalArgumentException("Exact matching requires native reference density after crop");
        // The bounded shader multiplies dimensions in a signed int (2 * N²).
        if (Math.max(Math.max(pr.width, pr.height), Math.max(sr.width, sr.height)) > 16384)
            throw new IllegalArgumentException("Reference texture exceeds the exact GPU integer range");
        return new ScreenTexels(pr, p.x, pr.height - p.y - p.extent.height,
                sr, s.x, sr.height - s.y - s.extent.height);
    }

    /** Local host framebuffer fragment coordinate -> cropped child UV, in backend bottom origin. */
    public record ScreenSampling(double scaleX, double scaleY, double offsetX, double offsetY) {
        public Uv at(double x, double y) { return new Uv(x * scaleX + offsetX, y * scaleY + offsetY); }
    }

    public static ScreenSampling screenSampling(Extent parentRaster, Plan parent, Plan source) {
        var p = parent == null ? new Rect(0, 0, parentRaster) : parent.source;
        var pr = parent == null ? parentRaster : parent.reference;
        if (parent != null && !parentRaster.equals(parent.raster))
            throw new IllegalArgumentException("Parent raster does not match its crop");
        var sr = source == null ? new Extent(1, 1) : source.reference;
        var s = source == null ? new Rect(0, 0, sr) : source.source;
        double px = (double) p.extent.width / pr.width;
        double py = (double) p.extent.height / pr.height;
        double ox = (double) p.x / pr.width;
        double oy = (double) (pr.height - p.y - p.extent.height) / pr.height;
        int sx = s.x, sy = sr.height - s.y - s.extent.height;
        return new ScreenSampling(
                px * sr.width / s.extent.width / parentRaster.width,
                py * sr.height / s.extent.height / parentRaster.height,
                (ox * sr.width - sx) / s.extent.width,
                (oy * sr.height - sy) / s.extent.height);
    }

    /** Bounds in a local source raster, not a projected ancestor/root bounding box. */
    public record Bounds(double left, double top, double right, double bottom) {
        boolean finite() { return Double.isFinite(left) && Double.isFinite(top)
                && Double.isFinite(right) && Double.isFinite(bottom); }
    }

    /**
     * Evidence comes from the renderer adapting the existing native path, not the crop math:
     * exact conservative bounds, sampling footprint, and a projection which preserves depth.
     * If any is unknown, caller keeps the unchanged full-view path.
     */
    public record Evidence(boolean exactBounds, boolean knownSamplerFootprint, boolean supportedProjection) {
        boolean usable() { return exactBounds && knownSamplerFootprint && supportedProjection; }
    }

    public record Decision(Status status, Plan plan) {}

    /** The crop does not change the aperture mask, depth buffer, depth test or parent clip. */
    public static final class Plan {
        private final Extent reference;
        private final Rect source;
        private final Extent raster;

        private Plan(Extent reference, Rect source, Extent raster) {
            this.reference = reference;
            this.source = source;
            this.raster = raster;
        }

        public Extent reference() { return reference; }
        public Rect source() { return source; }
        public Extent raster() { return raster; }

        @Override public boolean equals(Object other) {
            return other instanceof Plan plan && reference.equals(plan.reference) && source.equals(plan.source)
                    && raster.equals(plan.raster);
        }

        @Override public int hashCode() { return java.util.Objects.hash(reference, source, raster); }

        /**
         * Left-multiply just x/y in clip space. w/z are untouched, including perspective
         * interpolation and native z/w. Do not use this matrix when drawing the parent aperture.
         */
        public Matrix4d projection(Matrix4dc sourceProjection) {
            double sx = (double) reference.width / source.extent.width;
            double sy = (double) reference.height / source.extent.height;
            double tx = (reference.width - 2.0 * source.x) / source.extent.width - 1.0;
            double ty = 1.0 - (reference.height - 2.0 * source.y) / source.extent.height;
            return new Matrix4d().m00(sx).m11(sy).m30(tx).m31(ty).mul(sourceProjection);
        }

        /** Map the existing source reference pixels sampled by the parent, at pixel centers. */
        public Uv samplePixel(double x, double y, VOrigin origin) {
            double u = (x - source.x) / source.extent.width;
            double v = (y - source.y) / source.extent.height;
            return new Uv(u, origin == VOrigin.BOTTOM ? 1.0 - v : v);
        }

        /**
         * Affine remap after the existing stable/projective source UV transform. This may
         * alternatively remap stable per-vertex UV before perspective interpolation.
         */
        public Uv sampleStable(double u, double v, VOrigin origin) {
            return samplePixel(u * reference.width, (origin == VOrigin.BOTTOM ? 1.0 - v : v) * reference.height, origin);
        }
    }

    /**
     * guardPixels covers proven sampler footprints and raster rounding. Exact no-area is
     * CLOSED, while malformed/unknown evidence is FULL_VIEW, never "hide the portal".
     * Density scaling is forbidden at depths 1 and 2; beyond that the existing caller
     * may supply a previously selected cap per dimension (no rounding up past the crop).
     */
    public static Decision plan(Extent reference, Bounds bounds, Evidence evidence, int guardPixels,
                                int depth, Extent depthCap) {
        if (depth < 1 || guardPixels < 0 || guardPixels > 64) throw new IllegalArgumentException("Invalid crop policy");
        var full = new Plan(reference, new Rect(0, 0, reference), reference);
        if (!evidence.usable() || bounds == null || !bounds.finite()
                || bounds.right < bounds.left || bounds.bottom < bounds.top)
            return new Decision(Status.FULL_VIEW, full);
        double left = Math.clamp(bounds.left, 0, reference.width);
        double top = Math.clamp(bounds.top, 0, reference.height);
        double right = Math.clamp(bounds.right, 0, reference.width);
        double bottom = Math.clamp(bounds.bottom, 0, reference.height);
        if (left >= right || top >= bottom) return new Decision(Status.CLOSED, null);
        int x0 = (int) Math.max(0, Math.floor(left) - guardPixels);
        int y0 = (int) Math.max(0, Math.floor(top) - guardPixels);
        int x1 = (int) Math.min(reference.width, Math.ceil(right) + guardPixels);
        int y1 = (int) Math.min(reference.height, Math.ceil(bottom) + guardPixels);
        var covered = new Extent(x1 - x0, y1 - y0);
        // Current full-view policy remains untouched for an unprofitable crop.
        if (covered.equals(reference)) return new Decision(Status.FULL_VIEW, full);
        double density = depth <= 2 || depthCap == null ? 1.0
                : Math.min(1d, Math.min((double) depthCap.width / covered.width, (double) depthCap.height / covered.height));
        var raster = new Extent(Math.max(1, (int) Math.floor(covered.width * density + 1e-9)),
                Math.max(1, (int) Math.floor(covered.height * density + 1e-9)));
        return new Decision(Status.CROPPED, new Plan(reference, new Rect(x0, y0, covered), raster));
    }
}
