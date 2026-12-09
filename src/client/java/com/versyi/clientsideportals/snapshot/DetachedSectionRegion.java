package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCopy;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

/** Native section meshing input backed by saved terrain instead of the active world. */
final class DetachedSectionRegion extends RenderSectionRegion {
    private final SnapshotRegion snapshot;
    private final SnapshotBlockLight light;
    private final Registry<Biome> biomeRegistry;
    private final java.util.Map<Identifier, java.util.Optional<Biome>> resolvedBiomes = new java.util.HashMap<>();

    DetachedSectionRegion(ClientLevel clientLevel, SnapshotRegion snapshot, SnapshotBlockLight light) {
        // The vanilla constructor reads client metadata; none of its stored level getters are used.
        super(clientLevel, 0, 0, 0, new SectionCopy[0]);
        this.snapshot = snapshot;
        this.light = light;
        this.biomeRegistry = clientLevel.registryAccess().lookupOrThrow(Registries.BIOME);
    }

    void forEachSectionState(net.minecraft.core.SectionPos section, java.util.function.Consumer<BlockState> each) {
        snapshot.forEachSectionState(section, each);
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        BlockState state = snapshot.blockState(pos).orElseGet(Blocks.AIR::defaultBlockState);
        var opening = snapshot.destination();
        // Only the linked exit's vanilla film is replaced. Leave its obsidian
        // frame and any unrelated captured portals untouched.
        if (opening != null && state.is(Blocks.NETHER_PORTAL) && opening.contains(pos)) {
            return Blocks.AIR.defaultBlockState();
        }
        return state;
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    @Override
    public CardinalLighting cardinalLighting() {
        return snapshot.destinationDimension().equals("minecraft:the_nether")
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
        Identifier key = snapshot.biomeAt(pos);
        if (key == null) return -1; // Old snapshots never substitute the active world's tint.
        return resolvedBiomes.computeIfAbsent(key, id -> biomeRegistry.get(id).map(it -> it.value()))
                .map(biome -> resolver.getColor(biome, pos.getX(), pos.getZ())).orElse(-1);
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
