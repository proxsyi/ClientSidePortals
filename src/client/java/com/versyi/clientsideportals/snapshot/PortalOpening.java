package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.BlockUtil;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.Optional;

record PortalOpening(String dimension, BlockPos corner, Direction.Axis axis, int width, int height) {
    static Optional<PortalOpening> nearPlayer(ClientLevel level, AABB player, double margin) {
        AABB area = player.inflate(margin);
        Vec3 center = player.getCenter();
        BlockPos best = null;
        double distance = Double.POSITIVE_INFINITY;
        for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(area.minX, area.minY, area.minZ),
                BlockPos.containing(area.maxX, area.maxY, area.maxZ))) {
            if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) continue;
            if (!level.getBlockState(pos).is(Blocks.NETHER_PORTAL)) continue;
            double candidate = center.distanceToSqr(Vec3.atCenterOf(pos));
            if (candidate < distance) {
                best = pos.immutable();
                distance = candidate;
            }
        }
        return best == null ? Optional.empty() : at(level, best);
    }

    static Optional<PortalOpening> at(ClientLevel level, BlockPos best) {
        if (!level.hasChunk(best.getX() >> 4, best.getZ() >> 4)
                || !level.getBlockState(best).is(Blocks.NETHER_PORTAL)) return Optional.empty();
        Direction.Axis axis = level.getBlockState(best).getValue(NetherPortalBlock.AXIS);
        BlockUtil.FoundRectangle rect = BlockUtil.getLargestRectangleAround(best, axis,
                PortalShape.MAX_WIDTH, Direction.Axis.Y, PortalShape.MAX_HEIGHT, pos -> {
                    if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return false;
                    BlockState state = level.getBlockState(pos);
                    return state.is(Blocks.NETHER_PORTAL) && state.getValue(NetherPortalBlock.AXIS) == axis;
                });
        if (rect.axis1Size < 2 || rect.axis1Size > PortalShape.MAX_WIDTH ||
                rect.axis2Size < 3 || rect.axis2Size > PortalShape.MAX_HEIGHT) return Optional.empty();
        return Optional.of(new PortalOpening(level.dimension().identifier().toString(),
                rect.minCorner.immutable(), axis, rect.axis1Size, rect.axis2Size));
    }

    boolean contains(BlockPos pos) {
        int heightOffset = pos.getY() - corner.getY();
        int widthOffset = axis == Direction.Axis.X ? pos.getX() - corner.getX() : pos.getZ() - corner.getZ();
        boolean onPlane = axis == Direction.Axis.X ? pos.getZ() == corner.getZ() : pos.getX() == corner.getX();
        return onPlane && widthOffset >= 0 && widthOffset < width
                && heightOffset >= 0 && heightOffset < height;
    }

    String storageKey() {
        return dimension + "|" + corner.getX() + "|" + corner.getY() + "|" + corner.getZ()
                + "|" + axis.getSerializedName() + "|" + width + "|" + height;
    }

    CompoundTag toTag() {
        CompoundTag tag = new CompoundTag();
        tag.putString("dimension", dimension);
        tag.putIntArray("corner", new int[]{corner.getX(), corner.getY(), corner.getZ()});
        tag.putString("axis", axis.getSerializedName());
        tag.putInt("width", width);
        tag.putInt("height", height);
        return tag;
    }
}
