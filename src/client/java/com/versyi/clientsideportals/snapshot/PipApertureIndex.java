package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.pip.PortalPixelPolicy;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Camera-independent inventory of exact apertures within one observed, scoped snapshot.
 * Query is conservative screen geometry, not occlusion or proof of a child cache link.
 */
final class PipApertureIndex {
    private static final int MAX_MATCHING_TILES = 16_384;
    private static final int MAX_OPENINGS = 512;

    record ScopedAperture(PortalCacheScope scope, CachedPortalRoute.Sighting<?> sighting) {}
    /** View identity includes its ancestry/camera-source token: an aperture is not itself a view. */
    record ViewKey(Object parentView, ScopedAperture aperture) {
        ViewKey { Objects.requireNonNull(parentView); }
    }
    record Projected(ViewKey key, List<BlockPos> tiles, PipScreenMask mask) {
        Projected { tiles = List.copyOf(tiles); }
        CachedPortalRoute.Sighting<?> sighting() { return key.aperture().sighting(); }
        BlockPos witness() { return tiles.getFirst(); }
    }
    /** Deferred projections or saturated discovery do not imply an aperture is absent. */
    record Query(List<Projected> candidates, boolean complete) {
        Query { candidates = List.copyOf(candidates); }
    }

    private final PortalCacheScope scope;
    private final SnapshotRegion parent;
    private final long generation;
    private final List<CachedPortalRoute.IndexedOpening<?>> apertures;
    private final boolean complete;

    private PipApertureIndex(PortalCacheScope scope, SnapshotRegion parent, long generation,
                            List<CachedPortalRoute.IndexedOpening<?>> apertures, boolean complete) {
        this.scope = scope;
        this.parent = parent;
        this.generation = generation;
        this.apertures = List.copyOf(apertures);
        this.complete = complete;
    }

    /** Build on the snapshot-preparation worker; the exact same captured generation is reusable on look-back. */
    static PipApertureIndex forScene(PipApertureIndex previous, PortalCacheScope scope,
                                     SnapshotRegion parent, long generation) {
        Objects.requireNonNull(scope);
        Objects.requireNonNull(parent);
        if (previous != null && previous.current(scope, parent, generation)) return previous;
        var routes = CachedPortalRoute.VANILLA;
        var entries = new ArrayList<CachedPortalRoute.IndexedOpening<?>>();
        var visited = new HashSet<BlockPos>();
        var seen = new HashSet<CachedPortalRoute.Sighting<?>>();
        int[] observed = {0};
        boolean complete = parent.findCapturedBlocks(state -> routes.stream().anyMatch(route -> route.matches(state)),
                (tile, state) -> {
                    if (++observed[0] > MAX_MATCHING_TILES) return false;
                    if (visited.contains(tile)) return true;
                    for (var route : routes) {
                        if (!route.matches(state)) continue;
                        var opening = route.indexedOpening(parent, tile).orElse(null);
                        if (opening == null) continue;
                        visited.addAll(opening.tiles());
                        if (!seen.add(opening.sighting())) continue;
                        if (entries.size() >= MAX_OPENINGS) return false;
                        entries.add(opening);
                    }
                    return true;
                });
        return new PipApertureIndex(scope, parent, generation, entries, complete);
    }

    boolean current(PortalCacheScope scope, SnapshotRegion snapshot, long generation) {
        return this.scope.equals(scope) && parent == snapshot && this.generation == generation;
    }

    private static String diagnosticOpening(CachedPortalRoute.Sighting<?> sighting) {
        var opening = sighting.opening();
        if (opening instanceof PortalOpening portal)
            return "nether:" + portal.dimension() + "@" + portal.corner() + ":" + portal.axis()
                    + ":" + portal.width() + "x" + portal.height();
        if (opening instanceof EndPortalPatch patch)
            return "end:" + patch.dimension() + "@" + patch.tiles().getFirst() + ":tiles=" + patch.tiles().size();
        return opening.getClass().getSimpleName();
    }

    Query visible(PortalCacheScope scope, SnapshotRegion parent, long generation, Object parentView,
                  Vec3 origin, Vec3 eye, Matrix4fc clip, Vector4fc exit, PortalPixelPolicy.Framebuffer frame,
                  PipScreenMask ancestor, PipProjectiveWindow window, CachedPortalRoute.Sighting<?> skipped) {
        return visible(scope, parent, generation, parentView, origin, eye, clip, exit, frame, ancestor, window, skipped, null);
    }

    Query visible(PortalCacheScope scope, SnapshotRegion parent, long generation, Object parentView,
                  Vec3 origin, Vec3 eye, Matrix4fc clip, Vector4fc exit, PortalPixelPolicy.Framebuffer frame,
                  PipScreenMask ancestor, PipProjectiveWindow window, CachedPortalRoute.Sighting<?> skipped,
                  Consumer<String> diagnostic) {
        if (!current(scope, parent, generation)) {
            if (diagnostic != null) diagnostic.accept("index-query=stale;apertures:" + apertures.size() + ";complete:false");
            return new Query(List.of(), false);
        }
        if (diagnostic != null) diagnostic.accept("index-query=apertures:" + apertures.size() + ";complete:" + complete);
        var source = new Matrix4f(clip).translate((float) eye.x, (float) eye.y, (float) eye.z);
        var worldEye = origin.add(eye);
        var translatedExit = new Vector4f(exit);
        translatedExit.w += translatedExit.x * (float) eye.x + translatedExit.y * (float) eye.y
                + translatedExit.z * (float) eye.z;
        boolean all = complete;
        var result = new ArrayList<Projected>();
        for (var opening : apertures) {
            if (opening.sighting().equals(skipped)) {
                if (diagnostic != null) diagnostic.accept("index-opening=" + diagnosticOpening(opening.sighting()) + ";outcome:skipped-route");
                continue;
            }
            var quads = opening.quads().apply(worldEye);
            if (quads.isEmpty()) {
                if (diagnostic != null) diagnostic.accept("index-opening=" + diagnosticOpening(opening.sighting()) + ";outcome:no-quads");
                continue;
            }
            var diagnosticId = diagnostic == null ? null : diagnosticOpening(opening.sighting());
            var mask = PipScreenMask.projectTiles(source, quads, frame, ancestor, window, translatedExit,
                    diagnostic == null ? null : summary -> diagnostic.accept(
                            "index-projection=" + diagnosticId + ";" + summary));
            if (mask == null) {
                all = false;
                if (diagnostic != null) diagnostic.accept("index-opening=" + diagnosticOpening(opening.sighting()) + ";outcome:projection-null");
                continue;
            }
            if (mask.coverage().coveredPixels() > 0) {
                result.add(new Projected(new ViewKey(parentView, new ScopedAperture(scope, opening.sighting())), opening.tiles(), mask));
                if (diagnostic != null) diagnostic.accept("index-opening=" + diagnosticOpening(opening.sighting()) + ";outcome:candidate;pixels:"
                        + mask.coverage().coveredPixels());
            } else if (diagnostic != null) {
                diagnostic.accept("index-opening=" + diagnosticOpening(opening.sighting()) + ";outcome:zero-coverage");
            }
        }
        return new Query(result, all);
    }
}
