package com.versyi.clientsideportals.compat.iris;

import com.versyi.clientsideportals.snapshot.DetachedDestination;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;

import java.util.function.Predicate;

/**
 * CPU model of the dimension key selected by the pinned Iris camera. This does
 * not resolve program contents or invoke Iris. Use only after an isolated backend
 * supplies the active pack's exact override lookup. Iris itself owns the mapped
 * folder and wildcard/root fallback; this class does not parse a shader pack.
 */
public final class IrisDestinationSelection {
    private IrisDestinationSelection() {}

    public static Identifier key(DetachedDestination destination, Predicate<Identifier> hasExactOverride) {
        var actual = destination.level().identifier();
        if (hasExactOverride.test(actual)) return actual;
        return switch (destination.skybox()) {
            case END -> Level.END.identifier();
            case OVERWORLD -> Level.OVERWORLD.identifier();
            default -> actual;
        };
    }
}
