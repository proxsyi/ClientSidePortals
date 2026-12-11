package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector2fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.util.List;

/** Recorded landing anchor and world-anchored texture layout for a horizontal opening. */
record EndViewTransform(Vec3 landingEye, Vec3 sourceCenter, Aperture aperture) {
    EndViewTransform(EndPortalPatch opening, SnapshotRegion.EndArrival arrival) {
        this(arrival.position().add(0, 1.62, 0), center(opening), Aperture.of(opening));
    }

    java.util.Optional<EndApertureCamera.Frame> preview(Vec3 sourceEye, SnapshotRegion.EndArrival arrival,
                                                       float fov, float depthFar) {
        // Preview is a window into the previously recorded landing. The
        // separate native transfer contract still uses packet-relative facing.
        return EndApertureCamera.solve(aperture, landingEye, new TextCameraAngles(arrival.yaw(), arrival.pitch()),
                sourceEye, fov, depthFar);
    }

    Matrix4f view(TextCameraAngles facing, float fov, float depthFar) {
        Vec3 look = Vec3.directionFromRotation(facing.pitch(), facing.yaw());
        Vec3 up = Vec3.directionFromRotation(facing.pitch() - 90, facing.yaw());
        return new Matrix4f().perspective((float) Math.toRadians(fov), aperture.aspect(), depthFar, 0.05f, true)
                .lookAt(0, 0, 0, (float) look.x, (float) look.y, (float) look.z,
                        (float) up.x, (float) up.y, (float) up.z);
    }

    static Vec3 center(EndPortalPatch opening) {
        double x = 0, z = 0;
        for (var pos : opening.tiles()) {
            x += pos.getX() + 0.5;
            z += pos.getZ() + 0.5;
        }
        int count = opening.tiles().size();
        return new Vec3(x / count, opening.tiles().getFirst().getY() + 0.76, z / count);
    }

    record Aperture(int minX, int minZ, int columns, int rows, double planeY) {
        static Aperture of(EndPortalPatch opening) {
            int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (var pos : opening.tiles()) {
                minX = Math.min(minX, pos.getX());
                minZ = Math.min(minZ, pos.getZ());
                maxX = Math.max(maxX, pos.getX());
                maxZ = Math.max(maxZ, pos.getZ());
            }
            // Draw just above the native portal surface (never above missing tiles).
            return new Aperture(minX, minZ, maxX - minX + 1, maxZ - minZ + 1,
                    opening.tiles().getFirst().getY() + 0.76);
        }

        float aspect() { return (float) columns / rows; }

        int width(int hostWidth, int hostHeight) {
            return Math.max(1, Math.min(hostWidth, Math.round(hostHeight * aspect())));
        }

        int height(int hostWidth, int hostHeight) {
            return Math.max(1, Math.min(hostHeight, Math.round(hostWidth / aspect())));
        }

        List<Vector3fc> quad(BlockPos tile, Vec3 eye) {
            float x = (float) (tile.getX() - eye.x), y = (float) (planeY - eye.y), z = (float) (tile.getZ() - eye.z);
            return List.of(new Vector3f(x, y, z), new Vector3f(x + 1, y, z),
                    new Vector3f(x + 1, y, z + 1), new Vector3f(x, y, z + 1));
        }

        List<Vector2fc> uv(BlockPos tile) {
            int x = tile.getX() - minX, z = tile.getZ() - minZ;
            float u0 = (float) x / columns, u1 = (float) (x + 1) / columns;
            float v0 = 1f - (float) z / rows, v1 = 1f - (float) (z + 1) / rows;
            return List.of(new Vector2f(u0, v0), new Vector2f(u1, v0), new Vector2f(u1, v1), new Vector2f(u0, v1));
        }
    }
}
