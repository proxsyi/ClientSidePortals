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
        return at(level.dimension().identifier().toString(), best, pos ->
                level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)
                        ? Optional.of(level.getBlockState(pos)) : Optional.empty(), false);
    }

    static Optional<PortalOpening> at(String dimension, BlockPos best,
                                      java.util.function.Function<BlockPos, Optional<BlockState>> blocks,
                                      boolean requireKnownEdge) {
        var initial = blocks.apply(best).filter(state -> state.is(Blocks.NETHER_PORTAL));
        if (initial.isEmpty()) return Optional.empty();
        Direction.Axis axis = initial.get().getValue(NetherPortalBlock.AXIS);
        BlockUtil.FoundRectangle rect = BlockUtil.getLargestRectangleAround(best, axis,
                PortalShape.MAX_WIDTH, Direction.Axis.Y, PortalShape.MAX_HEIGHT, pos ->
                        blocks.apply(pos).filter(state -> state.is(Blocks.NETHER_PORTAL)
                                && state.getValue(NetherPortalBlock.AXIS) == axis).isPresent());
        if (rect.axis1Size < 2 || rect.axis1Size > PortalShape.MAX_WIDTH ||
                rect.axis2Size < 3 || rect.axis2Size > PortalShape.MAX_HEIGHT) return Optional.empty();
        if (requireKnownEdge) {
            for (int x = -1; x <= rect.axis1Size; x++)
                for (int y : new int[] {-1, rect.axis2Size})
                    if (blocks.apply(offset(rect.minCorner, axis, x, y)).isEmpty()) return Optional.empty();
            for (int y = 0; y < rect.axis2Size; y++)
                for (int x : new int[] {-1, rect.axis1Size})
                    if (blocks.apply(offset(rect.minCorner, axis, x, y)).isEmpty()) return Optional.empty();
        }
        return Optional.of(new PortalOpening(dimension, rect.minCorner.immutable(), axis,
                rect.axis1Size, rect.axis2Size));
    }

    private static BlockPos offset(BlockPos origin, Direction.Axis axis, int width, int height) {
        return origin.offset(axis == Direction.Axis.X ? width : 0, height,
                axis == Direction.Axis.Z ? width : 0);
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
