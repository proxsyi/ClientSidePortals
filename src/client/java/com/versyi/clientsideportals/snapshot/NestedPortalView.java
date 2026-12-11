package com.versyi.clientsideportals.snapshot;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector2fc;
import org.joml.Vector3fc;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** A single deferred, render-only child of an already visible detached scene. */
final class NestedPortalView {
    private static final double RANGE = 20;
    private static final long RESCAN_NANOS = 90_000_000L;
    private static final long MISSING_RETRY_NANOS = 2_000_000_000L;
    private static final double[] SAMPLE_AXES = {0.5, 0.25, 0.75, 0.125, 0.875};
    private static final ThreadPoolExecutor READER = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), task -> {
                var thread = new Thread(task, "Client Side Portals nested snapshot");
                thread.setDaemon(true);
                thread.setPriority(Thread.MIN_PRIORITY);
                return thread;
            });
    private static final BlockPos OCCLUDED = new BlockPos(0, Integer.MIN_VALUE, 0);

    static CompletableFuture<PipApertureIndex> indexForPip(PortalCacheScope scope, SnapshotRegion snapshot) {
        try {
            return CompletableFuture.supplyAsync(() -> PipApertureIndex.forScene(null, scope, snapshot, 0), READER);
        } catch (java.util.concurrent.RejectedExecutionException exhausted) {
            return CompletableFuture.completedFuture(null);
        }
    }

    record Candidate(CachedPortalRoute.Sighting<?> sighting, BlockPos witness) {}
    record Geometry(Matrix4f source, Matrix4f target, Vector4f exit, Vec3 eye,
                    ApertureSectionCull.Bounds bounds, List<List<Vector3fc>> quads, List<Vector3fc> points,
                    TextCameraAngles textCamera, EndViewTransform.Aperture aperture, List<List<Vector2fc>> apertureUvs) {}
    record Request(PortalCacheScope scope, CachedPortalRoute.Sighting<?> sighting, SnapshotRegion parent) {}

    private Request request;
    private Candidate candidate;
    private CompletableFuture<CachedPortalRoute.PreparedNested> future;
    private long nextScan;
    private long retry;
    private SnapshotRegion sampledParent;
    private Vec3 sampledEye;
    private Vector4f sampledPlane;
    private Matrix4f sampledSource;
    private ApertureSectionCull.Bounds sampledBounds;

    Candidate find(SnapshotRegion parent, PortalOpening skipped, Vec3 origin, Vec3 eye,
                   Matrix4f clip, Vector4f exit, ApertureSectionCull.Bounds parentBounds, long now) {
        var source = new Matrix4f(clip).translate((float) eye.x, (float) eye.y, (float) eye.z);
        Vec3 worldEye = origin.add(eye);
        boolean stalePose = sampledParent != parent || sampledEye == null
                || worldEye.distanceToSqr(sampledEye) > 0.0025
                || !source.equals(sampledSource, 0.002f) || !exit.equals(sampledPlane)
                || !java.util.Objects.equals(parentBounds, sampledBounds);
        if (stalePose && now >= nextScan) {
            nextScan = now + RESCAN_NANOS;
            sampledParent = parent;
            sampledEye = worldEye;
            sampledSource = source;
            sampledPlane = new Vector4f(exit);
            sampledBounds = parentBounds;
            candidate = sample(parent, skipped, origin, worldEye, source, exit, parentBounds);
        }
        if (sampledParent != parent) return null;
        return candidate != null && visibleWitness(parent, skipped, origin, worldEye,
                source, exit, parentBounds, candidate.witness()) ? candidate : null;
    }

    static Candidate sample(SnapshotRegion parent, PortalOpening skipped, Vec3 origin, Vec3 eye,
                            Matrix4f source, Vector4f exit, ApertureSectionCull.Bounds bounds) {
        if (bounds == null || bounds.left() >= bounds.right() || bounds.bottom() >= bounds.top()) return null;
        var inverse = new Matrix4f(source).invert();
        for (double fy : SAMPLE_AXES) for (double fx : SAMPLE_AXES) {
            float x = (float) Math.clamp(bounds.left() + (bounds.right() - bounds.left()) * fx, -0.98, 0.98);
            float y = (float) Math.clamp(bounds.bottom() + (bounds.top() - bounds.bottom()) * fy, -0.98, 0.98);
            var point = new Vector4f(x, y, 0.01f, 1).mul(inverse);
            if (!point.isFinite() || Math.abs(point.w) < 1e-5f) continue;
            var direction = new Vec3(point.x / point.w, point.y / point.w, point.z / point.w).normalize();
            if (direction.lengthSqr() < 0.99) continue;
            var pos = ray(parent, skipped, origin, eye, eye.add(direction.scale(RANGE)), exit);
            if (pos == OCCLUDED || pos == null) continue;
            for (var route : CachedPortalRoute.VANILLA) {
                var sighting = route.snapshotSight(parent, pos, eye);
                if (sighting.isPresent()) return new Candidate(sighting.get(), pos);
            }
        }
        return null;
    }

    private static boolean visibleWitness(SnapshotRegion parent, PortalOpening skipped, Vec3 origin, Vec3 eye,
            Matrix4f source, Vector4f exit, ApertureSectionCull.Bounds bounds, BlockPos witness) {
        Vec3 target = Vec3.atCenterOf(witness), relative = target.subtract(eye);
        if (bounds == null || relative.lengthSqr() > RANGE * RANGE || relative.lengthSqr() < 1e-5) return false;
        var clip = new Vector4f((float) relative.x, (float) relative.y, (float) relative.z, 1).mul(source);
        if (!clip.isFinite() || clip.w <= 1e-4 || clip.z > clip.w) return false;
        float x = clip.x / clip.w, y = clip.y / clip.w;
        if (x < Math.max(-1, bounds.left()) || x > Math.min(1, bounds.right())
                || y < Math.max(-1, bounds.bottom()) || y > Math.min(1, bounds.top())) return false;
        return witness.equals(ray(parent, skipped, origin, eye, target, exit));
    }

    private static BlockPos ray(SnapshotRegion parent, PortalOpening skipped, Vec3 origin, Vec3 eye, Vec3 end, Vector4f exit) {
        // The primary Nether mapping starts on the clipped side of its own exit. The first
        // actual blocker must be on the rendered side, and an unknown column must stop the ray.
        return BlockGetter.traverseBlocks(eye, end, parent, (region, pos) -> {
            Vec3 center = Vec3.atCenterOf(pos).subtract(origin);
            if (!inside(exit, center) || skipped != null && skipped.contains(pos)) return null;
            var cell = region.blockState(pos);
            if (cell.isEmpty()) return OCCLUDED;
            var state = cell.get();
            for (var route : CachedPortalRoute.VANILLA) if (route.matches(state)) return pos.immutable();
            return state.isSolidRender() ? OCCLUDED : null;
        }, ignored -> null);
    }

    private static boolean inside(Vector4f exit, Vec3 point) {
        return exit.x * point.x + exit.y * point.y + exit.z * point.z + exit.w >= 0;
    }

    boolean setRequest(PortalCacheScope scope, SnapshotRegion parent, Candidate choice, long now) {
        var next = choice == null || scope == null ? null : new Request(scope, choice.sighting(), parent);
        if (java.util.Objects.equals(next, request)) return false;
        discard();
        request = next;
        retry = now;
        return true;
    }

    void start(long now) {
        if (request == null || future != null || now < retry) return;
        Codec<PalettedContainer<BlockState>> codec = PalettedContainer.codecRW(BlockState.CODEC,
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
        var next = request;
        try {
            future = CompletableFuture.supplyAsync(() -> {
                try {
                    return next.sighting().prepareNested(next.scope().directory(), codec);
                } catch (java.io.IOException | RuntimeException failure) {
                    return null; // Unknown, damaged or obsolete child cache: keep the original surface.
                }
            }, READER);
        } catch (java.util.concurrent.RejectedExecutionException exhausted) {
            retry = now + MISSING_RETRY_NANOS;
        }
    }

    CachedPortalRoute.PreparedNested takeReady(long now) {
        if (future == null || !future.isDone()) return null;
        try {
            return future.getNow(null);
        } finally {
            future = null;
            retry = now + MISSING_RETRY_NANOS;
        }
    }

    boolean currentScope(PortalCacheScope scope) { return request != null && request.scope().equals(scope); }

    static CompletableFuture<Boolean> verifyHandoff(CachedPortalRoute.PreparedNested prepared) {
        try {
            return CompletableFuture.supplyAsync(prepared.stamp()::current, READER);
        } catch (java.util.concurrent.RejectedExecutionException exhausted) {
            return CompletableFuture.completedFuture(false);
        }
    }

    void discard() {
        request = null;
        if (future != null) future.cancel(false);
        future = null;
        retry = 0;
    }

    static Geometry geometry(CachedPortalRoute.PreparedNested child, Vec3 origin, SectionPos anchor,
            Vec3 eye, Matrix4f parentClip, Vector4f parentExit, ApertureSectionCull.Bounds parentBounds,
            TextCameraAngles parentTextCamera, float fov, float depthFar) {
        var source = new Matrix4f(parentClip).translate((float) eye.x, (float) eye.y, (float) eye.z);
        var worldEye = origin.add(eye);
        List<List<Vector3fc>> quads;
        Matrix4f target;
        Vec3 destinationEye;
        Vector4f exit;
        TextCameraAngles textCamera;
        EndViewTransform.Aperture aperture = null;
        List<List<Vector2fc>> uv = List.of();
        var childOrigin = new Vec3(anchor.x() * 16.0, anchor.y() * 16.0, anchor.z() * 16.0);
        if (child.nether() != null) {
            var local = child.nether();
            var center = NetherViewTransform.center(local);
            boolean normalZ = local.axis() == Direction.Axis.X;
            double signed = normalZ ? worldEye.z - center.z : worldEye.x - center.x;
            if (Math.abs(signed) < 0.135) return null;
            double sign = Math.copySign(1, signed);
            quads = List.of(PreviewSession.mask(local, worldEye, Math.copySign(0.126, signed)));
            var map = new NetherViewTransform(local, child.region().destination());
            destinationEye = map.mapPoint(worldEye).subtract(childOrigin);
            target = map.orientForTarget(source);
            textCamera = map.mapTextCamera(parentTextCamera.yaw(), parentTextCamera.pitch());
            var planeOrigin = NetherViewTransform.center(child.region().destination()).subtract(childOrigin);
            var normal = map.mapVector(normalZ ? new Vec3(0, 0, -sign) : new Vec3(-sign, 0, 0));
            exit = new Vector4f((float) normal.x, 0, (float) normal.z, (float) (-normal.dot(planeOrigin) - 0.001));
        } else {
            var opening = child.end();
            var center = EndViewTransform.center(opening);
            if (worldEye.y <= center.y + 0.025) return null;
            var map = new EndViewTransform(opening, child.arrival());
            aperture = map.aperture();
            var preview = map.preview(worldEye, child.arrival(), fov, depthFar).orElse(null);
            if (preview == null) return null;
            destinationEye = preview.eye().subtract(childOrigin);
            textCamera = preview.facing();
            target = preview.projectionRotation();
            exit = new Vector4f(0, 0, 0, 1);
            quads = new ArrayList<>(opening.tiles().size());
            uv = new ArrayList<>(opening.tiles().size());
            for (var pos : opening.tiles()) {
                var quad = aperture.quad(pos, worldEye);
                if (quad.stream().allMatch(p -> inside(parentExit, eye.add(p.x(), p.y(), p.z())))) {
                    quads.add(quad);
                    uv.add(aperture.uv(pos));
                }
            }
        }
        // Never composite a child across a plane its parent did not render.
        if (aperture == null) quads = quads.stream().filter(quad -> quad.stream().allMatch(
                p -> inside(parentExit, eye.add(p.x(), p.y(), p.z())))).toList();
        if (quads.isEmpty()) return null;
        var points = quads.stream().flatMap(List::stream).toList();
        var bounds = ApertureSectionCull.fromVisibleNetherMask(source, points);
        if (bounds == null) return null;
        bounds = new ApertureSectionCull.Bounds(Math.max(-1, Math.max(bounds.left(), parentBounds.left())),
                Math.max(-1, Math.max(bounds.bottom(), parentBounds.bottom())),
                Math.min(1, Math.min(bounds.right(), parentBounds.right())),
                Math.min(1, Math.min(bounds.top(), parentBounds.top())));
        if (bounds.left() >= bounds.right() || bounds.bottom() >= bounds.top()) return null;
        target.translate((float) -destinationEye.x, (float) -destinationEye.y, (float) -destinationEye.z);
        return new Geometry(source, target, exit, destinationEye,
                aperture == null ? bounds : ApertureSectionCull.Bounds.FULL, quads, points, textCamera, aperture, uv);
    }
}
