package com.versyi.clientsideportals.snapshot;

import net.minecraft.world.phys.Vec3;

/** Camera orientation for native billboards, without projection or view-bob translation. */
record TextCameraAngles(float yaw, float pitch) {
    static TextCameraAngles fromBasis(Vec3 forward, Vec3 right) {
        double horizontal = Math.hypot(forward.x, forward.z);
        double yaw = horizontal > 1e-6 ? Math.atan2(-forward.x, forward.z)
                : Math.atan2(-right.z, -right.x);
        return new TextCameraAngles((float) Math.toDegrees(yaw),
                (float) Math.toDegrees(Math.atan2(-forward.y, horizontal)));
    }
}
