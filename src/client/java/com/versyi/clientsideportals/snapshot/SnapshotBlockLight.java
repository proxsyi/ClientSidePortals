package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

import java.util.HashMap;
import java.util.Map;
import java.util.OptionalInt;
import java.util.function.BiConsumer;

/** Rebuilds Minecraft block and, in the Overworld, sky light against detached snapshot data. */
final class SnapshotBlockLight {
    private final SnapshotRegion region;
    private final LevelLightEngine engine;

    private SnapshotBlockLight(SnapshotRegion region, LevelLightEngine engine) {
        this.region = region;
        this.engine = engine;
    }

    static SnapshotBlockLight rebuild(SnapshotRegion region) {
        return rebuild(region, java.util.Map.of(), null);
    }

    static SnapshotBlockLight rebuild(SnapshotRegion region, Map<Long, int[]> skySources, CrossingLight.Layer copiedBlock) {
        boolean skylight = region.hasSkyLight();
        var source = new Source(region, skylight, skySources);
        if (!skylight || skySources.isEmpty())
            return new SnapshotBlockLight(region, propagate(region, source, true, skylight));
        // The native block and sky propagators have separate queues and share only
        // read-only snapshot/input-column state. Keep the native per-layer outputs.
        var sky = propagate(region, source, false, true);
        var block = copiedBlock != null ? copiedBlock
                : propagate(region, source, true, false).getLayerListener(LightLayer.BLOCK);
        var view = new LevelLightEngine(source, false, false) {
            @Override public net.minecraft.world.level.lighting.LayerLightEventListener getLayerListener(LightLayer layer) {
                return layer == LightLayer.SKY ? sky.getLayerListener(layer) : block;
            }

            @Override public int getRawBrightness(BlockPos pos, int skyDarken) {
                return Math.max(block.getLightValue(pos),
                        sky.getLayerListener(LightLayer.SKY).getLightValue(pos) - skyDarken);
            }
        };
        return new SnapshotBlockLight(region, view);
    }

    private static LevelLightEngine propagate(SnapshotRegion region, Source source, boolean block, boolean sky) {
        var engine = new LevelLightEngine(source, block, sky);
        for (long key : region.columns()) {
            ChunkPos chunk = ChunkPos.unpack(key);
            for (int section = source.getMinSectionY(); section < source.getMaxSectionY(); section++) {
                if (region.hasSection(chunk.x(), section, chunk.z())) {
                    engine.updateSectionStatus(SectionPos.of(chunk, section), false);
                }
            }
        }
        engine.runLightUpdates();
        for (long key : region.columns()) {
            engine.propagateLightSources(ChunkPos.unpack(key));
        }
        // Native light work is synchronous here; call this only on the preview worker.
        for (int i = 0; engine.hasLightWork(); i++) {
            if (i == 32) throw new IllegalStateException("Snapshot block-light propagation did not converge");
            engine.runLightUpdates();
        }
        return engine;
    }

    static SnapshotBlockLight captured(SnapshotRegion region, CrossingLight lights) {
        // No propagation is needed; samples already came from the native light field.
        var engine = new LevelLightEngine(new Source(region, false), false, false) {
            @Override public net.minecraft.world.level.lighting.LayerLightEventListener getLayerListener(LightLayer layer) {
                return layer == LightLayer.SKY ? lights.sky() : lights.block();
            }
            @Override public int getRawBrightness(BlockPos pos, int skyDarken) {
                return Math.max(lights.block().getLightValue(pos), lights.sky().getLightValue(pos) - skyDarken);
            }
        };
        return new SnapshotBlockLight(region, engine);
    }

    /** Compare every sample in the protected 3×3 interior, including air. */
    static long[] protectedDifferences(SnapshotBlockLight candidate, SnapshotBlockLight reference, BlockPos anchor) {
        long different = 0, checked = 0;
        int cx = anchor.getX() >> 4, cz = anchor.getZ() >> 4;
        var point = new BlockPos.MutableBlockPos();
        for (var channel : LightLayer.values()) {
            var actual = candidate.engine.getLayerListener(channel);
            var expected = reference.engine.getLayerListener(channel);
            for (int cx0 = cx - 1; cx0 <= cx + 1; cx0++) {
                for (int cz0 = cz - 1; cz0 <= cz + 1; cz0++) {
                    if (!reference.region.columns().contains(ChunkPos.pack(cx0, cz0))) continue;
                    for (int y = reference.region.minBlockY(); y < reference.region.minBlockY() + reference.region.height(); y++) {
                        for (int x = cx0 * 16; x < cx0 * 16 + 16; x++) {
                            for (int z = cz0 * 16; z < cz0 * 16 + 16; z++) {
                                point.set(x, y, z);
                                checked++;
                                if (actual.getLightValue(point) != expected.getLightValue(point)) different++;
                            }
                        }
                    }
                }
            }
        }
        return new long[]{different, checked};
    }

