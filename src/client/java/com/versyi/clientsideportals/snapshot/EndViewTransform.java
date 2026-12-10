package com.versyi.clientsideportals.snapshot;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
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

    Vec3 mapPoint(Vec3 point) {
        return to.add(mapVector(point.subtract(from)));
    }

    Vec3 mapVector(Vec3 direction) {
        var mapped = rotation.transform(new Vector3f((float) direction.x, (float) direction.y, (float) direction.z));
        return new Vec3(mapped.x, mapped.y, mapped.z);
    }

    Matrix4f orientForTarget(Matrix4f sourceView) {
        return new Matrix4f(sourceView).mul(new Matrix4f().set(new Matrix3f(rotation).transpose()));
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
