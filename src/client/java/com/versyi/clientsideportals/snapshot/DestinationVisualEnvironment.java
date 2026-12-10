package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.dimension.DimensionVisualRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/** Resolves only detached visual inputs; shared rendering receives values, never provider policy. */
final class DestinationVisualEnvironment {
    private final ResourceKey<Level> destination;
    private final SnapshotRegion saved;
    private final SnapshotNetherFog fixedFog;
    private final LocalDimensionEnvironment local;
    private final PassiveDimensionSky passive;
    private LocalDimensionEnvironment.Reading reading;
    private LocalDimensionEnvironment.Reading blendedReading;
    private SnapshotAtmosphere blendedAtmosphere;
    private int blendedDistance;
    private SnapshotWeather renderedWeather;

    DestinationVisualEnvironment(ClientLevel source, SnapshotRegion saved) {
        this.saved = saved;
        destination = DimensionVisualRegistry.parse(saved.destinationDimension()).orElse(null);
        fixedFog = SnapshotNetherFog.create(source, saved);
        boolean eligible = destination != null && !DimensionVisualRegistry.fixedDry(destination);
        local = eligible ? new LocalDimensionEnvironment(saved, destination) : null;
        passive = eligible ? new PassiveDimensionSky(destination) : null;
        renderedWeather = saved.weather();
    }

    LocalDimensionEnvironment.Reading observe(Minecraft client, Vec3 eye, long now) {
        reading = local == null ? null : local.observe(client, eye, now);
        return reading;
    }

    SnapshotAtmosphere atmosphere(Minecraft client, Vec3 destinationEye, LocalDimensionEnvironment.Reading observed) {
        int distance = client.options.getEffectiveRenderDistance();
        if (observed != null) {
            if (observed != blendedReading || blendedDistance != distance) {
                blendedAtmosphere = observed.atmosphere(distance);
                blendedReading = observed;
                blendedDistance = distance;
            }
            return blendedAtmosphere;
        }
        if (passive != null && client.getSingleplayerServer() == null)
            return passive.sample(client, saved.atmosphere(), passiveRain(client));
        return fixedFog == null ? saved.atmosphere() : fixedFog.at(destinationEye, distance);
    }

    SnapshotWeather weather(Minecraft client) {
        if (!SnapshotWeather.enabled()) return SnapshotWeather.DRY;
        var baseline = saved.weather();
        if (baseline.columns().isEmpty()) return baseline;
        Float rain = reading == null ? passiveRain(client) : reading.observedRain();
        if (rain == null || !Float.isFinite(rain) || rain < 0 || rain > 1) return baseline;
        if (renderedWeather.strength() != rain) renderedWeather = baseline.withObservedStrength(rain);
        return renderedWeather;
    }

    private Float passiveRain(Minecraft client) {
        if (passive == null || client.getSingleplayerServer() != null) return null;
        var observation = PassiveDestinationUpdates.current(client);
        return observation == null ? null : observation.rain(destination);
    }
}
