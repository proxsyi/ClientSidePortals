package com.versyi.clientsideportals.dimension;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;

import java.util.Map;
import java.util.Optional;

/** Policy for attributable native visual inputs. This module never renders or requests server data. */
public final class DimensionVisualRegistry {
    public enum TimeScope { NONE, SOURCE_DIMENSION, STOCK_SHARED_NAMED }
    public enum WeatherScope { NONE, OBSERVED_DESTINATION, STOCK_OVERWORLD_PACKET }

    /** A live profile comes from the observed dimension and its native registered type. */
    public record Profile(ResourceKey<Level> dimension, Optional<ResourceKey<WorldClock>> clock,
                          TimeScope timeScope, WeatherScope weatherScope) {
        public boolean hasTime() { return timeScope != TimeScope.NONE; }
        public boolean hasWeather() { return weatherScope != WeatherScope.NONE; }
        public boolean acceptsUnaddressedIntensityIn(ResourceKey<Level> packetLevel) {
            // Vanilla weather events carry no world key. Do not promote a broadcast
            // while visiting a different (even weather-capable) custom dimension.
            return weatherScope == WeatherScope.STOCK_OVERWORLD_PACKET && dimension.equals(packetLevel);
        }
    }

    @FunctionalInterface
    private interface Provider {
        Profile from(ResourceKey<Level> level, Optional<ResourceKey<WorldClock>> nativeClock, boolean weather);
    }

    private static final Provider STATIC = (level, ignored, dry) ->
            new Profile(level, Optional.empty(), TimeScope.NONE, WeatherScope.NONE);
    private static final Provider OBSERVED = (level, clock, rain) -> new Profile(level, clock,
            clock.isPresent() ? TimeScope.SOURCE_DIMENSION : TimeScope.NONE,
            rain ? WeatherScope.OBSERVED_DESTINATION : WeatherScope.NONE);
    private static final Provider OVERWORLD = (level, clock, rain) -> new Profile(level, clock,
            clock.filter(WorldClocks.OVERWORLD::equals).isPresent() ? TimeScope.STOCK_SHARED_NAMED
                    : clock.isPresent() ? TimeScope.SOURCE_DIMENSION : TimeScope.NONE,
            rain ? WeatherScope.STOCK_OVERWORLD_PACKET : WeatherScope.NONE);

    private static final Map<ResourceKey<Level>, Provider> STOCK = Map.of(
            Level.OVERWORLD, OVERWORLD, Level.NETHER, STATIC, Level.END, STATIC);

    private DimensionVisualRegistry() {}

    public static Optional<ResourceKey<Level>> parse(String name) {
        if (name == null || !name.contains(":")) return Optional.empty();
        return Optional.ofNullable(Identifier.tryParse(name)).map(id -> ResourceKey.create(Registries.DIMENSION, id));
    }

    public static Profile observed(Level level) {
        return observed(level.dimension(), level.dimensionType(), level.canHaveWeather());
    }

    public static Profile observed(ResourceKey<Level> dimension, DimensionType type, boolean canHaveWeather) {
        // A native timeline can drive world fog or lighting even with a
        // non-Overworld skybox. The renderer decides which draw paths it has.
        var clock = !type.hasFixedTime()
                ? type.defaultClock().flatMap(Holder::unwrapKey)
                        .filter(key -> type.timelines().stream().anyMatch(timeline -> timeline.value().clock().is(key)))
                : Optional.<ResourceKey<WorldClock>>empty();
        return fromNativeFacts(dimension, clock, canHaveWeather);
    }

    /** Native facts have already validated attachment to this dimension and its sky timeline. */
    public static Profile fromNativeFacts(ResourceKey<Level> dimension, Optional<ResourceKey<WorldClock>> linkedClock,
                                          boolean canHaveWeather) {
        return STOCK.getOrDefault(dimension, OBSERVED).from(dimension, linkedClock, canHaveWeather);
    }

    /** Only the pinned vanilla/Fabric policy may use a stock named clock from a different source world. */
    public static boolean sharesStockNamedClock(String brand) {
        return "vanilla".equals(brand) || "fabric".equals(brand);
    }

    /** Exactly the two stock profiles known not to use precipitation in this client feature. */
    public static boolean fixedDry(ResourceKey<Level> dimension) {
        return STOCK.get(dimension) == STATIC;
    }
}
