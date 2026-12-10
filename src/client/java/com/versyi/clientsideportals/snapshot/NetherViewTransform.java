package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Rigid preview mapping between upright Nether frames. Positive opening-width offsets remain
 * positive in either direction. Unlike a teleport packet this is reversible for the two views.
 */
record NetherViewTransform(PortalOpening viewer, PortalOpening destination) {
    boolean rotated() {
        return viewer.axis() != destination.axis();
    }

    Vec3 mapVector(Vec3 from) {
        if (!rotated()) return from;
        return viewer.axis() == Direction.Axis.X
                ? new Vec3(-from.z, from.y, from.x)
                : new Vec3(from.z, from.y, -from.x);
    }

    Vec3 mapPoint(Vec3 from) {
        return center(destination).add(mapVector(from.subtract(center(viewer))));
    }

    TextCameraAngles mapTextCamera(float yaw, float pitch) {
        return new TextCameraAngles(yaw + (rotated()
                ? viewer.axis() == Direction.Axis.X ? 90 : -90 : 0), pitch);
    }

    Matrix4f orientForTarget(Matrix4f sourceView) {
        var targetView = new Matrix4f(sourceView);
        if (rotated()) {
            float back = viewer.axis() == Direction.Axis.X ? (float) (Math.PI / 2) : (float) (-Math.PI / 2);
            targetView.rotateY(back);
        }
        return targetView;
    }

    /** A standing eye within the opening footprint may look straight through on turning back. */
    static Vec3 nearStandingTurn(PortalOpening opening, Vec3 eye) {
        var corner = opening.corner();
        boolean normalZ = opening.axis() == Direction.Axis.X;
        double normal = normalZ ? eye.z - corner.getZ() - .5 : eye.x - corner.getX() - .5;
        double across = normalZ ? eye.x - corner.getX() : eye.z - corner.getZ();
        double vertical = eye.y - corner.getY();
        if (Math.abs(normal) < .3 || Math.abs(normal) > 6 || across < 0 || across >= opening.width()
                || vertical < 0 || vertical >= opening.height()) return null;
        return normalZ ? new Vec3(0, 0, -Math.signum(normal)) : new Vec3(-Math.signum(normal), 0, 0);
    }

    static Vec3 center(PortalOpening portal) {
        boolean normalZ = portal.axis() == Direction.Axis.X;
        var p = portal.corner();
        return new Vec3(p.getX() + (normalZ ? portal.width() / 2.0 : 0.5),
                p.getY() + portal.height() / 2.0, p.getZ() + (normalZ ? 0.5 : portal.width() / 2.0));
    }
}
