package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.pip.PortalPixelPolicy;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Vector4f;

import java.util.LinkedHashMap;
import java.util.function.Function;
import java.util.function.Predicate;

/** Bounded, current-world End fallback when the ordinary view samples miss a thin aperture. */
final class RememberedEndOpenings {
    private static final int MAX_OPENINGS = 16;
    private static final int MAX_WITNESS_RAYS = 4;
    private static final int MAX_PROJECTED_TILES = 36;
    private static final PortalPixelPolicy.Framebuffer UNIT = new PortalPixelPolicy.Framebuffer(1, 1);

    private final LinkedHashMap<EndPortalPatch, Candidate> openings = new LinkedHashMap<>();
    private PortalCacheScope scope;

    private record Candidate(EndPortalPatch opening, Vec3 center, EndViewTransform.Aperture aperture) {}

    void confirm(PortalCacheScope nextScope, EndPortalPatch opening) {
        selectScope(nextScope);
        openings.remove(opening);
        openings.put(opening, new Candidate(opening, EndViewTransform.center(opening), EndViewTransform.Aperture.of(opening)));
        if (openings.size() > MAX_OPENINGS) openings.pollFirstEntry();
    }

    boolean has(PortalCacheScope nextScope) {
        selectScope(nextScope);
        return !openings.isEmpty();
    }

    CachedPortalRoute.Sighting<EndPortalPatch> sighting(PortalCacheScope nextScope, ClientLevel level, Vec3 eye,
            Matrix4fc source, Matrix4fc inverse, Function<Vec3, BlockPos> hitEnd) {
        return sighting(nextScope, level.dimension().identifier().toString(), eye, source, inverse,
                tile -> level.hasChunk(tile.getX() >> 4, tile.getZ() >> 4), hitEnd,
                hit -> EndPortalPatch.at(level, hit).orElse(null));
    }

    CachedPortalRoute.Sighting<EndPortalPatch> sighting(PortalCacheScope nextScope, String dimension, Vec3 eye,
            Matrix4fc source, Matrix4fc inverse, Predicate<BlockPos> loaded,
            Function<Vec3, BlockPos> hitEnd, Function<BlockPos, EndPortalPatch> exactOpening) {
        selectScope(nextScope);
        if (openings.isEmpty()) return null;
        double maxDistance = PreviewSession.MAX_DISTANCE;
        int remainingRays = MAX_WITNESS_RAYS;
        int remainingTiles = MAX_PROJECTED_TILES;
        for (var candidate : openings.sequencedValues().reversed()) {
            if (!candidate.opening.dimension().equals(dimension)
                    || eye.y <= candidate.center.y + 0.025
                    || candidate.center.distanceToSqr(eye) > maxDistance * maxDistance) continue;
            for (BlockPos tile : candidate.opening.tiles()) {
                if (remainingTiles-- == 0) return null;
                if (!loaded.test(tile)) continue;
                var witness = projectedWitness(candidate.aperture, tile, eye, source, inverse);
                if (witness == null) continue;
                var hit = hitEnd.apply(witness);
                if (tile.equals(hit) && candidate.opening.equals(exactOpening.apply(hit)))
                    return new CachedPortalRoute.Sighting<>(CachedPortalRoute.END, candidate.opening);
                if (--remainingRays == 0) return null;
            }
        }
        return null;
    }

    // A point inside one actual clipped tile, not the bounding rectangle
    // of several disjoint tiles. Convert back through the SAME host matrix
    // as the ordinary sight rays to get a terrain occlusion witness.
    static Vec3 projectedWitness(EndViewTransform.Aperture aperture, BlockPos tile, Vec3 eye,
                                Matrix4fc source, Matrix4fc inverse) {
        var mask = PipScreenMask.project(source, aperture.quad(tile, eye), UNIT, null);
        if (mask == null) return null;
        var sample = mask.interiorSample();
        if (sample == null) return null;
        var ray = new Vector4f((float) (sample.x * 2 - 1), (float) (1 - sample.y * 2), 0.01f, 1).mul(inverse);
        if (!ray.isFinite() || ray.y >= -1e-5f) return null;
        double scale = (aperture.planeY() - eye.y) / ray.y;
        if (!Double.isFinite(scale) || scale <= 0) return null;
        var witness = eye.add(ray.x * scale, ray.y * scale, ray.z * scale);
        // Avoid corner-rounding/contact with a different aperture tile.
        return witness.x > tile.getX() && witness.x < tile.getX() + 1.0
                && witness.z > tile.getZ() && witness.z < tile.getZ() + 1.0 ? witness : null;
    }

    void clear() {
        openings.clear();
        scope = null;
    }

    private void selectScope(PortalCacheScope nextScope) {
        if (!nextScope.equals(scope)) {
            clear();
            scope = nextScope;
        }
    }
}
