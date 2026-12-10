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
    static final double DISTANCE = 32; // Start exact preparation before the 20-block draw range.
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
    // Rapid returns must not queue behind a stale disk read or a previous large
    // capture. At most one new capture can wait behind the worker.
    private static final java.util.concurrent.ExecutorService CAPTURE_WORKER =
            new java.util.concurrent.ThreadPoolExecutor(1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(1), job -> {
                Thread thread = new Thread(job, "Client Side Portals fresh capture");
                thread.setDaemon(true);
                return thread;
            }, new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());
    private static final DistantPortalWarmup DISTANT_WARMUP = new DistantPortalWarmup();
    private static FreshCapture fresh;
    private static ReadyCapture ready;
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
        fresh = null;
        ready = null;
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
            fresh = null;
            ready = null;
            DISTANT_WARMUP.clear();
            return;
        }
        if (ready != null && (ready.request().level() != level || !ready.request().scope().equals(scope))) ready = null;
        if (fresh != null && (fresh.level() != level || !fresh.scope().equals(scope))) fresh = null;
        var next = sight(client, level, scope);
        if (wantedLevel != level || !java.util.Objects.equals(wanted, next)) {
            wantedLevel = level;
            wanted = next;
            retryTick = tick;
        }
        if (ready != null && next != null && ready.request().viewer().equals(next.opening())) {
            var captured = ready;
            ready = null;
            startFresh(client, captured);
            return;
        }
        if (next == null || busy || tick < retryTick || next.active(level)
                || (fresh != null && fresh.viewer().equals(next.opening()))) return;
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
            if (!next.equals(sight(client, level, scope))) return;
            if (next.opening() instanceof PortalOpening opening) DISTANT_WARMUP.confirm(scope, opening);
            try {
                prepared.start(client, level, () -> enabled && generation == started && client.level == level);
            } catch (RuntimeException e) {
                LOGGER.warn("Could not activate the cached portal preview", e);
            }
        }));
    }

    /** Use the exact scene just left once the destination opening has been confirmed. */
    static void publishCapture(PortalCacheScope scope, ClientLevel arrived, PortalOpening viewer,
                               PortalOpening source, NetherSnapshots.Capture data) {
        if (!enabled) return;
        Minecraft client = Minecraft.getInstance();
        long revision = ++generation; // A disk result started before this capture is stale.
        var request = new FreshCapture(scope, arrived, viewer, revision);
        fresh = request;
        ready = null;
        retryTick = 0;
        CompletableFuture.supplyAsync(() -> {
            try {
                return CachedPortalRoute.Nether.prepare(SnapshotRegion.fromCapture(source, data), viewer);
            } catch (IOException | RuntimeException failure) {
                throw new CompletionException(failure);
            }
        }, CAPTURE_WORKER).whenComplete((prepared, failure) -> client.execute(() -> {
            if (fresh != request || generation != request.revision()) return;
            fresh = null;
            if (!enabled || client.level != arrived || !scope.equals(PortalCacheScope.current(client))) return;
            if (failure != null) {
                LOGGER.debug("Fresh crossing unavailable; falling back to the verified cache", failure);
                return;
            }
            if (PortalOpening.at(arrived, viewer.corner()).filter(viewer::equals).isEmpty()) return;
            DISTANT_WARMUP.confirm(scope, viewer);
            var confirmed = new ReadyCapture(request, prepared);
            var look = sight(client, arrived, scope);
            if (look != null && viewer.equals(look.opening())) startFresh(client, confirmed);
            else ready = confirmed; // Looking away during preparation need not discard the freshly captured terrain.
        }));
    }

    private static void startFresh(Minecraft client, ReadyCapture readyCapture) {
        try {
            var request = readyCapture.request();
            readyCapture.prepared().start(client, request.level(),
                    () -> enabled && generation == request.revision() && client.level == request.level());
        } catch (RuntimeException ex) {
            LOGGER.warn("Could not activate the fresh crossing preview", ex);
        }
    }

    private record ReadyCapture(FreshCapture request, CachedPortalRoute.Activation prepared) {}
    private record FreshCapture(PortalCacheScope scope, ClientLevel level, PortalOpening viewer, long revision) {}

    private static CachedPortalRoute.Sighting<?> sight(Minecraft client, ClientLevel level, PortalCacheScope scope) {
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
        var nearby = PortalOpening.nearPlayer(level, client.player.getBoundingBox(), NEARBY_WARMUP)
                .flatMap(opening -> CachedPortalRoute.NETHER.sight(level, opening.corner(), eye));
        if (nearby.isPresent()) return nearby.get();
        // Keep a bounded list of links already confirmed in this session. An
        // unloaded or changed source never becomes a speculative route, and a
        // directly seen portal always has priority over an offscreen one.
        return DISTANT_WARMUP.sighting(scope, level, eye);
    }

    private record RayHit(CachedPortalRoute<?> route, BlockPos pos) {}
}
