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

/** Runs Minecraft's native block-light engine against detached snapshot data, never live chunks. */
final class SnapshotBlockLight {
    private final SnapshotRegion region;
    private final LevelLightEngine engine;

    private SnapshotBlockLight(SnapshotRegion region, LevelLightEngine engine) {
        this.region = region;
        this.engine = engine;
    }

    static SnapshotBlockLight rebuild(SnapshotRegion region) {
        var source = new Source(region);
        var engine = new LevelLightEngine(source, true, false);
        for (long key : region.columns()) {
            ChunkPos chunk = ChunkPos.unpack(key);
            for (int section = source.getMinSectionY(); section < source.getMaxSectionY(); section++) {
                if (region.hasSection(chunk.x(), section, chunk.z())) {
                    engine.updateSectionStatus(SectionPos.of(chunk, section), false);
                }
            }
        }
        for (long key : region.columns()) {
            engine.propagateLightSources(ChunkPos.unpack(key));
        }
        // Native light work is synchronous here; call this only on the preview worker.
        for (int i = 0; engine.hasLightWork(); i++) {
            if (i == 32) throw new IllegalStateException("Snapshot block-light propagation did not converge");
            engine.runLightUpdates();
        }
        return new SnapshotBlockLight(region, engine);
    }

    LevelLightEngine engine() {
        return engine;
    }

    OptionalInt at(BlockPos pos) {
        if (region.blockState(pos).isEmpty()) return OptionalInt.empty();
        return OptionalInt.of(engine.getLayerListener(LightLayer.BLOCK).getLightValue(pos));
    }

    private static final class Source implements LightChunkGetter, BlockGetter {
        private final SnapshotRegion region;
        private final Map<Long, Column> columns = new HashMap<>();

        Source(SnapshotRegion region) {
            this.region = region;
            for (long key : region.columns()) {
                columns.put(key, new Column(ChunkPos.unpack(key)));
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

            Column(ChunkPos pos) { this.pos = pos; }
            @Override public int getHeight() { return Source.this.getHeight(); }
            @Override public int getMinY() { return Source.this.getMinY(); }
            @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
            @Override public BlockState getBlockState(BlockPos pos) { return Source.this.getBlockState(pos); }
            @Override public FluidState getFluidState(BlockPos pos) { return Source.this.getFluidState(pos); }
            @Override public ChunkSkyLightSources getSkyLightSources() {
                throw new UnsupportedOperationException("Sky light is not modelled by the block-light adapter");
            }
            @Override public void findBlockLightSources(BiConsumer<BlockPos, BlockState> sink) {
                region.findBlockLightSources(pos.x(), pos.z(), sink);
            }
        }
    }
}
