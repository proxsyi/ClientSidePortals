package com.versyi.clientsideportals.transition;

public final class ArrivalBlendCheck {
    private ArrivalBlendCheck() {}

    public static void verify() {
        long start = 10_000_000_000L;
        var normal = new ArrivalBlend();
        if (normal.sample(start, start) != 255 || normal.sample(start, start + 50_000_000) != 215
                || normal.sample(start, start + 100_000_000) != 128
                || normal.sample(start, start + 150_000_000) != 40
                || normal.sample(start, start + 200_000_000) != 0)
            throw new AssertionError("Normal snapshot handoff should ease monotonically over 200 ms");

        var hitched = new ArrivalBlend();
        int first = hitched.sample(start, start);
        int afterHitch = hitched.sample(start, start + 250_000_000);
        int secondHitch = hitched.sample(start, start + 500_000_000);
        if (!(first == 255 && first > afterHitch && afterHitch > secondHitch && secondHitch > 0)
                || hitched.sample(start, start + 750_000_000) != 0)
            throw new AssertionError("Hitches should not skip the whole fade or keep it indefinitely");
    }
}
