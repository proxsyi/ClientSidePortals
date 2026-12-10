package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.dimension.DimensionVisualRegistry;
import com.versyi.clientsideportals.dimension.DimensionVisualRegistry.Profile;
import com.versyi.clientsideportals.dimension.DimensionVisualRegistry.TimeScope;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.clock.ClockNetworkState;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;

import java.util.LinkedHashMap;
import java.util.WeakHashMap;

/** Ordinary clientbound observations. A reconnect starts empty; nothing here sends packets. */
public final class PassiveDestinationUpdates {
    // Client thread only. Values do not retain the listener.
    private static final WeakHashMap<ClientPacketListener, Observations> CONNECTIONS = new WeakHashMap<>();

    private PassiveDestinationUpdates() {}

    public static void login(ClientPacketListener listener, long seed) {
        CONNECTIONS.put(listener, new Observations());
        visit(listener, seed);
    }

    public static void visit(ClientPacketListener listener, long seed) {
        var observations = CONNECTIONS.get(listener);
        var level = listener.getLevel();
        if (observations != null && level != null)
            observations.visit(DimensionVisualRegistry.observed(level), level.dimensionType(), seed);
    }

    public static void clock(ClientPacketListener listener, ClientboundSetTimePacket packet) {
        var observations = CONNECTIONS.get(listener);
        var level = listener.getLevel();
        if (observations == null || level == null) return;
        packet.clockUpdates().forEach((holder, state) -> holder.unwrapKey()
                .ifPresent(key -> observations.clock(level.dimension(), key, holder, state)));
    }

    public static void weather(ClientPacketListener listener, ClientboundGameEventPacket packet) {
        var observations = CONNECTIONS.get(listener);
        var level = listener.getLevel();
        if (observations == null || level == null) return;
        var kind = packet.getEvent();
        var weather = kind == ClientboundGameEventPacket.START_RAINING ? WeatherEvent.START
                : kind == ClientboundGameEventPacket.STOP_RAINING ? WeatherEvent.STOP
                : kind == ClientboundGameEventPacket.RAIN_LEVEL_CHANGE ? WeatherEvent.RAIN
                : kind == ClientboundGameEventPacket.THUNDER_LEVEL_CHANGE ? WeatherEvent.THUNDER : null;
        if (weather != null) observations.weather(level.dimension(), weather, packet.getParam());
    }

    static Observations current(Minecraft client) {
        var listener = client.getConnection();
        return listener == null ? null : CONNECTIONS.get(listener);
    }

    enum WeatherEvent { START, STOP, RAIN, THUNDER }

    record WeatherHint(WeatherEvent kind, float value) {}

    record NamedClock(ResourceKey<WorldClock> key, Holder<WorldClock> clock, ClockNetworkState state,
                      ResourceKey<Level> source, boolean stockShared) {}

    static final class Observations {
        private static final int MAX_RECENT_DIMENSIONS = 24;
        private final LinkedHashMap<ResourceKey<Level>, Visit> visited = new LinkedHashMap<>(16, 0.75f, true);
        private NamedClock sharedOverworldClock;
        private WeatherHint unscoped;

        void visit(Profile profile, DimensionType type, long seed) {
            var old = visited.get(profile.dimension());
            if (old != null && old.seed == seed && old.type == type && old.profile.equals(profile)) return;
            if (old != null && profile.dimension().equals(Level.OVERWORLD)) {
                sharedOverworldClock = null;
                unscoped = null;
            }
            visited.put(profile.dimension(), new Visit(profile, type, seed));
            if (visited.size() > MAX_RECENT_DIMENSIONS) visited.pollFirstEntry();
        }

        void clock(ResourceKey<Level> source, ResourceKey<WorldClock> key,
                   Holder<WorldClock> holder, ClockNetworkState state) {
            if (!Float.isFinite(state.partialTick()) || !Float.isFinite(state.rate())) return;
            var scope = visited.get(source);
            if (scope != null && scope.profile.clock().filter(key::equals).isPresent())
                scope.clock = new NamedClock(key, holder, state, source, false);
            if (key.equals(WorldClocks.OVERWORLD))
                sharedOverworldClock = new NamedClock(key, holder, state, source, true);
        }

        NamedClock clockFor(ResourceKey<Level> destination, boolean stockShares) {
            var scope = visited.get(destination);
            if (destination.equals(Level.OVERWORLD) && stockShares
                    && (scope == null || scope.profile.timeScope() == TimeScope.STOCK_SHARED_NAMED))
                return sharedOverworldClock;
            return scope == null ? null : scope.clock;
        }

        DimensionType typeFor(ResourceKey<Level> destination) {
            var scope = visited.get(destination);
            return scope == null ? null : scope.type;
        }

        void weather(ResourceKey<Level> source, WeatherEvent kind, float value) {
            if (!Float.isFinite(value) || value < 0 || value > 1) return;
            var scope = visited.get(source);
            if (scope == null || !scope.profile.acceptsUnaddressedIntensityIn(source)) {
                unscoped = new WeatherHint(kind, value);
                return;
            }
            // START/STOP reset interpolation endpoints rather than reporting intensity.
            if (kind == WeatherEvent.RAIN) scope.rain = value;
            if (kind == WeatherEvent.THUNDER) scope.thunder = value;
        }

        Float rain(ResourceKey<Level> destination) {
            var scope = visited.get(destination);
            return scope == null ? null : scope.rain;
        }

        Float thunder(ResourceKey<Level> destination) {
            var scope = visited.get(destination);
            return scope == null ? null : scope.thunder;
        }

        WeatherHint unscoped() { return unscoped; }

        private static final class Visit {
            final Profile profile;
            final DimensionType type;
            final long seed;
            NamedClock clock;
            Float rain;
            Float thunder;

            Visit(Profile profile, DimensionType type, long seed) {
                this.profile = profile;
                this.type = type;
                this.seed = seed;
            }
        }
    }
}
