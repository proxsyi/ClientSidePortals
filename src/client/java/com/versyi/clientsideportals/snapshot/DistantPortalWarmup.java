package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

import java.util.LinkedHashSet;
import java.util.Objects;

/** Client-thread, bounded memory of confirmed Nether links; no new world/chunk requests. */
final class DistantPortalWarmup {
    private static final int MAX_LINKS = 16;
    private static final double RANGE_SQUARED = AutomaticPreviews.DISTANCE * AutomaticPreviews.DISTANCE;
    private final LinkedHashSet<PortalOpening> openings = new LinkedHashSet<>();
    private PortalCacheScope scope;

    void confirm(PortalCacheScope nextScope, PortalOpening opening) {
        selectScope(nextScope);
        openings.remove(opening);
        openings.addLast(opening);
        if (openings.size() > MAX_LINKS) openings.removeFirst();
    }

    CachedPortalRoute.Sighting<?> sighting(PortalCacheScope nextScope, ClientLevel level, Vec3 eye) {
        selectScope(nextScope);
        double best = RANGE_SQUARED;
        PortalOpening candidate = null;
        String dimension = level.dimension().identifier().toString();
        for (PortalOpening opening : openings.reversed()) {
            if (!opening.dimension().equals(dimension)) continue;
            double distance = NetherViewTransform.center(opening).distanceToSqr(eye);
            if (distance > best || candidate != null && distance == best || !loadedFootprint(level, opening)) continue;
            if (PortalOpening.at(level, opening.corner()).filter(opening::equals).isEmpty()) continue;
            candidate = opening;
            best = distance;
        }
        return candidate == null ? null : new CachedPortalRoute.Sighting<>(CachedPortalRoute.NETHER, candidate);
    }

    private static boolean loadedFootprint(ClientLevel level, PortalOpening opening) {
        var corner = opening.corner();
        boolean axisX = opening.axis() == net.minecraft.core.Direction.Axis.X;
        int x0 = corner.getX() >> 4, z0 = corner.getZ() >> 4;
        int x1 = (corner.getX() + (axisX ? opening.width() - 1 : 0)) >> 4;
        int z1 = (corner.getZ() + (axisX ? 0 : opening.width() - 1)) >> 4;
        for (int x = x0; x <= x1; x++)
            for (int z = z0; z <= z1; z++)
                if (!level.hasChunk(x, z)) return false;
        return true;
    }

    void clear() {
        openings.clear();
        scope = null;
    }

    private void selectScope(PortalCacheScope nextScope) {
        if (!Objects.equals(scope, nextScope)) {
            clear();
            scope = nextScope;
        }
    }
}
