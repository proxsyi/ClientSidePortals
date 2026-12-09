package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** Bounded quart-resolution biome palette; old snapshots may omit it. */
record SnapshotBiomes(List<Identifier> palette, byte[] cells) {
    private static final int CELLS = 64;

    static SnapshotBiomes capture(LevelChunkSection section) {
        var palette = new LinkedHashMap<Identifier, Integer>();
        var index = new byte[CELLS];
        var biomes = section.getBiomes();
        for (int i = 0; i < CELLS; i++) {
            var key = biomes.get(i & 3, i >> 4, (i >> 2) & 3).unwrapKey().orElse(null);
            if (key == null) return null;
            var id = key.identifier();
            if (id.toString().length() > 128) return null;
            index[i] = (byte) (int) palette.computeIfAbsent(id, unused -> palette.size());
        }
        return new SnapshotBiomes(List.copyOf(palette.keySet()), index);
    }

    static SnapshotBiomes read(CompoundTag tag) throws IOException {
        var values = tag.getListOrEmpty("keys");
        if (values.isEmpty() || values.size() > CELLS) throw new IOException("Invalid snapshot biome palette");
        var palette = new ArrayList<Identifier>(values.size());
        for (int i = 0; i < values.size(); i++) {
            String name = values.getStringOr(i, "");
            var key = name.length() <= 128 && name.contains(":") ? Identifier.tryParse(name) : null;
            if (key == null || palette.contains(key)) throw new IOException("Invalid snapshot biome identifier");
            palette.add(key);
        }
        byte[] index = tag.getByteArray("indices").orElseThrow(() -> new IOException("Missing snapshot biome cells"));
        if (index.length != CELLS) throw new IOException("Invalid snapshot biome cell count");
        for (byte cell : index) if (cell < 0 || cell >= palette.size())
            throw new IOException("Snapshot biome index does not exist");
        return new SnapshotBiomes(List.copyOf(palette), index);
    }

    CompoundTag toTag() {
        var keys = new ListTag();
        for (Identifier key : palette) keys.add(StringTag.valueOf(key.toString()));
        var tag = new CompoundTag();
        tag.put("keys", keys);
        tag.putByteArray("indices", cells);
        return tag;
    }

    Identifier at(BlockPos pos) {
        int x = (pos.getX() & 15) >> 2, y = (pos.getY() & 15) >> 2, z = (pos.getZ() & 15) >> 2;
        return palette.get(cells[(y << 4) | (z << 2) | x]);
    }
}
