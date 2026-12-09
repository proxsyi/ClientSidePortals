package com.versyi.clientsideportals.snapshot;

import net.fabricmc.loader.api.FabricLoader;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Render-thread projection snapshot; includes view bob, damage tilt, and screen-effect transforms. */
public final class HostProjection {
    private static final boolean ENABLED = FabricLoader.getInstance().isDevelopmentEnvironment();
    private static final Matrix4f projection = new Matrix4f();
    private static boolean captured;

    private HostProjection() {}

    public static void capture(Matrix4fc effective) {
        if (ENABLED) {
            projection.set(effective);
            captured = true;
        }
    }

    static Matrix4f traceProjection(Matrix4fc fallback) {
        return new Matrix4f(captured ? projection : fallback);
    }

    static Matrix4f withView(Matrix4fc fallback, Matrix4fc viewRotation) {
        return new Matrix4f(captured ? projection : fallback).mul(viewRotation);
    }
}
