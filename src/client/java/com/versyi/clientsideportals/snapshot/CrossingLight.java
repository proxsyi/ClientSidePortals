package com.versyi.clientsideportals.snapshot;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;

import java.util.List;

/** An owned, in-memory copy of the source's already-baked light. Never persisted or tied to a live level. */
record CrossingLight(Layer block, Layer sky) {
    static CrossingLight capture(ClientLevel source, List<ChunkPos> columns) {
        var engine = source.getChunkSource().getLightEngine();
        return new CrossingLight(copy(engine, LightLayer.BLOCK, columns, false),
                copy(engine, LightLayer.SKY, columns, source.dimensionType().hasSkyLight()));
    }

    static Layer copyBlock(ClientLevel source, List<ChunkPos> columns) {
        return copy(source.getChunkSource().getLightEngine(), LightLayer.BLOCK, columns, false);
    }

    private static Layer copy(LevelLightEngine live, LightLayer type, List<ChunkPos> columns, boolean sky) {
        var copy = new Long2ObjectOpenHashMap<DataLayer>();
        var layer = live.getLayerListener(type);
        int min = live.getMinLightSection(), max = live.getMaxLightSection();
        for (ChunkPos column : columns) {
            for (int y = min; y < max; y++) {
                var data = layer.getDataLayerData(SectionPos.of(column, y));
                if (data != null) copy.put(SectionPos.asLong(column.x(), y, column.z()), data.copy());
            }
        }
        return new Layer(copy, min, max, sky);
    }

    void verifyNear(ClientLevel source, BlockPos anchor) {
        for (var channel : LightLayer.values()) {
            Layer detached = channel == LightLayer.BLOCK ? block : sky;
            for (int y = -16; y <= 32; y += 4) {
                for (int x = -4; x <= 4; x += 2) {
                    for (int z = -4; z <= 4; z += 2) {
                        BlockPos probe = anchor.offset(x, y, z);
                        if (!source.hasChunk(probe.getX() >> 4, probe.getZ() >> 4)) continue;
                        if (detached.getLightValue(probe) != source.getBrightness(channel, probe))
                            throw new AssertionError("Copied light differs from live " + channel + " at " + probe);
                    }
                }
            }
        }
    }

    static final class Layer implements LayerLightEventListener {
        private final Long2ObjectOpenHashMap<DataLayer> data;
        private final int min, max;
        private final boolean sky;
        private Layer(Long2ObjectOpenHashMap<DataLayer> data, int min, int max, boolean sky) {
            this.data = data;
            this.min = min;
            this.max = max;
            this.sky = sky;
        }

        @Override public DataLayer getDataLayerData(SectionPos section) {
            var layer = data.get(section.asLong());
            return layer == null ? null : layer.copy();
        }

        @Override public int getLightValue(BlockPos pos) {
            int sx = pos.getX() >> 4, sy = pos.getY() >> 4, sz = pos.getZ() >> 4;
            int x = pos.getX() & 15, y = pos.getY() & 15, z = pos.getZ() & 15;
            var layer = data.get(SectionPos.asLong(sx, sy, sz));
            if (layer != null) return layer.get(x, y, z);
            if (!sky) return 0;
            // Missing sky sections inherit the bottom strand of the nearest
            // stored section above, as in the native visible sky-light storage.
            for (int above = Math.max(min, sy + 1); above < max; above++) {
                layer = data.get(SectionPos.asLong(sx, above, sz));
                if (layer != null) return layer.get(x, 0, z);
            }
            return 15;
        }

        @Override public void checkBlock(BlockPos pos) {}
        @Override public boolean hasLightWork() { return false; }
        @Override public int runLightUpdates() { return 0; }
        @Override public void updateSectionStatus(SectionPos section, boolean empty) {}
        @Override public void setLightEnabled(ChunkPos chunk, boolean enabled) {}
        @Override public void propagateLightSources(ChunkPos chunk) {}
    }
}
