package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.BlockPos;

/** Paint-input classification only; never suppresses a block or changes a selected render pass. */
final class PipFilmPolicy {
    private PipFilmPolicy() {}

    static boolean uncovered(PortalOpening maskedExit, PortalOpening drawnChild, BlockPos tile) {
        return (maskedExit == null || !maskedExit.contains(tile))
                && (drawnChild == null || !drawnChild.contains(tile));
    }

    static boolean animated(boolean uncoveredFilm, boolean otherAtlas, boolean weather, boolean props,
                            boolean projectile, boolean nativeParticles) {
        return uncoveredFilm || otherAtlas || weather || props || projectile || nativeParticles;
    }
}
