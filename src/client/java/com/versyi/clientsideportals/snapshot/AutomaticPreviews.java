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
            }, (job, executor) -> {
                        var discarded = executor.getQueue().poll();
                        if (discarded instanceof CapturePreparation preparation) preparation.result.cancel(false);
                        if (!executor.isShutdown()) executor.execute(job);
                    });
    private static final DistantPortalWarmup DISTANT_WARMUP = new DistantPortalWarmup();
    private static FreshCapture fresh;
    private static boolean enabled = true;
    private static boolean busy;
    private static Observed wanted;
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
        wanted = null;
        wantedLevel = null;
        generation++;
        retryTick = 0;
        PreviewSession.stopDistant();
    }

    private static void tick(Minecraft client) {
        if (++tick % 4 != 0 || !enabled) return;
        ClientLevel level = client.level;
        var scope = PortalCacheScope.current(client);
        if (level == null || scope == null || client.player == null) {
            wanted = null;
            wantedLevel = null;
            fresh = null;
            DISTANT_WARMUP.clear();
            return;
        }
        if (fresh != null && (fresh.level() != level || !fresh.scope().equals(scope))) fresh = null;
        var next = sight(client, level, scope);
        if (wantedLevel != level || !java.util.Objects.equals(wanted, next)) {
            wantedLevel = level;
            wanted = next;
            retryTick = tick;
        }
        if (next == null || !PreviewSession.hasDistant(level, next.route.opening())) {
            PreviewSession.stopDistant();
        } else if (next.kind == Discovery.DIRECT) {
            PreviewSession.promoteDistant();
            return;
        } else {
            // A remembered aperture stays offscreen until a normal sight ray
            // hits it. The near fallback must not activate this buffered route.
            return;
        }
        if (next == null || busy || tick < retryTick || next.route.active(level)
                || (next.kind == Discovery.DISTANT && !PreviewSession.canStartDistant())
                || (fresh != null && fresh.viewer().equals(next.route.opening()))) return;
        retryTick = tick + 60;

        var directory = scope.directory();
        var paletteCodec = PalettedContainer.codecRW(BlockState.CODEC,
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
        long started = generation;
        busy = true;
        CompletableFuture.supplyAsync(() -> {
            try {
                return next.route.prepare(directory, paletteCodec);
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
            if (prepared == null || !next.equals(sight(client, level, scope))) return;
            if (next.route.opening() instanceof PortalOpening opening) DISTANT_WARMUP.confirm(scope, opening);
            try {
                var current = (java.util.function.BooleanSupplier) () -> enabled && generation == started && client.level == level;
                if (next.kind == Discovery.DISTANT) prepared.prewarm(client, level, current);
                else prepared.start(client, level, current);
            } catch (RuntimeException e) {
                LOGGER.warn("Could not activate the cached portal preview", e);
            }
        }));
    }

    record PreparedReturn(SnapshotRegion region, SnapshotBlockLight light) {}

    // Fixture-only CPU jobs, not a render session and not bound to an opening yet.
    static final class EarlyReturnMeshes {
        final java.util.LinkedHashMap<net.minecraft.core.SectionPos,
                CompletableFuture<PreviewMeshProbe.NativeMesh>> jobs = new java.util.LinkedHashMap<>();
        final Object models;
        final boolean ao;
        final boolean cutout;
        final int blend;

        record Inputs(PreviewMeshProbe.NativeMesher.FrozenContext context, boolean ao, boolean cutout, int blend) {
            static Inputs freeze(Minecraft client, ClientLevel next) {
                return new Inputs(PreviewMeshProbe.NativeMesher.FrozenContext.freeze(client, next),
                        client.options.ambientOcclusion().get(), client.options.cutoutLeaves().get(),
                        client.options.biomeBlendRadius().get());
            }
        }

        EarlyReturnMeshes(Minecraft client, ClientLevel next, PreparedReturn prepared, Inputs inputs) {
            models = inputs.context().models();
            ao = inputs.ao();
            cutout = inputs.cutout();
            blend = inputs.blend();
            var mesher = inputs.context().detached(client, next, prepared.region(), prepared.light());
            var root = net.minecraft.core.SectionPos.of(prepared.region().destination().corner());
            for (var section : prepared.region().sectionsNear(root, SnapshotRegion.MAX_SECTIONS)) {
                if (Math.abs(section.x() - root.x()) > 1 || Math.abs(section.z() - root.z()) > 1) continue;
                var job = mesher.submitDetached(section, inputs.context().metadata());
                if (job == null) break;
                jobs.put(section, job);
                if (jobs.size() == 4) break;
            }
        }

        boolean sameInputs(Minecraft client) {
            return models == client.getModelManager().getBlockStateModelSet()
                    && ao == client.options.ambientOcclusion().get()
                    && cutout == client.options.cutoutLeaves().get()
                    && blend == client.options.biomeBlendRadius().get();
        }

        void close() {
            jobs.values().forEach(job -> job.thenAccept(PreviewMeshProbe.NativeMesh::close));
            jobs.clear();
        }
    }

    record ReturnPreparation(CompletableFuture<PreparedReturn> prepared,
                             CompletableFuture<EarlyReturnMeshes> staged) {
        void discard() {
            staged.thenAccept(meshes -> { if (meshes != null) meshes.close(); });
        }
    }

    private record CapturePreparation(PortalOpening source, NetherSnapshots.Capture data,
                                      CrossingLight lights, java.util.Map<Long, int[]> skyHints,
                                      CompletableFuture<PreparedReturn> result) implements Runnable {
        @Override public void run() {
            try {
                long started = System.nanoTime();
                var region = SnapshotRegion.fromCapture(source, data);
                // The Overworld uses scrolling local sky and brightness that must
                // retain the established native detached-light behavior.
                var prepared = new PreparedReturn(region, lights == null
                        ? (Boolean.getBoolean("clientSidePortals.testTurnbackOnly")
                            ? SnapshotBlockLight.rebuildNear(region, skyHints) : SnapshotBlockLight.rebuild(region))
                        : SnapshotBlockLight.captured(region, lights));
                if (Boolean.getBoolean("clientSidePortals.testTurnbackOnly"))
                    LOGGER.info("Turn-back preparation took {} ms", (System.nanoTime() - started) / 1_000_000);
                result.complete(prepared);
            } catch (IOException | RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        }
    }

    /** Prepare detached source terrain while the new dimension is still loading. */
    static ReturnPreparation prepareReturn(Minecraft client, ClientLevel next, PortalOpening source,
                                           NetherSnapshots.Capture data, CrossingLight lights,
                                           java.util.Map<Long, int[]> skyHints) {
        if (!enabled) return new ReturnPreparation(CompletableFuture.completedFuture(null),
                CompletableFuture.completedFuture(null));
        var result = new CompletableFuture<PreparedReturn>();
        var inputs = Boolean.getBoolean("clientSidePortals.testTurnbackOnly")
                ? EarlyReturnMeshes.Inputs.freeze(client, next) : null;
        CompletableFuture<EarlyReturnMeshes> staged = inputs != null
                ? result.thenApply(prepared -> new EarlyReturnMeshes(client, next, prepared, inputs))
                : CompletableFuture.completedFuture(null);
        CAPTURE_WORKER.execute(new CapturePreparation(source, data, lights, skyHints, result));
        return new ReturnPreparation(result, staged);
    }

    /** Bind the prepared source only to the exit confirmed by the existing crossing checks. */
    static void publishCapture(PortalCacheScope scope, ClientLevel arrived, PortalOpening viewer,
                               ReturnPreparation preparation) {
        if (!enabled) {
            preparation.discard();
            return;
        }
        Minecraft client = Minecraft.getInstance();
        long revision = ++generation;
        var request = new FreshCapture(scope, arrived, viewer, revision);
        fresh = request;
        retryTick = 0;
        preparation.prepared().thenCombine(preparation.staged().exceptionally(error -> null),
                BoundReturn::new).whenComplete((bound, failure) -> client.execute(() -> {
            try {
                if (fresh != request || generation != request.revision()) return;
                fresh = null;
                if (!enabled || client.level != arrived || !scope.equals(PortalCacheScope.current(client))) return;
                if (failure != null) {
                    LOGGER.debug("Fresh crossing unavailable; falling back to the verified cache", failure);
                    return;
                }
                if (Boolean.getBoolean("clientSidePortals.testTurnbackOnly"))
                    LOGGER.info("Turn-back binding at {} to {}", client.player == null ? null : client.player.position(), viewer);
                var prepared = bound.prepared();
                if (prepared == null || client.player == null
                        || PortalOpening.nearPlayer(arrived, client.player.getBoundingBox(), 5).filter(viewer::equals).isEmpty()
                        || PortalOpening.at(arrived, viewer.corner()).filter(viewer::equals).isEmpty()) return;
                DISTANT_WARMUP.confirm(scope, viewer);
                try {
                    // Unlike a remembered link, this is the opening the player just crossed.
                    // Start the exact mesh while looking away; the renderer still applies host depth.
                    var early = bound.meshes();
                    if (early != null)
                        LOGGER.info("Turn-back staged jobs at binding: {}, ready {}", early.jobs.size(),
                                early.jobs.values().stream().filter(java.util.concurrent.CompletableFuture::isDone).count());
                    PreviewSession.startConfirmedReturn(client, arrived, viewer, prepared.region(), prepared.light(), early);
                } catch (RuntimeException ex) {
                    LOGGER.warn("Could not activate the fresh crossing preview", ex);
                }
            } finally {
                if (bound != null && bound.meshes() != null) bound.meshes().close();
            }
        }));
    }

    private record BoundReturn(PreparedReturn prepared, EarlyReturnMeshes meshes) {}

    private record FreshCapture(PortalCacheScope scope, ClientLevel level, PortalOpening viewer, long revision) {}

    private enum Discovery { DIRECT, NEAR, DISTANT }
    private record Observed(CachedPortalRoute.Sighting<?> route, Discovery kind) {}

    private static Observed sight(Minecraft client, ClientLevel level, PortalCacheScope scope) {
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
                if (sighting.isPresent()) return new Observed(sighting.get(), Discovery.DIRECT);
            }
        }
        // Read and warm a close loaded Nether opening before a turn exposes it.
        // Prefer the actual view above; no fog/geometry is drawn on this fallback.
        var nearby = PortalOpening.nearPlayer(level, client.player.getBoundingBox(), NEARBY_WARMUP)
                .flatMap(opening -> CachedPortalRoute.NETHER.sight(level, opening.corner(), eye));
        if (nearby.isPresent()) return new Observed(nearby.get(), Discovery.NEAR);
        // Keep a bounded list of links already confirmed in this session. An
        // unloaded or changed source never becomes a speculative route, and a
        // directly seen portal always has priority over an offscreen one.
        var distant = DISTANT_WARMUP.sighting(scope, level, eye);
        return distant == null ? null : new Observed(distant, Discovery.DISTANT);
    }

    private record RayHit(CachedPortalRoute<?> route, BlockPos pos) {}
}
