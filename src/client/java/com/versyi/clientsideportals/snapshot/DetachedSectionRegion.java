package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCopy;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

/** Native section meshing input backed by saved terrain instead of the active world. */
final class DetachedSectionRegion extends RenderSectionRegion {
    private final SnapshotRegion snapshot;
    private final SnapshotBlockLight light;

    DetachedSectionRegion(ClientLevel clientLevel, SnapshotRegion snapshot, SnapshotBlockLight light) {
        // The vanilla constructor reads client metadata; none of its stored level getters are used.
        super(clientLevel, 0, 0, 0, new SectionCopy[0]);
        this.snapshot = snapshot;
        this.light = light;
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        return snapshot.blockState(pos).orElseGet(Blocks.AIR::defaultBlockState);
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Override
    public CardinalLighting cardinalLighting() {
        return snapshot.destination().dimension().equals("minecraft:the_nether")
                ? CardinalLighting.NETHER : CardinalLighting.DEFAULT;
    }

    @Override
    public LevelLightEngine getLightEngine() {
        return light.engine();
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return null; // Do not instantiate or tick block entities from snapshots.
    }

    @Override
    public int getBlockTint(BlockPos pos, ColorResolver resolver) {
        return -1; // Biomes are not captured yet. Never substitute the active world's tint.
    }

    @Override
    public int getMinY() {
        return snapshot.minBlockY();
    }

    @Override
    public int getHeight() {
        return snapshot.height();
    }
}
