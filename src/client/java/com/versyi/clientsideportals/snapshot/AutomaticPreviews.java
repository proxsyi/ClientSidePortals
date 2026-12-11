package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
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
                        if (discarded instanceof CapturePreparation preparation) {
                            preparation.early.discard();
                            preparation.result.cancel(false);
                        }
                        if (!executor.isShutdown()) executor.execute(job);
                    });
    private static final DistantPortalWarmup DISTANT_WARMUP = new DistantPortalWarmup();
    private static final RememberedEndOpenings END_OPENINGS = new RememberedEndOpenings();
    private static final JoinPreviewWindow JOIN = new JoinPreviewWindow();
    private static Vec3 initialJoinPosition;
    private static FreshCapture fresh;
    private static boolean enabled = true;
    private static boolean busy;
    private static Observed wanted;
    private static ClientLevel wantedLevel;
    private static long tick;
    private static long retryTick;
    private static long generation;
    private static DistantTicket distantTicket;

    private record DistantTicket(PortalCacheScope scope, ClientLevel level, CachedPortalRoute.Sighting<?> route,
                                 long generation, CachedPortalRoute.CacheStamp stamp,
                                 CompletableFuture<Boolean> verified) {
        DistantTicket checking(CompletableFuture<Boolean> check) {
            return new DistantTicket(scope, level, route, generation, stamp, check);
        }
        boolean matches(PortalCacheScope current, ClientLevel world, CachedPortalRoute.Sighting<?> sighting, long epoch) {
            return scope.equals(current) && level == world && route.equals(sighting) && generation == epoch;
        }
    }

    private AutomaticPreviews() {}

    static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(AutomaticPreviews::tick);
    }

    static boolean enabled() { return enabled && NativeScreenPlanes.available(); }

    static void enable(boolean on) {
        enabled = on;
        clearJoin();
        fresh = null;
        wanted = null;
        wantedLevel = null;
        generation++;
        retryTick = 0;
        clearDistantTicket();
        PreviewSession.stopDistant();
    }

    static void rememberEnd(Minecraft client, PortalCacheScope scope, EndPortalPatch opening) {
        if (scope.equals(PortalCacheScope.current(client))) END_OPENINGS.confirm(scope, opening);
    }

    static void onLogin(Minecraft client, ClientPacketListener listener) {
        clearJoin();
        if (privateLocal(client)) JOIN.open(listener, client.level, tick);
    }

    static void onInitialPosition(Minecraft client, ClientPacketListener listener) {
        if (!privateLocal(client) || client.player == null
                || !JOIN.acceptInitialPosition(listener, client.level, tick)) return;
        initialJoinPosition = client.player.position();
        tickJoin(client, listener);
    }

    private static boolean privateLocal(Minecraft client) {
        var server = client.getSingleplayerServer();
        return server != null && !server.isPublished();
    }

    private static void clearJoin() {
        JOIN.clear();
        initialJoinPosition = null;
    }

    private static boolean joinPositionCurrent(Minecraft client, Vec3 initial) {
        return initial != null && client.player != null
                && client.player.position().distanceToSqr(initial) <= 4 && privateLocal(client);
    }

    private static void tickJoin(Minecraft client, ClientPacketListener listener) {
        if (initialJoinPosition == null) return;
        var level = client.level;
        if (!JOIN.current(listener, level, tick) || !joinPositionCurrent(client, initialJoinPosition)) {
            clearJoin();
            return;
        }
        if (!enabled() || busy) return;
        var scope = PortalCacheScope.current(client);
        if (scope == null || level == null || !hasJoinColumns(client, level)
                || PreviewSession.keepsNearbyReturn(client, level) || !JOIN.claimScan(listener, level, tick)) return;
        var near = joinSight(client, level);
        if (near == null || near.route.active(level)) return;

        // Use the existing single reader and renderer. No extra worker or parallel upload.
        wantedLevel = level;
        wanted = near;
        retryTick = tick + 60;
        Vec3 initial = initialJoinPosition;
        clearJoin();
        prepare(client, level, scope, near, initial);
    }

    private static void tick(Minecraft client) {
        ++tick;
        if (!enabled()) return;
        tickJoin(client, client.getConnection());
        if (tick % 4 != 0) return;
        ClientLevel level = client.level;
        var scope = PortalCacheScope.current(client);
        if (level == null || scope == null || client.player == null) {
            clearJoin();
            wanted = null;
            wantedLevel = null;
            fresh = null;
            DISTANT_WARMUP.clear();
            if (scope == null) END_OPENINGS.clear();
            clearDistantTicket();
            return;
        }
        // The startup scan is based on packet-authoritative player position, not a
        // camera that might not have rendered yet. Don't displace its only job
        // with an initial camera result; its callback rechecks world and geometry.
        if (busy && wantedLevel == level && wanted != null && wanted.kind == Discovery.JOIN) return;
        if (fresh != null && (fresh.level() != level || !fresh.scope().equals(scope))) fresh = null;
        // An already bound return is a resident scene, not a discovery-ray result.
        // Do not let a different offscreen or glanced-at cache replace it while nearby.
        if (PreviewSession.keepsNearbyReturn(client, level)) return;
        var next = sight(client, level, scope);
        if (wantedLevel != level || !java.util.Objects.equals(wanted, next)) {
            wantedLevel = level;
            wanted = next;
            retryTick = tick;
        }
        if (next == null || !PreviewSession.hasDistant(level, next.route.opening())) {
            clearDistantTicket();
            PreviewSession.stopDistant();
        } else if (next.kind == Discovery.DISTANT) {
            // Remembered but not independently rediscovered by loaded geometry.
            clearVerificationOnly();
            return;
        } else {
            // NEAR is the same exact loaded opening (validated by the normal
            // scan), not the remembered disk coordinate. Move its owners before
            // the first facing render instead of waiting for the next sight tick.
            // An obsolete file or world can never take over the active route.
            var ticket = distantTicket;
            if (ticket != null && ticket.matches(scope, level, next.route, generation)
                    && ticket.stamp != null && ticket.stamp.identity() != null) {
                if (ticket.verified == null) {
                    distantTicket = ticket.checking(CompletableFuture.supplyAsync(ticket.stamp::current, WORKER));
                    return;
                }
                if (!ticket.verified.isDone()) return;
                if (ticket.verified.getNow(false)) {
                    PreviewSession.promoteDistant();
                    clearDistantTicket();
                    return;
                }
            }
            clearDistantTicket();
            PreviewSession.stopDistant();
            retryTick = tick; // stale preview is discarded; use the normal fresh scoped read
        }
        if (next == null || busy || tick < retryTick || next.route.active(level)
                || (next.kind == Discovery.DISTANT && !PreviewSession.canStartDistant())
                || (fresh != null && fresh.viewer().equals(next.route.opening()))) return;
        retryTick = tick + 60;

        prepare(client, level, scope, next, null);
    }

    private static void prepare(Minecraft client, ClientLevel level, PortalCacheScope scope, Observed next, Vec3 initial) {
        var directory = scope.directory();
        var paletteCodec = PalettedContainer.codecRW(BlockState.CODEC,
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
        long started = generation;
        busy = true;
        CompletableFuture.supplyAsync(() -> {
            try {
                var prepared = next.route.prepare(directory, paletteCodec);
                if (next.kind == Discovery.JOIN && prepared != null) {
                    var stamp = prepared.diskStamp();
                    if (stamp == null || !stamp.current()) return null;
                }
                return prepared;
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
            if (prepared == null || PreviewSession.keepsNearbyReturn(client, level)) return;
            if (next.kind == Discovery.JOIN) {
                if (!joinPositionCurrent(client, initial) || !sameJoinOpening(client, level, next.route)) return;
            } else if (!next.equals(sight(client, level, scope))) return;
            if (next.route.opening() instanceof PortalOpening opening) DISTANT_WARMUP.confirm(scope, opening);
            if (next.route.opening() instanceof EndPortalPatch opening) rememberEnd(client, scope, opening);
            try {
                var current = (java.util.function.BooleanSupplier) () -> enabled && generation == started && client.level == level;
                if (next.kind == Discovery.DISTANT) {
                    prepared.prewarm(client, level, current);
                    if (PreviewSession.hasDistant(level, next.route.opening())) {
                        distantTicket = new DistantTicket(scope, level, next.route, started, prepared.diskStamp(), null);
                    }
                } else prepared.start(client, level, current);
            } catch (RuntimeException e) {
                LOGGER.warn("Could not activate the cached portal preview", e);
            }
        }));
    }

    private static void clearVerificationOnly() {
        var ticket = distantTicket;
        if (ticket != null && ticket.verified != null) {
            ticket.verified.cancel(false);
            distantTicket = ticket.checking(null);
        }
    }

    private static void clearDistantTicket() {
        clearVerificationOnly();
        distantTicket = null;
    }

    record PreparedReturn(SnapshotRegion region, SnapshotBlockLight light, EarlyMeshes early) {}

    // Own these CPU buffer leases until handed to the confirmed render session or discarded.
    static final class EarlyMeshes {
        private final Map<SectionPos, CompletableFuture<PreviewMeshProbe.NativeMesh>> jobs = new LinkedHashMap<>();
        private SnapshotRegion exact;
        private SnapshotBlockLight guard;
        private Object models;
        private int blend;
        private boolean leaves;
        private boolean ao;

        static EarlyMeshes stage(Minecraft client, ClientLevel departing, ClientLevel arrived, float yaw, PortalOpening source,
                                 NetherSnapshots.Capture data, NetherSnapshots.PreparedLight earlier, int meshLimit) throws IOException {
            var result = new EarlyMeshes();
            result.exact = SnapshotRegion.fromCapture(source, data);
            boolean readyApproach = earlier != null && NetherSnapshots.sameGuardLightInputs(earlier.capture(), data, source);
            if (readyApproach) {
                result.guard = earlier.light();
            } else {
                var guard = result.exact.lightGuard(2);
                int x = source.corner().getX() >> 4, z = source.corner().getZ() >> 4;
                var columns = data.columns().stream()
                        .filter(column -> Math.abs(column.x() - x) <= 2 && Math.abs(column.z() - z) <= 2).toList();
                // The copied native field is a speculative meshing input only.
                // It cannot be displayed unless the complete detached field agrees cell-for-cell.
                result.guard = SnapshotBlockLight.captured(guard, CrossingLight.capture(departing, columns));
            }
            result.models = client.getModelManager().getBlockStateModelSet();
            result.blend = client.options.biomeBlendRadius().get();
            result.leaves = client.options.cutoutLeaves().get();
            result.ao = client.options.ambientOcclusion().get();
            var compiler = PreviewMeshProbe.nativeMesher(client, arrived, result.exact, result.guard);
            var anchor = SectionPos.of(source.corner());
            var forward = Vec3.directionFromRotation(0, yaw);
            boolean normalZ = source.axis() == Direction.Axis.X;
            double normal = normalZ ? forward.z : forward.x;
            var queue = result.exact.sectionsNear(anchor, SnapshotRegion.MAX_SECTIONS).stream()
                    .filter(section -> Math.abs(section.x() - anchor.x()) <= 1
                            && Math.abs(section.z() - anchor.z()) <= 1 && Math.abs(section.y() - anchor.y()) <= 1)
                    .sorted(Comparator.comparingDouble((SectionPos section) -> {
                        int depth = normalZ ? section.z() - anchor.z() : section.x() - anchor.x();
                        return Math.abs(section.y() - anchor.y()) * 3
                                + (normal * depth < -0.25 ? 8 : depth == 0 ? 1 : 0);
                    })).toList();
            try {
                for (var section : queue) {
                    if (result.jobs.size() >= meshLimit) break; // keep capacity for exact uncovered work
                    var future = compiler.submit(section);
                    if (future == null) break;
                    result.jobs.put(section, future);
                }
                if (Boolean.getBoolean("clientSidePortals.testTurnbackOnly"))
                    LOGGER.info("Staged {} early guarded return meshes around {} ({}): {}", result.jobs.size(), anchor,
                            readyApproach ? "approach preload" : "exact crossing inputs", result.jobs.keySet());
                return result;
            } catch (RuntimeException failure) {
                result.discard();
                throw failure;
            }
        }

        void verify(SnapshotBlockLight full) {
            if (guard == null) return;
            var iterator = jobs.entrySet().iterator();
            while (iterator.hasNext()) {
                var job = iterator.next();
                if (guard.matchesMeshLight(full, job.getKey())) continue;
                closeJob(job.getValue());
                iterator.remove();
            }
            if (Boolean.getBoolean("clientSidePortals.testTurnbackOnly"))
                LOGGER.info("Verified {} early guarded return meshes against full lighting", jobs.size());
        }

        Map<SectionPos, CompletableFuture<PreviewMeshProbe.NativeMesh>> take(Minecraft client) {
            if (models != client.getModelManager().getBlockStateModelSet()
                    || blend != client.options.biomeBlendRadius().get()
                    || leaves != client.options.cutoutLeaves().get() || ao != client.options.ambientOcclusion().get()) {
                discard();
                return Map.of();
            }
            var accepted = new LinkedHashMap<>(jobs);
            jobs.clear();
            return accepted;
        }

        void discard() {
            jobs.values().forEach(EarlyMeshes::closeJob);
            jobs.clear();
        }

        private static void closeJob(CompletableFuture<PreviewMeshProbe.NativeMesh> job) {
            job.thenAccept(PreviewMeshProbe.NativeMesh::close);
            job.cancel(false);
        }
    }

    static void discardReturn(CompletableFuture<PreparedReturn> preparation) {
        preparation.thenAccept(prepared -> { if (prepared != null) prepared.early().discard(); });
    }

    private record CapturePreparation(PortalOpening source, NetherSnapshots.Capture data,
                                      CrossingLight lights, Map<Long, int[]> skySources, CrossingLight.Layer block,
                                      EarlyMeshes early, CompletableFuture<PreparedReturn> result) implements Runnable {
        @Override public void run() {
            try {
                long started = System.nanoTime();
                var region = early.exact != null ? early.exact : SnapshotRegion.fromCapture(source, data);
                var full = lights == null ? SnapshotBlockLight.rebuild(region, skySources, block)
                        : SnapshotBlockLight.captured(region, lights);
                early.verify(full);
                if (Boolean.getBoolean("clientSidePortals.testTurnbackOnly"))
                    LOGGER.info("Turn-back preparation took {} ms", (System.nanoTime() - started) / 1_000_000);
                if (!result.complete(new PreparedReturn(region, full, early))) early.discard();
            } catch (IOException | RuntimeException failure) {
                early.discard();
                result.completeExceptionally(failure);
            }
        }
    }

    /** Prepare detached source terrain while the new dimension is still loading. */
    static CompletableFuture<PreparedReturn> prepareReturn(Minecraft client, ClientLevel departing, ClientLevel arrived, float yaw,
                                                               PortalOpening source, NetherSnapshots.Capture data,
                                                               CrossingLight lights, Map<Long, int[]> skySources,
                                                               CrossingLight.Layer block, NetherSnapshots.PreparedLight prewarmed, int meshLimit) {
        if (!enabled) return CompletableFuture.completedFuture(null);
        EarlyMeshes early = new EarlyMeshes();
        if (lights == null) {
            try {
                early = EarlyMeshes.stage(client, departing, arrived, yaw, source, data, prewarmed, meshLimit);
            } catch (IOException | RuntimeException failure) {
                LOGGER.debug("Could not stage early guarded meshes; using full detached lighting", failure);
            }
        }
        var result = new CompletableFuture<PreparedReturn>();
        CAPTURE_WORKER.execute(new CapturePreparation(source, data, lights, skySources, block, early, result));
        return result;
    }

    /** Bind the prepared source only to the exit confirmed by the existing crossing checks. */
    static void publishCapture(PortalCacheScope scope, ClientLevel arrived, PortalOpening viewer,
                               CompletableFuture<PreparedReturn> preparation) {
        if (!enabled) {
            discardReturn(preparation);
            return;
        }
        Minecraft client = Minecraft.getInstance();
        long revision = ++generation;
        var request = new FreshCapture(scope, arrived, viewer, revision);
        fresh = request;
        retryTick = 0;
        preparation.whenComplete((prepared, failure) -> client.execute(() -> {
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
                if (prepared == null || client.player == null
                        || !PreviewSession.inResidencyRange(viewer, client.player.position())
                        || PortalOpening.at(arrived, viewer.corner()).filter(viewer::equals).isEmpty()) return;
                DISTANT_WARMUP.confirm(scope, viewer);
                try {
                    // Unlike a remembered link, this is the opening the player just crossed.
                    // Start the exact mesh while looking away; the renderer still applies host depth.
                    PreviewSession.startConfirmedReturn(client, arrived, viewer, prepared.region(), prepared.light(), prepared.early());
                } catch (RuntimeException ex) {
                    LOGGER.warn("Could not activate the fresh crossing preview", ex);
                }
            } finally {
                if (prepared != null) prepared.early().discard();
            }
        }));
    }


    private record FreshCapture(PortalCacheScope scope, ClientLevel level, PortalOpening viewer, long revision) {}

    private enum Discovery { DIRECT, NEAR, DISTANT, JOIN }
    private record Observed(CachedPortalRoute.Sighting<?> route, Discovery kind) {}

    private static boolean hasJoinColumns(Minecraft client, ClientLevel level) {
        var area = client.player.getBoundingBox().inflate(NEARBY_WARMUP);
        int minX = BlockPos.containing(area.minX, area.minY, area.minZ).getX() >> 4;
        int maxX = BlockPos.containing(area.maxX, area.maxY, area.maxZ).getX() >> 4;
        int minZ = BlockPos.containing(area.minX, area.minY, area.minZ).getZ() >> 4;
        int maxZ = BlockPos.containing(area.maxX, area.maxY, area.maxZ).getZ() >> 4;
        for (int x = minX; x <= maxX; x++)
            for (int z = minZ; z <= maxZ; z++)
                if (level.hasChunk(x, z)) return true;
        return false;
    }

    private static Observed joinSight(Minecraft client, ClientLevel level) {
        var player = client.player;
        if (player == null) return null;
        var area = player.getBoundingBox().inflate(NEARBY_WARMUP);
        var center = player.getBoundingBox().getCenter();
        var eye = player.getEyePosition();
        BlockPos nether = null, end = null;
        double netherDistance = Double.POSITIVE_INFINITY, endDistance = Double.POSITIVE_INFINITY;
        for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(area.minX, area.minY, area.minZ),
                BlockPos.containing(area.maxX, area.maxY, area.maxZ))) {
            if (!level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) continue;
            var state = level.getBlockState(pos);
            if (state.is(Blocks.NETHER_PORTAL)) {
                double distance = center.distanceToSqr(Vec3.atCenterOf(pos));
                if (distance < netherDistance) {
                    nether = pos.immutable();
                    netherDistance = distance;
                }
            } else if (state.is(Blocks.END_PORTAL)) {
                double distance = center.distanceToSqr(Vec3.atCenterOf(pos));
                if (distance < endDistance) {
                    end = pos.immutable();
                    endDistance = distance;
                }
            }
        }
        var endRoute = CachedPortalRoute.END;
        var endSighting = end == null ? Optional.<CachedPortalRoute.Sighting<EndPortalPatch>>empty()
                : endRoute.sight(level, end, eye);
        if (endDistance < netherDistance && endSighting.isPresent())
            return new Observed(endSighting.get(), Discovery.JOIN);
        if (nether != null) {
            // Unlike the ordinary sight scan, a join must prove all edges loaded
            // before an early result can claim an opening crossing a chunk border.
            var opening = strictJoinNether(level, nether);
            if (opening.isPresent()) return new Observed(
                    new CachedPortalRoute.Sighting<>(CachedPortalRoute.NETHER, opening.get()), Discovery.JOIN);
        }
        return endSighting.map(sighting -> new Observed(sighting, Discovery.JOIN)).orElse(null);
    }

    private static boolean sameJoinOpening(Minecraft client, ClientLevel level, CachedPortalRoute.Sighting<?> sighting) {
        return switch (sighting.opening()) {
            case PortalOpening opening -> strictJoinNether(level, opening.corner()).filter(opening::equals).isPresent();
            case EndPortalPatch end -> CachedPortalRoute.END.sight(level, end.tiles().getFirst(), client.player.getEyePosition())
                    .filter(sighting::equals).isPresent();
            default -> false;
        };
    }

    private static Optional<PortalOpening> strictJoinNether(ClientLevel level, BlockPos position) {
        return PortalOpening.at(level.dimension().identifier().toString(), position, pos ->
                level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)
                        ? Optional.of(level.getBlockState(pos)) : Optional.empty(), true);
    }

    private static Observed sight(Minecraft client, ClientLevel level, PortalCacheScope scope) {
        var camera = client.gameRenderer.mainCamera();
        if (camera == null) return null;
        Vec3 eye = camera.position();
        var inverse = camera.getViewRotationProjectionMatrix(new Matrix4f()).invert();
        for (int i = 0; i < discoverySampleCount(); i++) {
            Vec3 direction = discoveryDirection(inverse, i);
            if (direction.lengthSqr() < 0.5 || !Double.isFinite(direction.lengthSqr())) continue;
            RayHit result = trace(level, eye, eye.add(direction.scale(DISTANCE)));
            if (result.route != null) {
                var sighting = result.route.sight(level, result.pos, eye);
                if (sighting.isPresent()) return new Observed(sighting.get(), Discovery.DIRECT);
            }
        }
        // A narrow horizontal aperture can lie between every ordinary view sample.
        // For a previously confirmed route only, aim through an exact projected
        // tile and demand the same loaded-world occlusion check as a regular ray.
        if (END_OPENINGS.has(scope)) {
            var source = camera.getViewRotationProjectionMatrix(new Matrix4f());
            var rememberedEnd = END_OPENINGS.sighting(scope, level, eye, source, inverse, end -> {
                var hit = trace(level, eye, end);
                return hit.route == CachedPortalRoute.END ? hit.pos : null;
            });
            if (rememberedEnd != null) return new Observed(rememberedEnd, Discovery.DIRECT);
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

    private static RayHit trace(ClientLevel level, Vec3 eye, Vec3 end) {
        return BlockGetter.traverseBlocks(eye, end, level, (world, pos) -> {
            if (!world.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return OCCLUDED;
            var state = world.getBlockState(pos);
            for (var route : CachedPortalRoute.VANILLA)
                if (route.matches(state)) return new RayHit(route, pos.immutable());
            return state.isSolidRender() ? OCCLUDED : null;
        }, ignored -> OCCLUDED);
    }

    static int discoverySampleCount() { return SAMPLES.length; }

    static Vec3 discoveryDirection(Matrix4fc inverse, int index) {
        float[] sample = SAMPLES[index];
        var far = new Vector4f(sample[0], sample[1], 0.01f, 1f).mul(inverse);
        return new Vec3(far.x, far.y, far.z).normalize();
    }

    private record RayHit(CachedPortalRoute<?> route, BlockPos pos) {}
}
