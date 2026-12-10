package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.render.PortalRasterWindow;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.List;

/** Reuse a stationary projection between native texture ticks; movement or new mesh invalidates it. */
final class TerrainFrameCache {
    static final long MAX_AGE_NS = 48_000_000L;
    // Keep the cached scene only for subpixel camera drift (e.g. decaying view bob).
    // The aperture still uses the exact host transform every frame.
    private static final float POSE_EPSILON = 0.00035f;
    private final Matrix4f clip = new Matrix4f();
    private final Vector4f plane = new Vector4f();
    private List<PreviewTarget.Layer> geometry = List.of();
    private PortalRasterWindow window;
    private long updated;

    boolean usable(Matrix4f nextClip, Vector4f nextPlane, List<PreviewTarget.Layer> nextGeometry,
                   PortalRasterWindow nextWindow, long now) {
        return updated != 0 && now - updated < MAX_AGE_NS && clip.equals(nextClip, POSE_EPSILON)
                && plane.equals(nextPlane, POSE_EPSILON) && geometry.equals(nextGeometry)
                && (window == null || nextWindow != null && window.contains(nextWindow));
    }

    void capture(Matrix4f nextClip, Vector4f nextPlane, List<PreviewTarget.Layer> nextGeometry,
                   PortalRasterWindow nextWindow, long now) {
        clip.set(nextClip);
        plane.set(nextPlane);
        geometry = List.copyOf(nextGeometry);
        window = nextWindow;
        updated = now;
    }

    PortalRasterWindow rasterWindow() { return window; }

    void invalidate() {
        updated = 0;
        geometry = List.of();
        window = null;
    }
}
