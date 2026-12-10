package com.versyi.clientsideportals.render;

import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.joml.Vector4f;

import java.util.List;

/** Conservative offscreen scissor; the full aperture is still composited at native depth. */
public record PortalRasterWindow(int x, int y, int width, int height) {
    private static final int GUARD = 2;
    private static final int TILE = 8;

    public boolean contains(PortalRasterWindow other) {
        return x <= other.x && y <= other.y
                && x + width >= other.x + other.width && y + height >= other.y + other.height;
    }

    public static PortalRasterWindow fromMask(Matrix4fc view, List<? extends Vector3fc> corners, int width, int height) {
        if (corners.isEmpty()) return null;
        float left = 1, right = -1, vertical = 0;
        var p = new Vector4f();
        for (var corner : corners) {
            p.set(corner.x(), corner.y(), corner.z(), 1).mul(view);
            if (!p.isFinite() || p.w <= 0.0001f) return null;
            float x = p.x / p.w, y = p.y / p.w;
            if (!Float.isFinite(x) || !Float.isFinite(y)) return null;
            left = Math.min(left, x);
            right = Math.max(right, x);
            // Keep the union of the two possible Y origins for backend-independent coverage.
            vertical = Math.max(vertical, Math.abs(y));
        }
        int x0 = edge(left, width, false), x1 = edge(right, width, true);
        int y0 = edge(-vertical, height, false), y1 = edge(vertical, height, true);
        if (x1 <= x0 || y1 <= y0 || (x1 - x0 == width && y1 - y0 == height)) return null;
        return new PortalRasterWindow(x0, y0, x1 - x0, y1 - y0);
    }

    /** Preserve the pre-crop OpenGL scissor exactly, transported to the same local texel lattice. */
    public PortalRasterWindow inside(PortalCrop.Plan crop) {
        var rect = crop.source();
        if (!rect.extent().equals(crop.raster()))
            throw new IllegalArgumentException("Scissor transport requires the same reference texel density");
        int left = rect.x();
        int bottom = crop.reference().height() - rect.y() - rect.extent().height();
        int x0 = Math.max(x, left), y0 = Math.max(y, bottom);
        int x1 = Math.min(x + width, left + rect.extent().width());
        int y1 = Math.min(y + height, bottom + rect.extent().height());
        return new PortalRasterWindow(Math.max(0, x0 - left), Math.max(0, y0 - bottom),
                Math.max(0, x1 - x0), Math.max(0, y1 - y0));
    }

    private static int edge(float ndc, int size, boolean ceil) {
        double pixels = (Math.clamp(ndc, -1f, 1f) + 1.0) * size * 0.5;
        int rounded = ceil ? (int) Math.ceil(pixels) + GUARD : (int) Math.floor(pixels) - GUARD;
        // Outward rounding keeps native raster coverage and reduces tiny scissor
        // reallocations as a stationary player's final bob phase settles.
        int tiled = Math.floorDiv(rounded + (ceil ? TILE - 1 : 0), TILE) * TILE;
        return Math.clamp(tiled, 0, size);
    }
}
