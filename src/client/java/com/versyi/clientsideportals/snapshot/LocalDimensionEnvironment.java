package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.dimension.DimensionVisualRegistry;
import com.versyi.clientsideportals.dimension.DimensionVisualRegistry.WeatherScope;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.attribute.EnvironmentAttributeMap;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.attribute.GaussianSampler;
import net.minecraft.world.attribute.SpatialAttributeInterpolator;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;

/** Read only the registry-matched destination in a private integrated game; no chunk tickets. */
final class LocalDimensionEnvironment {
    private static final long SAMPLE_INTERVAL_NS = 200_000_000L;
    private final SnapshotRegion snapshot;
    private final ResourceKey<Level> destination;
    // Client only.
    private long lastRequestNs;
    private IntegratedServer server;
    private boolean requested;
    // Server only. Reuse the biome blend while the camera is stationary; native time layers still advance.
    private final SpatialAttributeInterpolator biomes = new SpatialAttributeInterpolator();
    private final Map<Identifier, EnvironmentAttributeMap> resolvedBiomes = new HashMap<>();
    private Vec3 serverEye;
    private ServerLevel sampledLevel;
    private DimensionVisualRegistry.Profile sampledProfile;
    // Cross-thread publication contains only copied render attributes and the observed clock.
    private volatile Reply reply;
    private volatile boolean pending;
    private boolean loggedFailure;

    LocalDimensionEnvironment(SnapshotRegion snapshot, ResourceKey<Level> destination) {
        this.snapshot = snapshot;
        this.destination = destination;
    }

    Reading observe(Minecraft client, Vec3 eye, long now) {
        var current = client.getSingleplayerServer();
        if (current == null || current.isPublished()) return null;
        if (server != current) {
            server = current;
            requested = false;
        }
        if (!pending && (!requested || now - lastRequestNs >= SAMPLE_INTERVAL_NS)) {
            requested = true;
            lastRequestNs = now;
            pending = true;
            current.execute(() -> {
                try {
                    if (!current.isPublished()) {
                        var world = current.getLevel(destination);
                        reply = new Reply(current, world == null ? null : sample(world, eye));
                    }
                } catch (RuntimeException failure) {
                    if (!loggedFailure) {
                        LoggerFactory.getLogger("client_side_portals").warn("Could not update the detached destination climate", failure);
                        loggedFailure = true;
                    }
                } finally {
                    pending = false;
                }
            });
        }
        var done = reply;
        return done != null && done.server == current ? done.reading : null;
    }

    private Reading sample(ServerLevel world, Vec3 eye) {
        if (sampledLevel != world) {
            sampledLevel = world;
            sampledProfile = DimensionVisualRegistry.observed(world);
            resolvedBiomes.clear();
            serverEye = null;
        }
        var profile = sampledProfile;
        if (!profile.hasTime() && !profile.hasWeather()) return null;
        if (!eye.equals(serverEye)) {
            var lookup = world.registryAccess().lookupOrThrow(Registries.BIOME);
            var pos = new BlockPos.MutableBlockPos();
            biomes.clear();
            GaussianSampler.sample(eye.scale(0.25), (x, y, z) -> {
                var id = snapshot.biomeAt(pos.set(x << 2, y << 2, z << 2));
                if (id != null) {
                    var saved = resolvedBiomes.computeIfAbsent(id, key -> lookup.get(key)
                            .map(holder -> holder.value().getAttributes()).orElse(EnvironmentAttributeMap.EMPTY));
                    if (saved != EnvironmentAttributeMap.EMPTY) return saved;
                }
                // Vanilla getNoiseBiome looks up existing BIOMES chunks with load=false and
                // otherwise uses its uncached biome resolver. Never add a destination ticket.
                return world.getNoiseBiome(x, y, z).value().getAttributes();
            }, biomes::accumulate);
            serverEye = eye;
        }
        var env = world.environmentAttributes();
        var sky = env.getValue(EnvironmentAttributes.SKY_COLOR, eye, biomes);
        var rawFog = env.getValue(EnvironmentAttributes.FOG_COLOR, eye, biomes);
        float start = env.getValue(EnvironmentAttributes.FOG_START_DISTANCE, eye, biomes);
        float end = env.getValue(EnvironmentAttributes.FOG_END_DISTANCE, eye, biomes);
        float skyFogEnd = env.getValue(EnvironmentAttributes.SKY_FOG_END_DISTANCE, eye, biomes);
        var lighting = new SnapshotLighting(env.getValue(EnvironmentAttributes.SKY_LIGHT_FACTOR, eye, biomes),
                env.getValue(EnvironmentAttributes.BLOCK_LIGHT_TINT, eye, biomes),
                env.getValue(EnvironmentAttributes.SKY_LIGHT_COLOR, eye, biomes),
                env.getValue(EnvironmentAttributes.AMBIENT_LIGHT_COLOR, eye, biomes));
        var box = world.dimensionType().skybox();
        var celestial = box == Skybox.OVERWORLD ? new SnapshotCelestials(
                env.getValue(EnvironmentAttributes.SUN_ANGLE, eye, biomes),
                env.getValue(EnvironmentAttributes.MOON_ANGLE, eye, biomes),
                env.getValue(EnvironmentAttributes.STAR_ANGLE, eye, biomes),
                env.getValue(EnvironmentAttributes.MOON_PHASE, eye, biomes),
                profile.hasWeather() ? 1 - world.getRainLevel(1) : 1,
                env.getValue(EnvironmentAttributes.STAR_BRIGHTNESS, eye, biomes),
                env.getValue(EnvironmentAttributes.SUNRISE_SUNSET_COLOR, eye, biomes)) : null;
        long clockTime = profile.clock().flatMap(key -> world.registryAccess().get(key))
                .map(clock -> world.clockManager().getInstance(clock).totalTicks()).orElse(0L);
        // Keep stock Overworld intensity behavior unchanged. A configured custom
        // destination may use its private integrated level's actual intensity,
        // but never the level the player is currently looking from.
        Float rain = profile.weatherScope() == WeatherScope.OBSERVED_DESTINATION ? world.getRainLevel(1) : null;
        return new Reading(clockTime,
                new SnapshotAtmosphere(box, sky, rawFog, start, end, celestial), skyFogEnd, lighting, rain);
    }

    record Reading(long clockTime, SnapshotAtmosphere rawAtmosphere, float skyFogEnd, SnapshotLighting lighting,
                   Float observedRain) {
        SnapshotAtmosphere atmosphere(int renderDistance) {
            var raw = rawAtmosphere;
            return new SnapshotAtmosphere(raw.skybox(), raw.skyColor(),
                    SnapshotNetherFog.blendSky(raw.fogColor(), raw.skyColor(), skyFogEnd, renderDistance),
                    raw.fogStart(), raw.fogEnd(), raw.celestials());
        }
    }

    private record Reply(IntegratedServer server, Reading reading) {}
}
