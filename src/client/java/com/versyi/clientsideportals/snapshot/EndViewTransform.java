package com.versyi.clientsideportals.snapshot;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Looks down through a horizontal portal toward the direction learned at its actual arrival. */
final class EndViewTransform {
    private final Vec3 from;
    private final Vec3 to;
    private final Matrix3f rotation;

    EndViewTransform(Vec3 from, SnapshotRegion.EndArrival arrival) {
        this.from = from;
        this.to = arrival.position().add(0, 1.62, 0);
        double yaw = Math.toRadians(arrival.yaw());
        double pitch = Math.toRadians(arrival.pitch());
        var forward = new Vector3f((float) (-Math.sin(yaw) * Math.cos(pitch)),
                (float) -Math.sin(pitch), (float) (Math.cos(yaw) * Math.cos(pitch)));
        var right = new Vector3f((float) -Math.cos(yaw), 0, (float) -Math.sin(yaw));
        var up = new Vector3f(right).cross(forward);
        this.rotation = new Matrix3f(right, new Vector3f(forward).negate(), up.negate());
    }

    Vec3 sourceCenter() {
        return from;
    }

    Vec3 landingEye() {
        return to;
    }

    Matrix4f orientForTarget(Matrix4f sourceView, Vec3 hostEye) {
        return orientForTarget(sourceView, sourceToArrival(hostEye));
    }

    static Matrix4f orientForTarget(Matrix4f sourceView, Matrix3f sourceToArrival) {
        return new Matrix4f(sourceView).mul(new Matrix4f().set(new Matrix3f(sourceToArrival).transpose()));
    }

    static TextCameraAngles textCamera(Matrix3f sourceToArrival, float yaw, float pitch) {
        return TextCameraAngles.fromBasis(
                mapVector(sourceToArrival, Vec3.directionFromRotation(pitch, yaw)),
                mapVector(sourceToArrival, Vec3.directionFromRotation(0, yaw + 90)));
    }

    private static Vec3 mapVector(Matrix3f sourceToArrival, Vec3 direction) {
        var mapped = sourceToArrival.transform(new Vector3f((float) direction.x, (float) direction.y,
                (float) direction.z));
        return new Vec3(mapped.x, mapped.y, mapped.z);
    }

    Matrix3f sourceToArrival(Vec3 hostEye) {
        // Make the ray through the middle of the opening look along the recorded
        // arrival direction. A lateral peek shouldn't add a downward tilt to
        // the recorded view or drag the destination camera through the platform.
        Vec3 throughOpening = from.subtract(hostEye).normalize();
        var toDown = new Quaternionf().rotationTo((float) throughOpening.x, (float) throughOpening.y,
                (float) throughOpening.z, 0f, -1f, 0f);
        return new Matrix3f(rotation).rotate(toDown);
    }

    static Vec3 center(EndPortalPatch opening) {
        double x = 0, z = 0;
        for (var pos : opening.tiles()) {
            x += pos.getX() + 0.5;
            z += pos.getZ() + 0.5;
        }
        int count = opening.tiles().size();
        // Draw just above the native portal surface, not above a bedrock block in an untouched tile.
        return new Vec3(x / count, opening.tiles().getFirst().getY() + 0.76, z / count);
    }
}
