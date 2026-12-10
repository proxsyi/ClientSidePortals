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
    private static final java.util.concurrent.ExecutorService SKY_COLUMNS =
            java.util.concurrent.Executors.newFixedThreadPool(3, job -> {
                var thread = new Thread(job, "Client Side Portals fixture sky columns");
                thread.setDaemon(true);
                return thread;
            });
    // Fixture evidence only. The ordinary planner never consumes live-source hints.
    private static volatile java.util.Map<Long, int[]> lastFixtureHints = java.util.Map.of();

    static java.util.Map<Long, int[]> latestFixtureHints() { return lastFixtureHints; }

    private final SnapshotRegion region;
    private final LevelLightEngine engine;

    private SnapshotBlockLight(SnapshotRegion region, LevelLightEngine engine) {
        this.region = region;
        this.engine = engine;
    }

    static SnapshotBlockLight rebuild(SnapshotRegion region) {
        return rebuild(region, region.columns(), java.util.Map.of());
    }

    // Experiment: full-height native rebuild of a smaller lighting domain.
    static SnapshotBlockLight rebuildNear(SnapshotRegion region) {
        return rebuildNear(region, java.util.Map.of());
    }

    static SnapshotBlockLight rebuildNear(SnapshotRegion region, java.util.Map<Long, int[]> skyHints) {
        var root = region.destination().corner();
        var columns = new java.util.HashSet<Long>();
        for (long key : region.columns()) {
            ChunkPos column = ChunkPos.unpack(key);
            if (Math.abs(column.x() - (root.getX() >> 4)) <= 2
                    && Math.abs(column.z() - (root.getZ() >> 4)) <= 2) columns.add(key);
        }
        return rebuild(region, columns, skyHints);
    }

    private static SnapshotBlockLight rebuild(SnapshotRegion region, java.util.Set<Long> columns,
                                              java.util.Map<Long, int[]> skyHints) {
        long started = System.nanoTime();
        boolean skylight = region.hasSkyLight();
        if (!skyHints.isEmpty()) lastFixtureHints = skyHints;
        var source = new Source(region, skylight, columns, skyHints);
        long sourcesReady = System.nanoTime();
        var engine = new LevelLightEngine(source, true, skylight);
        for (long key : columns) {
            ChunkPos chunk = ChunkPos.unpack(key);
            for (int section = source.getMinSectionY(); section < source.getMaxSectionY(); section++) {
                if (region.hasSection(chunk.x(), section, chunk.z())) {
                    engine.updateSectionStatus(SectionPos.of(chunk, section), false);
                }
            }
        }
        engine.runLightUpdates();
        long initialized = System.nanoTime();
        for (long key : columns) {
            engine.propagateLightSources(ChunkPos.unpack(key));
        }
        long seeded = System.nanoTime();
        // Native light work is synchronous here; call this only on the preview worker.
        for (int i = 0; engine.hasLightWork(); i++) {
            if (i == 32) throw new IllegalStateException("Snapshot block-light propagation did not converge");
            engine.runLightUpdates();
        }
        if (Boolean.getBoolean("clientSidePortals.testTurnbackOnly"))
            org.slf4j.LoggerFactory.getLogger("client_side_portals").info(
                    "Detached light columns={} source={}us init={}us seed={}us propagate={}us",
                    columns.size(), (sourcesReady - started) / 1000, (initialized - sourcesReady) / 1000,
                    (seeded - initialized) / 1000, (System.nanoTime() - seeded) / 1000);
        return new SnapshotBlockLight(region, engine);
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
            this(region, skylight, region.columns(), java.util.Map.of());
        }

        Source(SnapshotRegion region, boolean skylight, java.util.Set<Long> domain,
               java.util.Map<Long, int[]> skyHints) {
            this.region = region;
            if (skylight && skyHints.isEmpty() && domain.size() < region.columns().size()
                    && Boolean.getBoolean("clientSidePortals.testTurnbackOnly")) {
                // Fixture only: each height scan owns its own mutable positions and light sources.
                // The engine's propagation still runs serially after all columns are prepared.
                var ordered = new java.util.ArrayList<>(domain);
                var build = new java.util.ArrayList<java.util.concurrent.CompletableFuture<java.util.Map<Long, Column>>>();
                for (int lane = 0; lane < 3; lane++) {
                    final int start = lane;
                    build.add(java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                        var part = new java.util.HashMap<Long, Column>();
                        for (int i = start; i < ordered.size(); i += 3) {
                            long key = ordered.get(i);
                            part.put(key, new Column(ChunkPos.unpack(key), true, true, null));
                        }
                        return part;
                    }, SKY_COLUMNS));
                }
                for (var part : build) columns.putAll(part.join());
            } else for (long key : domain) {
                columns.put(key, new Column(ChunkPos.unpack(key), skylight, !skyHints.isEmpty(), skyHints.get(key)));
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

            Column(ChunkPos pos, boolean skylight, boolean fastScan, int[] copied) {
                this.pos = pos;
                if (skylight && copied != null && copied.length == 256
                        && java.util.Arrays.stream(copied).allMatch(y -> y == ChunkSkyLightSources.NEGATIVE_INFINITY
                                || (y >= getMinY() && y <= getMinY() + getHeight()))) {
                    var data = copied.clone();
                    final int highest = java.util.Arrays.stream(data).max().orElse(ChunkSkyLightSources.NEGATIVE_INFINITY);
                    sky = new ChunkSkyLightSources(this) {
                        @Override public int getLowestSourceY(int x, int z) { return data[x * 16 + z]; }
                        @Override public int getHighestLowestSourceY() { return highest; }
                    };
                    return;
                }
                sky = new ChunkSkyLightSources(this);
                if (!skylight) return;

                // ChunkSkyLightSources.update uses local x/z. Its native occlusion logic receives
                // a local-coordinate view, backed by the snapshot at this column's exact origin.
                int worldX = pos.x() * 16, worldZ = pos.z() * 16;
                var lookup = fastScan ? region.scanColumn(pos.x(), pos.z()) : null;
                BlockGetter local = new BlockGetter() {
                    private final BlockPos.MutableBlockPos world = new BlockPos.MutableBlockPos();
                    @Override public int getHeight() { return Column.this.getHeight(); }
                    @Override public int getMinY() { return Column.this.getMinY(); }
                    @Override public BlockEntity getBlockEntity(BlockPos p) { return null; }
                    @Override public BlockState getBlockState(BlockPos p) {
                        if (p.getY() < getMinY() || p.getY() >= getMinY() + getHeight()) {
                            return Blocks.AIR.defaultBlockState();
                        }
                        return lookup == null
                                ? Column.this.getBlockState(world.set(worldX + p.getX(), p.getY(), worldZ + p.getZ()))
                                : lookup.apply(p);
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
