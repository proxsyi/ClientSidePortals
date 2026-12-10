package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType.Skybox;

/** Exact saved level identity and observed skybox; neither comes from the active client level. */
public record DetachedDestination(ResourceKey<Level> level, Skybox skybox) {
    public DetachedDestination {
        java.util.Objects.requireNonNull(level);
        java.util.Objects.requireNonNull(skybox);
    }

    static DetachedDestination observed(String fullId, Skybox skybox) {
        var id = fullId == null ? null : Identifier.tryParse(fullId);
        // Identifier.tryParse can supply an implicit minecraft namespace. A detached
        // scene must not let an invalid or missing saved identity select Overworld.
        if (id == null || !id.toString().equals(fullId)) return null;
        return new DetachedDestination(ResourceKey.create(Registries.DIMENSION, id), skybox);
    }
}
