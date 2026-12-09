package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;

/** Finds a visible loaded portal in the local world and lazily prepares its confirmed cache. */
final class AutomaticPreviews {
    private static final Logger LOGGER = LoggerFactory.getLogger("client_side_portals");
    private static final double DISTANCE = 20;
    private static final double NEARBY_WARMUP = 5;
    private static final RayHit OCCLUDED = new RayHit(null, null);
    private static final float[][] SAMPLES = {
            {0, 0}, {-0.4f, 0}, {0.4f, 0}, {0, -0.4f}, {0, 0.4f},
            {-0.4f, -0.4f}, {-0.4f, 0.4f}, {0.4f, -0.4f}, {0.4f, 0.4f},
            {-0.8f, 0}, {0.8f, 0}, {0, -0.8f}, {0, 0.8f},
            {-0.8f, -0.8f}, {-0.8f, 0.8f}, {0.8f, -0.8f}, {0.8f, 0.8f}
    };
    private static final java.util.concurrent.ExecutorService WORKER = Executors.newSingleThreadExecutor(job -> {
        Thread thread = new Thread(job, "Client Side Portals preview reader");
        thread.setDaemon(true);
        return thread;
    });
    private static boolean enabled = true;
    private static boolean busy;
    private static CachedPortalRoute.Sighting<?> wanted;
    private static ClientLevel wantedLevel;
    private static long tick;
    private static long retryTick;
    private static long generation;

    private AutomaticPreviews() {}

    static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(AutomaticPreviews::tick);
    }

    static void enable(boolean on) {
        enabled = on;
        wanted = null;
        wantedLevel = null;
        generation++;
        retryTick = 0;
    }

    private static void tick(Minecraft client) {
        if (++tick % 4 != 0 || !enabled) return;
        ClientLevel level = client.level;
        var scope = PortalCacheScope.current(client);
        if (level == null || scope == null || client.player == null) {
            wanted = null;
            wantedLevel = null;
            return;
        }
        var next = sight(client, level);
        if (wantedLevel != level || !java.util.Objects.equals(wanted, next)) {
            wantedLevel = level;
            wanted = next;
            retryTick = tick;
        }
        if (next == null || busy || tick < retryTick || next.active(level)) return;
        retryTick = tick + 60;

        var directory = scope.directory();
        var paletteCodec = PalettedContainer.codecRW(BlockState.CODEC,
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
        long started = generation;
        busy = true;
        CompletableFuture.supplyAsync(() -> {
            try {
                return next.prepare(directory, paletteCodec);
            } catch (IOException | RuntimeException e) {
                throw new CompletionException(e);
            }
        }, WORKER).whenComplete((prepared, failure) -> client.execute(() -> {
            busy = false;
            if (!enabled || started != generation || !next.equals(wanted) || client.level != level
                    || !scope.equals(PortalCacheScope.current(client))) return;
            if (failure != null) {
                LOGGER.debug("Portal cache unavailable; keeping vanilla", failure);
                return;
            }
            if (prepared == null) return;
            if (!next.equals(sight(client, level))) return;
            try {
                prepared.start(client, level);
            } catch (RuntimeException e) {
                LOGGER.warn("Could not activate the cached portal preview", e);
            }
        }));
    }

    private static CachedPortalRoute.Sighting<?> sight(Minecraft client, ClientLevel level) {
        var camera = client.gameRenderer.mainCamera();
        if (camera == null) return null;
        Vec3 eye = camera.position();
        var inverse = camera.getViewRotationProjectionMatrix(new Matrix4f()).invert();
        for (float[] sample : SAMPLES) {
            var far = new Vector4f(sample[0], sample[1], 0.01f, 1f).mul(inverse);
            Vec3 direction = new Vec3(far.x, far.y, far.z).normalize();
            if (direction.lengthSqr() < 0.5 || !Double.isFinite(direction.lengthSqr())) continue;
            RayHit result = BlockGetter.traverseBlocks(eye, eye.add(direction.scale(DISTANCE)), level,
                    (world, pos) -> {
                        if (!world.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return OCCLUDED;
                        var state = world.getBlockState(pos);
                        for (var route : CachedPortalRoute.VANILLA)
                            if (route.matches(state)) return new RayHit(route, pos.immutable());
                        return state.isSolidRender() ? OCCLUDED : null;
                    }, ignored -> OCCLUDED);
            if (result.route != null) {
                var sighting = result.route.sight(level, result.pos, eye);
                if (sighting.isPresent()) return sighting.get();
            }
        }
        // Read and warm a close loaded Nether opening before a turn exposes it.
        // Prefer the actual view above; no fog/geometry is drawn on this fallback.
        return PortalOpening.nearPlayer(level, client.player.getBoundingBox(), NEARBY_WARMUP)
                .flatMap(opening -> CachedPortalRoute.VANILLA.getFirst().sight(level, opening.corner(), eye))
                .orElse(null);
    }

    private record RayHit(CachedPortalRoute<?> route, BlockPos pos) {}
}
