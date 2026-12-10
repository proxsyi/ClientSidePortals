package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.network.protocol.game.ClientboundSetTimePacket;
import net.minecraft.world.clock.ClockNetworkState;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.level.Level;

import java.util.WeakHashMap;

/** Observations of ordinary clientbound packets, never a source of extra server traffic. */
public final class PassiveDestinationUpdates {
    // Client thread only. Values do not retain the listener; a reconnect starts empty.
    private static final WeakHashMap<ClientPacketListener, Observations> CONNECTIONS = new WeakHashMap<>();

    private PassiveDestinationUpdates() {}

    public static void login(ClientPacketListener listener, boolean overworld, long seed) {
        var observations = new Observations();
        observations.visit(overworld, seed);
        CONNECTIONS.put(listener, observations);
    }

    public static void visit(ClientPacketListener listener, boolean overworld, long seed) {
        var observations = CONNECTIONS.get(listener);
        if (observations != null) observations.visit(overworld, seed);
    }

    public static void clock(ClientPacketListener listener, ClientboundSetTimePacket packet) {
        var observations = CONNECTIONS.get(listener);
        var level = listener.getLevel();
        if (observations == null || level == null) return;
        boolean overworld = level.dimension().equals(Level.OVERWORLD);
        packet.clockUpdates().forEach((clock, state) -> {
            if (clock.is(WorldClocks.OVERWORLD)) observations.clock(clock, state, overworld);
        });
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
        if (weather != null)
            observations.weather(weather, packet.getParam(), level.dimension().equals(Level.OVERWORLD)
                    && level.canHaveWeather());
    }

    static Observations current(Minecraft client) {
        var listener = client.getConnection();
        return listener == null ? null : CONNECTIONS.get(listener);
    }

    static boolean sharesNamedClocks(String brand) {
        // A vanilla-compatible clock presentation, not an assertion about weather
        // or plugins. Unrecognized brands use the dimension-local observation only.
        return "vanilla".equals(brand) || "fabric".equals(brand);
    }

    enum WeatherEvent { START, STOP, RAIN, THUNDER }

    record WeatherHint(WeatherEvent kind, float value) {}

    record NamedClock(Holder<WorldClock> clock, ClockNetworkState state, boolean fromOverworld) {}

    static final class Observations {
        private Long overworldSeed;
        private NamedClock overworldClock;
        private NamedClock sharedClock;
        private Float rain;
        private Float thunder;
        private WeatherHint unscoped;

        void visit(boolean overworld, long seed) {
            if (!overworld) return;
            if (overworldSeed != null && overworldSeed != seed) {
                // This connection reached a different world behind the same dimension key.
                overworldClock = sharedClock = null;
                rain = thunder = null;
                unscoped = null;
            }
            overworldSeed = seed;
        }

        void clock(Holder<WorldClock> holder, ClockNetworkState state, boolean overworld) {
            if (!Float.isFinite(state.partialTick()) || !Float.isFinite(state.rate())) return;
            var update = new NamedClock(holder, state, overworld);
            if (overworld) overworldClock = update;
            sharedClock = update;
        }

        NamedClock overworldClock(boolean shared) { return shared ? sharedClock : overworldClock; }

        void weather(WeatherEvent kind, float value, boolean overworld) {
            if (!Float.isFinite(value) || value < 0 || value > 1) return;
            if (!overworld) {
                unscoped = new WeatherHint(kind, value);
                return;
            }
            // START/STOP reset native interpolation endpoints, not actual intensity;
            // only store the explicit strength packets for detached visuals.
            if (kind == WeatherEvent.RAIN) rain = value;
            if (kind == WeatherEvent.THUNDER) thunder = value;
        }

        Float rain() { return rain; }
        Float thunder() { return thunder; }
        WeatherHint unscoped() { return unscoped; }
    }
}
