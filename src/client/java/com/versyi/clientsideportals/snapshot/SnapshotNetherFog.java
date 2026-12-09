package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributeMap;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.attribute.GaussianSampler;
import net.minecraft.world.attribute.SpatialAttributeInterpolator;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;

import java.util.HashMap;
import java.util.Map;

/** Air-only Nether atmosphere evaluated at the detached eye from saved biome cells. */
final class SnapshotNetherFog {
    private final SnapshotRegion snapshot;
    private final Registry<Biome> biomes;
    private final EnvironmentAttributeMap dimension;
    private final EnvironmentAttributeMap missingBiome;
    private final SpatialAttributeInterpolator interpolation = new SpatialAttributeInterpolator();
    private final BlockPos.MutableBlockPos samplePos = new BlockPos.MutableBlockPos();
    private final Map<Identifier, EnvironmentAttributeMap> resolvedBiomes = new HashMap<>();
    private Vec3 lastEye;
    private int lastRenderDistance;
    private SnapshotAtmosphere lastAtmosphere;

    private SnapshotNetherFog(SnapshotRegion snapshot, Registry<Biome> biomes, EnvironmentAttributeMap dimension) {
        this.snapshot = snapshot;
        this.biomes = biomes;
        this.dimension = dimension;
        var fallback = snapshot.atmosphere();
        // Empty or omitted cells may fall inside the sample kernel (especially at
        // the edge of coverage). Use their saved local atmosphere, not the host biome.
        this.missingBiome = EnvironmentAttributeMap.builder()
                .set(EnvironmentAttributes.FOG_COLOR, fallback.fogColor())
                .set(EnvironmentAttributes.SKY_COLOR, fallback.skyColor())
                .set(EnvironmentAttributes.FOG_START_DISTANCE, fallback.fogStart())
                .set(EnvironmentAttributes.FOG_END_DISTANCE, fallback.fogEnd())
                .build();
    }

    static SnapshotNetherFog create(ClientLevel level, SnapshotRegion snapshot) {
        if (!snapshot.destinationDimension().equals("minecraft:the_nether")) return null;
        var registries = level.registryAccess();
        var dimension = registries.lookupOrThrow(Registries.DIMENSION_TYPE).get(BuiltinDimensionTypes.NETHER);
        return dimension.map(holder -> new SnapshotNetherFog(snapshot, registries.lookupOrThrow(Registries.BIOME),
                holder.value().attributes())).orElse(null);
    }

    SnapshotAtmosphere at(Vec3 destinationEye, int renderDistance) {
        if (renderDistance == lastRenderDistance && destinationEye.equals(lastEye)) return lastAtmosphere;
        blendBiomes(destinationEye, this::biomeAt, interpolation);

        var fogAttribute = EnvironmentAttributes.FOG_COLOR;
        var skyAttribute = EnvironmentAttributes.SKY_COLOR;
        var startAttribute = EnvironmentAttributes.FOG_START_DISTANCE;
        var endAttribute = EnvironmentAttributes.FOG_END_DISTANCE;
        var skyEndAttribute = EnvironmentAttributes.SKY_FOG_END_DISTANCE;
        var sky = interpolation.applyAttributeLayer(skyAttribute, dimension.applyModifier(skyAttribute, skyAttribute.defaultValue()));
        var fog = interpolation.applyAttributeLayer(fogAttribute, dimension.applyModifier(fogAttribute, fogAttribute.defaultValue()));
        float start = interpolation.applyAttributeLayer(startAttribute,
                dimension.applyModifier(startAttribute, startAttribute.defaultValue()));
        float end = interpolation.applyAttributeLayer(endAttribute,
                dimension.applyModifier(endAttribute, endAttribute.defaultValue()));
        float skyEnd = interpolation.applyAttributeLayer(skyEndAttribute,
                dimension.applyModifier(skyEndAttribute, skyEndAttribute.defaultValue()));

        lastEye = destinationEye;
        lastRenderDistance = renderDistance;
        lastAtmosphere = new SnapshotAtmosphere(snapshot.atmosphere().skybox(), sky,
                blendSky(fog, sky, skyEnd, renderDistance), start, end);
        return lastAtmosphere;
    }

    static void blendBiomes(Vec3 destinationEye, GaussianSampler.Sampler<EnvironmentAttributeMap> biomes,
                            SpatialAttributeInterpolator interpolation) {
        interpolation.clear();
        GaussianSampler.sample(destinationEye.scale(0.25), biomes, interpolation::accumulate);
    }

    // Native atmospheric fog blends the dry base color toward the sky more at shorter view distances.
    static Vector3fc blendSky(Vector3fc fog, Vector3fc sky, float skyEnd, int renderDistance) {
        float chunks = Math.min(skyEnd / 16f, renderDistance);
        float skyWeight = 1f - (float) Math.pow(Mth.clampedLerp(chunks / 32f, 0.25f, 1f), 0.25);
        return ARGB.srgbLerp(skyWeight, fog, sky);
    }

    private EnvironmentAttributeMap biomeAt(int quartX, int quartY, int quartZ) {
        samplePos.set(quartX << 2, quartY << 2, quartZ << 2);
        Identifier biome = snapshot.biomeAt(samplePos);
        return biome == null ? missingBiome : resolvedBiomes.computeIfAbsent(biome,
                id -> biomes.get(id).map(holder -> holder.value().getAttributes()).orElse(missingBiome));
    }
}
