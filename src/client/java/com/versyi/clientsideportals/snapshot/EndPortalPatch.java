package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

/** One whole connected horizontal aperture; bedrock between its tiles stays occluding. */
record EndPortalPatch(String dimension, List<BlockPos> tiles) {
    private static final int MAX_TILES = 128;
    private static final Comparator<BlockPos> ORDER = Comparator.<BlockPos>comparingInt(BlockPos::getX)
            .thenComparingInt(BlockPos::getZ);
    private static final int[][] CARDINAL = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    static Optional<EndPortalPatch> touching(ClientLevel level, AABB player) {
        AABB scan = player.inflate(0.1);
        for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(scan.minX, scan.minY, scan.minZ),
                BlockPos.containing(scan.maxX, scan.maxY, scan.maxZ))) {
            if (loadedPortal(level, pos)) return at(level, pos.immutable());
        }
        return Optional.empty();
    }

    static Optional<EndPortalPatch> at(ClientLevel level, BlockPos start) {
        return at(level.dimension().identifier().toString(), start, pos ->
                level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)
                        ? Optional.of(level.getBlockState(pos)) : Optional.empty());
    }

    static Optional<EndPortalPatch> at(String dimension, BlockPos start,
            java.util.function.Function<BlockPos, Optional<net.minecraft.world.level.block.state.BlockState>> blocks) {
        if (blocks.apply(start).filter(state -> state.is(Blocks.END_PORTAL)).isEmpty()) return Optional.empty();
        var seen = new HashSet<BlockPos>();
        var tiles = new HashSet<BlockPos>();
        var queue = new ArrayDeque<BlockPos>();
        seen.add(start);
        tiles.add(start);
        queue.add(start);
        while (!queue.isEmpty()) {
            BlockPos current = queue.remove();
            for (int[] delta : CARDINAL) {
                BlockPos neighbour = current.offset(delta[0], 0, delta[1]);
                if (!seen.add(neighbour)) continue;
                var state = blocks.apply(neighbour);
                if (state.isEmpty()) return Optional.empty();
                if (!state.get().is(Blocks.END_PORTAL)) continue;
                if (tiles.size() >= MAX_TILES) return Optional.empty();
                tiles.add(neighbour);
                queue.add(neighbour);
            }
        }
        return Optional.of(new EndPortalPatch(dimension,
                tiles.stream().sorted(ORDER).toList()));
    }

    private static boolean loadedPortal(ClientLevel level, BlockPos pos) {
        return level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4) && level.getBlockState(pos).is(Blocks.END_PORTAL);
    }

    String key() {
        StringBuilder value = new StringBuilder(dimension).append("|end:");
        for (BlockPos pos : tiles) {
            value.append(pos.getX()).append(',').append(pos.getY()).append(',').append(pos.getZ()).append(';');
        }
        return value.toString();
    }

    CompoundTag toTag() {
        CompoundTag tag = new CompoundTag();
        tag.putString("dimension", dimension);
        int[] positions = new int[tiles.size() * 3];
        int i = 0;
        for (BlockPos p : tiles) {
            positions[i++] = p.getX();
            positions[i++] = p.getY();
            positions[i++] = p.getZ();
        }
        tag.putIntArray("tiles", positions);
        return tag;
    }
}
