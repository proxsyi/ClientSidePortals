package com.versyi.clientsideportals.transition;

import net.minecraft.world.level.Level;

public final class NativeArrivalAtmosphereCheck {
    private NativeArrivalAtmosphereCheck() {}

    public static void verify() {
        check(NativeArrivalAtmosphere.eligible(true, false, false, true, Level.OVERWORLD, true),
                "private dev Overworld default");
        check(!NativeArrivalAtmosphere.eligible(true, true, false, true, Level.OVERWORLD, true), "Iris");
        check(!NativeArrivalAtmosphere.eligible(true, false, true, true, Level.OVERWORLD, true), "dev opt-out");
        check(!NativeArrivalAtmosphere.eligible(false, false, false, true, Level.OVERWORLD, true), "non-dev");
        check(!NativeArrivalAtmosphere.eligible(true, false, false, false, Level.OVERWORLD, true), "not private local");
        check(!NativeArrivalAtmosphere.eligible(true, false, false, true, null, false), "no live destination");
        check(!NativeArrivalAtmosphere.eligible(true, false, false, true, Level.NETHER, false), "Nether");
        check(!NativeArrivalAtmosphere.eligible(true, false, false, true, Level.END, false), "End");
        check(!NativeArrivalAtmosphere.eligible(true, false, false, true, Level.OVERWORLD, false), "custom type");
    }

    private static void check(boolean result, String mode) {
        if (!result) throw new AssertionError("Wrong native arrival atmosphere policy: " + mode);
    }
}
