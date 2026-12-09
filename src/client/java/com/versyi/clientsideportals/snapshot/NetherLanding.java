package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.Direction;
import net.minecraft.util.BlockUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.world.phys.Vec3;

/** Vanilla's expected placement before the server's final collision adjustment or a relink. */
public record NetherLanding(Vec3 position, float yaw, float pitch) {
    static NetherLanding from(Entity player, PortalOpening viewer, PortalOpening destination) {
        var size = player.getDimensions(player.getPose());
        var rectangle = new BlockUtil.FoundRectangle(viewer.corner(), viewer.width(), viewer.height());
        var relative = PortalShape.getRelativePosition(rectangle, viewer.axis(), player.position(), size);
        double lateral = size.width() / 2.0 + (destination.width() - size.width()) * relative.x;
        double y = (destination.height() - size.height()) * relative.y;
        double normal = 0.5 + relative.z;
        boolean alongX = destination.axis() == Direction.Axis.X;
        var target = Vec3.atLowerCornerOf(destination.corner()).add(alongX ? lateral : normal, y,
                alongX ? normal : lateral);
        return new NetherLanding(target, player.getYRot() + (viewer.axis() == destination.axis() ? 0 : 90),
                player.getXRot());
    }

    public boolean matches(Entity player) {
        return player.position().distanceToSqr(position) <= 2.25
                && Math.abs(Mth.wrapDegrees(yaw - player.getYRot())) <= 35
                && Math.abs(pitch - player.getXRot()) <= 30;
    }
}