    /** Native section compilation samples the section and its immediate model/AO border. */
    boolean matchesMeshLight(SnapshotBlockLight reference, SectionPos section) {
        var point = new BlockPos.MutableBlockPos();
        for (var channel : LightLayer.values()) {
            var a = engine.getLayerListener(channel);
            var b = reference.engine.getLayerListener(channel);
            for (int x = section.minBlockX() - 2; x <= section.maxBlockX() + 2; x++) {
                for (int z = section.minBlockZ() - 2; z <= section.maxBlockZ() + 2; z++) {
                    for (int y = section.minBlockY() - 2; y <= section.maxBlockY() + 2; y++) {
                        point.set(x, y, z);
                        if (a.getLightValue(point) != b.getLightValue(point)) return false;
                    }
                }
            }
        }
        return true;
    }

    LevelLightEngine engine() {
        return engine;
    }

    OptionalInt at(BlockPos pos) {
        return at(pos, LightLayer.BLOCK);
    }

    OptionalInt at(BlockPos pos, LightLayer layer) {
        if (region.blockState(pos).isEmpty()) return OptionalInt.empty();
        return OptionalInt.of(engine.getLayerListener(layer).getLightValue(pos));
    }

    private static final class Source implements LightChunkGetter, BlockGetter {
        private final SnapshotRegion region;
        private final Map<Long, Column> columns = new HashMap<>();

        Source(SnapshotRegion region, boolean skylight) {
            this(region, skylight, java.util.Map.of());
        }

        Source(SnapshotRegion region, boolean skylight, Map<Long, int[]> skySources) {
            this.region = region;
            for (long key : region.columns()) {
                columns.put(key, new Column(ChunkPos.unpack(key), skylight, skySources.get(key)));
            }
        }

        @Override public LightChunk getChunkForLighting(int x, int z) {
            return columns.get(ChunkPos.pack(x, z));
        }
        @Override public BlockGetter getLevel() { return this; }
        @Override public int getHeight() { return region.height(); }
        @Override public int getMinY() { return region.minBlockY(); }
        @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
        @Override public BlockState getBlockState(BlockPos pos) {
            // Treat missing terrain as occluding, not as transparent air.
            return region.blockState(pos).orElseGet(Blocks.BEDROCK::defaultBlockState);
        }
        @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }

        private final class Column implements LightChunk {
            private final ChunkPos pos;
            private final ChunkSkyLightSources sky;

            Column(ChunkPos pos, boolean skylight, int[] copied) {
                this.pos = pos;
                if (skylight && copied != null && copied.length == 256) {
                    int highest = ChunkSkyLightSources.NEGATIVE_INFINITY;
                    boolean valid = true;
                    for (int y : copied) {
                        if (y != ChunkSkyLightSources.NEGATIVE_INFINITY
                                && (y < getMinY() || y > getMinY() + getHeight())) {
                            valid = false;
                            break;
                        }
                        highest = Math.max(highest, y);
                    }
                    if (valid) {
                        final int top = highest;
                        // Values are detached copies. Native propagation only reads these two getters.
                        sky = new ChunkSkyLightSources(this) {
                            @Override public int getLowestSourceY(int x, int z) { return copied[x * 16 + z]; }
                            @Override public int getHighestLowestSourceY() { return top; }
                        };
                        return;
                    }
                }
                sky = new ChunkSkyLightSources(this);
                if (!skylight) return;

                // ChunkSkyLightSources.update uses local x/z. Its native occlusion logic receives
                // a local-coordinate view, backed by the snapshot at this column's exact origin.
                int worldX = pos.x() * 16, worldZ = pos.z() * 16;
                BlockGetter local = new BlockGetter() {
                    private final BlockPos.MutableBlockPos world = new BlockPos.MutableBlockPos();
                    @Override public int getHeight() { return Column.this.getHeight(); }
                    @Override public int getMinY() { return Column.this.getMinY(); }
                    @Override public BlockEntity getBlockEntity(BlockPos p) { return null; }
                    @Override public BlockState getBlockState(BlockPos p) {
                        if (p.getY() < getMinY() || p.getY() >= getMinY() + getHeight()) {
                            return Blocks.AIR.defaultBlockState();
                        }
                        return Column.this.getBlockState(world.set(worldX + p.getX(), p.getY(), worldZ + p.getZ()));
                    }
                    @Override public FluidState getFluidState(BlockPos p) { return getBlockState(p).getFluidState(); }
                };
                int top = region.highestSection(pos.x(), pos.z());
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        scan:
                        for (int section = top; section >= getMinSectionY(); section--) {
                            if (!region.hasSection(pos.x(), section, pos.z())) continue;
                            for (int y = section * 16 + 15; y >= section * 16; y--) {
                                if (sky.update(local, x, y, z)) break scan;
                            }
                        }
                    }
                }
            }
            @Override public int getHeight() { return Source.this.getHeight(); }
            @Override public int getMinY() { return Source.this.getMinY(); }
            @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
            @Override public BlockState getBlockState(BlockPos pos) { return Source.this.getBlockState(pos); }
            @Override public FluidState getFluidState(BlockPos pos) { return Source.this.getFluidState(pos); }
            @Override public ChunkSkyLightSources getSkyLightSources() {
                return sky;
            }
            @Override public void findBlockLightSources(BiConsumer<BlockPos, BlockState> sink) {
                region.findBlockLightSources(pos.x(), pos.z(), sink);
            }
        }
    }
}
