package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.clock.ClockInstance;
import net.minecraft.world.clock.ClockManager;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;

/** Detached celestial attributes from synchronized destination timelines. Never borrows the host sky. */
final class PassiveOverworldSky {
    private ClientPacketListener listener;
    private EnvironmentAttributeSystem sky;
    private ClockInstance selectedClock;
    private long lastClockTick = Long.MIN_VALUE;

    SnapshotAtmosphere sample(Minecraft client, SnapshotAtmosphere saved, Float rain) {
        var active = client.getConnection();
        var observations = PassiveDestinationUpdates.current(client);
        if (active == null || observations == null || saved.celestials() == null) return saved;
        boolean shared = PassiveDestinationUpdates.sharesNamedClocks(active.serverBrand());
        var reading = observations.overworldClock(shared);
        if (reading == null) return saved;
        selectedClock = shared ? active.clockManager().getInstance(reading.clock())
                : new ObservedClock(reading.state());
        if (listener != active) {
            listener = active;
            var type = active.registryAccess().lookupOrThrow(Registries.DIMENSION_TYPE)
                    .get(BuiltinDimensionTypes.OVERWORLD).orElse(null);
            if (type == null) {
                sky = null;
                return saved;
            }
            var nativeType = type.value();
            var builder = EnvironmentAttributeSystem.builder().addConstantLayer(nativeType.attributes());
            ClockManager clock = ignored -> selectedClock;
            var timelines = nativeType.timelines().stream()
                    .filter(timeline -> timeline.value().clock().is(WorldClocks.OVERWORLD)).toList();
            timelines.forEach(timeline -> builder.addTimelineLayer(timeline, clock));
            sky = timelines.isEmpty() ? null : builder.build();
            lastClockTick = Long.MIN_VALUE;
        }
        if (sky == null) return saved;
        if (lastClockTick != selectedClock.totalTicks()) {
            lastClockTick = selectedClock.totalTicks();
            sky.invalidateTickCache();
        }
        // Use the cached destination palette/biomes and weather while the named
        // clock supplies only the native time-dependent celestial attributes.
        var celestial = new SnapshotCelestials(sky.getDimensionValue(EnvironmentAttributes.SUN_ANGLE),
                sky.getDimensionValue(EnvironmentAttributes.MOON_ANGLE),
                sky.getDimensionValue(EnvironmentAttributes.STAR_ANGLE),
                sky.getDimensionValue(EnvironmentAttributes.MOON_PHASE),
                rain == null ? saved.celestials().rainBrightness() : 1 - rain,
                sky.getDimensionValue(EnvironmentAttributes.STAR_BRIGHTNESS),
                sky.getDimensionValue(EnvironmentAttributes.SUNRISE_SUNSET_COLOR));
        return new SnapshotAtmosphere(saved.skybox(), saved.skyColor(), saved.fogColor(),
                saved.fogStart(), saved.fogEnd(), celestial);
    }

    private record ObservedClock(net.minecraft.world.clock.ClockNetworkState state) implements ClockInstance {
        @Override public long totalTicks() { return state.totalTicks(); }
        @Override public float partialTick() { return state.partialTick(); }
        @Override public float rate() { return state.rate(); }
        @Override public boolean isPaused() { return state.rate() == 0; }
    }
}
