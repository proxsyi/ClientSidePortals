package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCopy;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

/** Native section meshing input backed by saved terrain instead of the active world. */
final class DetachedSectionRegion extends RenderSectionRegion {
    private final SnapshotRegion snapshot;
    private final SnapshotBlockLight light;
    private static final int TINT_CACHE_LIMIT = 4096;
    private final Registry<Biome> biomeRegistry;
    private final BiomeManager destinationBiomes;
    private final int tintRadius;
    private final BlockPos.MutableBlockPos sampleBiomePos = new BlockPos.MutableBlockPos();
    private final java.util.Map<Identifier, java.util.Optional<Holder.Reference<Biome>>> resolvedBiomes =
            new java.util.HashMap<>();
    private final java.util.Map<ColorResolver, it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap> tintCache =
            new java.util.IdentityHashMap<>();

    DetachedSectionRegion(ClientLevel clientLevel, SnapshotRegion snapshot, SnapshotBlockLight light) {
        this(clientLevel, snapshot, light, Metadata.freeze(clientLevel));
    }

    record Metadata(Registry<Biome> biomeRegistry, BiomeManager baseBiomes, int tintRadius) {
        static Metadata freeze(ClientLevel level) {
            return new Metadata(level.registryAccess().lookupOrThrow(Registries.BIOME),
                    level.getBiomeManager(), Minecraft.getInstance().options.biomeBlendRadius().get());
        }
    }

    DetachedSectionRegion(ClientLevel clientLevel, SnapshotRegion snapshot, SnapshotBlockLight light, Metadata metadata) {
        // The vanilla constructor reads two level metadata references; none of its stored level getters are used.
        super(clientLevel, 0, 0, 0, new SectionCopy[0]);
        this.snapshot = snapshot;
        this.light = light;
        this.biomeRegistry = metadata.biomeRegistry();
        // The stock dimensions in this world's cache scope share the connection's
        // obfuscated biome-zoom seed. Supply ONLY captured destination biome cells.
        this.destinationBiomes = metadata.baseBiomes().withDifferentSource((x, y, z) ->
                resolveAt(sampleBiomePos.set(x << 2, y << 2, z << 2)));
        this.tintRadius = metadata.tintRadius();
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
        return snapshot.cardinalLightType().get();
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
        var cached = tintCache.computeIfAbsent(resolver, ignored -> new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap());
        // This wrapper is held by one meshing worker or one main-thread compiler.
        // Keep repeated grass/water vertex samples cheap, but bound its lifetime cache.
        long packed = pos.asLong();
        if (cached.containsKey(packed)) return cached.get(packed);
        if (cached.size() >= TINT_CACHE_LIMIT) cached.clear();
        int resolved = calculateTint(pos, resolver);
        cached.put(packed, resolved);
        return resolved;
    }

    private Holder<Biome> resolveAt(BlockPos pos) {
        Identifier key = snapshot.biomeAt(pos);
        return key == null ? null : resolvedBiomes.computeIfAbsent(key, biomeRegistry::get).orElse(null);
    }

    private Holder<Biome> biomeAt(int x, int y, int z) {
        return destinationBiomes.getBiome(x, y, z);
    }

    private int calculateTint(BlockPos pos, ColorResolver resolver) {
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        var center = biomeAt(x, y, z);
        if (center == null) center = resolveAt(pos);
        if (tintRadius == 0) return center == null ? -1 : resolver.getColor(center.value(), x, z);
        int red = 0, green = 0, blue = 0, count = 0;
        // Use the same native zoomed positions and box average as ClientLevel.
        // At a capture edge a missing neighbor uses the saved center biome, not
        // the source world. If the center is missing too, use the known cells.
        for (int dx = -tintRadius; dx <= tintRadius; dx++) {
            for (int dz = -tintRadius; dz <= tintRadius; dz++) {
                var biome = biomeAt(x + dx, y, z + dz);
                if (biome == null) biome = center;
                if (biome == null) continue;
                int color = resolver.getColor(biome.value(), x + dx, z + dz);
                red += ARGB.red(color);
                green += ARGB.green(color);
                blue += ARGB.blue(color);
                count++;
            }
        }
        return count == 0 ? -1 : ARGB.color(red / count, green / count, blue / count);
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
