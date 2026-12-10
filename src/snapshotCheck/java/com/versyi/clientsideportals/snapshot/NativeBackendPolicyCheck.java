package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.SectionPos;

import java.util.ArrayList;
import java.util.List;

/** A fresh JVM for each native loading/availability policy; no game, GPU or world required. */
public final class NativeBackendPolicyCheck {
    private NativeBackendPolicyCheck() {}

    public static void main(String[] args) {
        boolean supported = switch (args[0]) {
            case "bundled" -> true;
            case "missing" -> false;
            default -> throw new IllegalArgumentException("Choose bundled or missing.");
        };
        if (NativeScreenPlanes.available() != supported || AutomaticPreviews.enabled() != supported)
            throw new AssertionError("Automatic preview must require the Rust backend");
        var coefficients = new double[24];
        coefficients[0] = 1; // x of the upper X AABB support corner must be >= 0.
        var plane = NativeScreenPlanes.compile(coefficients);
        if (supported != (plane != null)) throw new AssertionError("Unexpected native plane availability");
        var sectionTest = new ApertureSectionCull.Planes(plane);
        if (!sectionTest.intersects(0, 0, 0) || sectionTest.intersects(-32, 0, 0) == supported)
            throw new AssertionError("Known outside candidate was not rejected by Rust, or unavailable did not retain");
        var keep = SectionPos.of(0, 0, 0);
        var outside = SectionPos.of(-2, 0, 0);
        var output = new ArrayList<SectionPos>();
        new ResidentVisibility.Packed().collect(List.of(keep, outside), output, keep, 0, 0, 8, sectionTest, 1);
        if (!output.equals(supported ? List.of(keep) : List.of(keep, outside)))
            throw new AssertionError("Unexpected resident selection: " + output);
        if (supported && (NativeScreenPlanes.callCount() != 4 || NativeScreenPlanes.batchCount() != 1)
                || !supported && (NativeScreenPlanes.callCount() != 0 || NativeScreenPlanes.batchCount() != 0))
            throw new AssertionError("Wrong bridge dispatch counts");
        // Counterfactual lower-level calls keep inputs conservatively, but do not enable previews.
        System.out.println("Rust backend mode=" + args[0] + ", automatic previews=" + AutomaticPreviews.enabled()
                + ", native calls=" + NativeScreenPlanes.callCount() + ", batches=" + NativeScreenPlanes.batchCount());
    }
}
