package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Historical visual data only: no entity construction, inventory payload, or tick behavior. */
record SnapshotDecor(List<Drop> drops, List<Marker> blockEntities) {
    private static final int LIMIT = 2_048;
    static final SnapshotDecor EMPTY = new SnapshotDecor(List.of(), List.of());

    static SnapshotDecor read(CompoundTag root, int minSection, int maxSection, Set<Long> columns) {
        var drops = new ArrayList<Drop>();
        var markers = new ArrayList<Marker>();
        var dropTags = root.getListOrEmpty("items");
        for (int n = 0; n < Math.min(dropTags.size(), LIMIT); n++) {
            CompoundTag tag = dropTags.getCompoundOrEmpty(n);
            CompoundTag item = tag.getCompoundOrEmpty("stack");
            var id = identifier(item.getStringOr("id", ""));
            var x = tag.getDoubleOr("x", Double.NaN);
            var y = tag.getDoubleOr("y", Double.NaN);
            var z = tag.getDoubleOr("z", Double.NaN);
            int count = item.getIntOr("count", 1);
            if (id == null || count < 1 || count > 1_024 || !Double.isFinite(x) || !Double.isFinite(y)
                    || !Double.isFinite(z) || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000
                    || y < minSection * 16.0 || y >= maxSection * 16.0) continue;
            var pos = BlockPos.containing(x, y, z);
            if (columns.contains(ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4)))
                drops.add(new Drop(id, new Vec3(x, y, z), count));
        }
        var markerTags = root.getListOrEmpty("blockEntities");
        for (int n = 0; n < Math.min(markerTags.size(), LIMIT); n++) {
            var tag = markerTags.getCompoundOrEmpty(n);
            var id = identifier(tag.getStringOr("type", ""));
            int x = tag.getIntOr("x", Integer.MIN_VALUE);
            int y = tag.getIntOr("y", Integer.MIN_VALUE);
            int z = tag.getIntOr("z", Integer.MIN_VALUE);
            if (id == null || Math.abs((long) x) > 30_000_000 || Math.abs((long) z) > 30_000_000
                    || y < minSection * 16 || y >= maxSection * 16 || !columns.contains(ChunkPos.pack(x >> 4, z >> 4))) continue;
            markers.add(new Marker(id, new BlockPos(x, y, z)));
        }
        return drops.isEmpty() && markers.isEmpty() ? EMPTY
                : new SnapshotDecor(List.copyOf(drops), List.copyOf(markers));
    }

    private static Identifier identifier(String input) {
        return input.length() <= 128 && input.contains(":") ? Identifier.tryParse(input) : null;
    }

    record Drop(Identifier id, Vec3 position, int count) {}
    record Marker(Identifier id, BlockPos position) {}
}
