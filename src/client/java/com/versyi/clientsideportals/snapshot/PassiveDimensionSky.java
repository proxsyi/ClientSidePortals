package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.dimension.DimensionVisualRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.clock.ClockInstance;
import net.minecraft.world.clock.ClockManager;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;

/** Detached celestial attributes from synchronized destination timelines. Never borrows the host sky. */
final class PassiveDimensionSky {
    private final ResourceKey<Level> destination;
    private DimensionType selectedType;
    private ResourceKey<WorldClock> builtClock;

    PassiveDimensionSky(ResourceKey<Level> destination) {
        this.destination = destination;
    }

    private ClientPacketListener listener;
    private EnvironmentAttributeSystem sky;
    private ClockInstance selectedClock;
    private long lastClockTick = Long.MIN_VALUE;

    SnapshotAtmosphere sample(Minecraft client, SnapshotAtmosphere saved, Float rain) {
        var active = client.getConnection();
        var observations = PassiveDestinationUpdates.current(client);
        if (active == null || observations == null || saved.celestials() == null) return saved;
        var reading = observations.clockFor(destination, DimensionVisualRegistry.sharesStockNamedClock(active.serverBrand()));
        if (reading == null) return saved;
        var nativeType = observations.typeFor(destination);
        // Preserve the existing filtered named-clock behavior for vanilla and
        // ordinary Fabric when the stock Overworld hasn't been visited yet.
        if (nativeType == null && destination.equals(Level.OVERWORLD) && reading.stockShared())
            nativeType = active.registryAccess().lookupOrThrow(Registries.DIMENSION_TYPE)
                    .get(BuiltinDimensionTypes.OVERWORLD).map(holder -> holder.value()).orElse(null);
        if (nativeType == null) return saved;
        selectedClock = reading.stockShared() ? active.clockManager().getInstance(reading.clock())
                : new ObservedClock(reading.state());
        if (listener != active || selectedType != nativeType || !reading.key().equals(builtClock)) {
            listener = active;
            selectedType = nativeType;
            builtClock = reading.key();
            var builder = EnvironmentAttributeSystem.builder().addConstantLayer(nativeType.attributes());
            ClockManager clock = ignored -> selectedClock;
            var timelines = nativeType.timelines().stream()
                    .filter(timeline -> timeline.value().clock().is(reading.key())).toList();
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
