package com.versyi.clientsideportals.snapshot;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.Optional;

/**
 * Pure, unwired eye-through-aperture math. A horizontal source window is
 * mapped into the recorded landing camera's right/up/forward frame; head
 * rotation belongs to the host view, not to the destination camera.
 */
final class EndApertureCamera {
    private static final double NEAR = .05;
    private static final double MIN_HEIGHT = .025;

    private EndApertureCamera() {}

    record Frame(Vec3 eye, Matrix4f projectionRotation, TextCameraAngles facing) {}

    /**
     * An eye centered at `referenceHeight` sees the exact recorded landing
     * camera with the same FOV and aperture aspect as the fixed preview.
     * Off-axis extents ensure the same physical destination plane points
     * project to the same tile UVs as the observer moves. This is a real
     * translated perspective camera, not a shifted/resampled image.
     */
    static Optional<Frame> solve(EndViewTransform.Aperture aperture, Vec3 landingEye,
                                 TextCameraAngles arrivalFacing, Vec3 sourceEye, float fov, float depthFar) {
        var height = sourceEye.y - aperture.planeY();
        if (!finite(landingEye) || !finite(sourceEye) || !Double.isFinite(aperture.planeY())
                || !Float.isFinite(arrivalFacing.yaw()) || !Float.isFinite(arrivalFacing.pitch())
                || height <= MIN_HEIGHT || aperture.columns() <= 0 || aperture.rows() <= 0
                || !Float.isFinite(fov) || fov <= 0 || fov >= 180
                || !Float.isFinite(depthFar) || depthFar <= NEAR) return Optional.empty();

        double reference = referenceHeight(aperture, fov);
        Vec3 forward = Vec3.directionFromRotation(arrivalFacing.pitch(), arrivalFacing.yaw()).normalize();
        Vec3 nominalUp = Vec3.directionFromRotation(arrivalFacing.pitch() - 90, arrivalFacing.yaw());
        Vec3 right = forward.cross(nominalUp).normalize();
        Vec3 up = right.cross(forward).normalize();
        if (!Double.isFinite(reference) || reference <= MIN_HEIGHT
                || right.lengthSqr() < .99 || up.lengthSqr() < .99) return Optional.empty();

        double offsetX = sourceEye.x - (aperture.minX() + aperture.columns() * .5);
        double offsetZ = sourceEye.z - (aperture.minZ() + aperture.rows() * .5);
        // East -> right; north -> up; toward the floor -> forward.
        Vec3 eye = landingEye.add(right.scale(offsetX)).subtract(up.scale(offsetZ))
                .add(forward.scale(reference - height));

        // JOML's extents are on its first depth argument. Minecraft's
        // reversed-depth convention supplies the far distance there.
        double scale = depthFar / height;
        float left = (float) ((aperture.minX() - sourceEye.x) * scale);
        float rightEdge = (float) ((aperture.minX() + (double) aperture.columns() - sourceEye.x) * scale);
        float bottom = (float) ((sourceEye.z - aperture.minZ() - (double) aperture.rows()) * scale);
        float top = (float) ((sourceEye.z - aperture.minZ()) * scale);
        if (!Float.isFinite(left) || !Float.isFinite(rightEdge) || !Float.isFinite(bottom) || !Float.isFinite(top)
                || left >= rightEdge || bottom >= top || !finite(eye)) return Optional.empty();
        var projection = new Matrix4f().frustum(left, rightEdge, bottom, top, depthFar, (float) NEAR, true)
                .lookAt(0, 0, 0, (float) forward.x, (float) forward.y, (float) forward.z,
                        (float) up.x, (float) up.y, (float) up.z);
        return projection.isFinite() ? Optional.of(new Frame(eye, projection, arrivalFacing)) : Optional.empty();
    }

    static double referenceHeight(EndViewTransform.Aperture aperture, float fov) {
        return aperture.rows() * .5 / Math.tan(Math.toRadians(fov) * .5);
    }

    private static boolean finite(Vec3 point) {
        return Double.isFinite(point.x) && Double.isFinite(point.y) && Double.isFinite(point.z);
    }
}
