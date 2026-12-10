package com.versyi.clientsideportals.snapshot;

import org.joml.Matrix3d;
import org.joml.Matrix4fc;
import org.joml.Vector3d;
import org.joml.Vector4f;
import net.minecraft.world.phys.Vec3;

/** Immutable homogeneous map from a local target's NDC to the real root viewport. */
final class PipProjectiveWindow {
    static final PipProjectiveWindow ROOT = new PipProjectiveWindow(new Matrix3d());

    private final Matrix3d forward;
    private final Matrix3d back;

    private PipProjectiveWindow(Matrix3d mapping) {
        forward = new Matrix3d(mapping);
        back = new Matrix3d(forward).invert();
    }

    Vector3d project(double x, double y, double w) { return forward.transform(new Vector3d(x, y, w)); }

    Vector3d back(double x, double y) { return back.transform(new Vector3d(x, y, 1)); }

    /** The planar transform is affine in UV before division by clip.w; never interpolate screen XY. */
    PipProjectiveWindow throughEnd(Matrix4fc localClip, EndViewTransform.Aperture aperture, Vec3 localEye) {
        float x = (float) (aperture.minX() - localEye.x);
        float y = (float) (aperture.planeY() - localEye.y);
        float z = (float) (aperture.minZ() + aperture.rows() - localEye.z);
        var origin = new Vector4f(x, y, z, 1).mul(localClip);
        var right = new Vector4f(aperture.columns(), 0, 0, 0).mul(localClip);
        var up = new Vector4f(0, 0, -aperture.rows(), 0).mul(localClip);
        // Stable End UV has v=1 at minZ; NDC [-1,1] maps to UV [0,1].
        var local = new Matrix3d(right.x * .5, right.y * .5, right.w * .5,
                up.x * .5, up.y * .5, up.w * .5,
                origin.x + (right.x + up.x) * .5, origin.y + (right.y + up.y) * .5,
                origin.w + (right.w + up.w) * .5);
        var composition = new Matrix3d(forward).mul(local);
        if (!composition.isFinite() || Math.abs(composition.determinant()) < 1e-10) return null;
        return new PipProjectiveWindow(composition);
    }

    @Override public boolean equals(Object other) {
        return other instanceof PipProjectiveWindow map && forward.equals(map.forward);
    }

    @Override public int hashCode() { return forward.hashCode(); }
}
