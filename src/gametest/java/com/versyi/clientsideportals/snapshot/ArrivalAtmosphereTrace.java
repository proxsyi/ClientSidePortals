package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.level.Level;

import java.util.Arrays;
import java.util.WeakHashMap;

/** Test-only inputs and final RGB from exact composited arrival renders. */
public final class ArrivalAtmosphereTrace {
    private static final String MODE = System.getProperty("clientSidePortals.testInstantAtmosphere", "");
    static final boolean ENABLED = MODE.equals("dry") || MODE.equals("wet");
    static final boolean WET = MODE.equals("wet");
    static final long CLOCK = Long.getLong("clientSidePortals.testInstantAtmosphereClock", 23000L);
    // Detached saves can be reused between draws; bind recorded input by the
    // overlay's actual RenderTarget, never by whichever portal drew last.
    private record Detached(SnapshotAtmosphere sky, boolean nativeDisc) {}
    private static final WeakHashMap<RenderTarget, Detached> DETACHED = new WeakHashMap<>();
    private static Detached shown;
    private static int alpha;
    private static boolean armed;

    static void arm() { if (ENABLED) armed = true; }
    static void disarm() { armed = false; DETACHED.clear(); shown = null; alpha = 0; }

    public static void detachedDraw(RenderTarget target, Object atmosphere) {
        // An arrival may reuse a sky rendered immediately before arming the witness.
        if (ENABLED && atmosphere instanceof SnapshotAtmosphere sample) DETACHED.put(target, new Detached(sample, false));
    }

    public static void detachedNativeDraw(RenderTarget target,
            com.versyi.clientsideportals.transition.ArrivalSkyFrame live) {
        if (!ENABLED) return;
        var sun = new SnapshotCelestials((float) Math.toDegrees(live.sun()), (float) Math.toDegrees(live.moon()),
                (float) Math.toDegrees(live.stars()), live.moonPhase(), live.rainBrightness(),
                live.starBrightness(), live.sunrise());
        var atmosphere = new SnapshotAtmosphere(net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD,
                live.sky(), new org.joml.Vector3f(live.fog().x(), live.fog().y(), live.fog().z()),
                live.environmentalStart(), live.environmentalEnd(), sun);
        DETACHED.put(target, new Detached(atmosphere, true));
    }

    public static void overlay(RenderTarget target, int opacity) {
        if (!armed) return;
        alpha = opacity;
        shown = DETACHED.get(target);
    }

    static boolean entryControlsReady(Minecraft client) {
        if (client.level == null || !client.level.dimension().equals(Level.OVERWORLD)) return false;
        float rain = client.level.getRainLevel(1);
        return clock(client) % 24000 == CLOCK % 24000 && rainMatches(rain);
    }

    static boolean rainMatches(float rain) { return WET ? rain >= .9f : rain == 0f; }

    private static long clock(Minecraft client) {
        return client.level.dimensionType().defaultClock().filter(holder -> holder.is(WorldClocks.OVERWORLD))
                .map(holder -> client.level.clockManager().getInstance(holder).totalTicks()).orElse(Long.MIN_VALUE);
    }

    record Inputs(int alpha, SnapshotAtmosphere detached, boolean nativeDisc, long clock, float rain, float thunder,
                   String nativeSky, String nativeFog, float nativeFogEnd, float sunAngle,
                   float sunriseAlpha, long weatherPasses) {}
    record Frame(Inputs input, int[] rgb, int rainHighlightPixels) {
        @Override public String toString() {
            return input.toString() + " rgb=" + Arrays.toString(Arrays.stream(rgb)
                    .mapToObj(n -> String.format("%06x", n)).toArray()) + " rainHighlightPixels=" + rainHighlightPixels;
        }
    }

    static Inputs inputs(Minecraft client) {
        if (!armed || client.level == null) return null;
        var probe = client.gameRenderer.mainCamera().attributeProbe();
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        var result = new Inputs(alpha, shown == null ? null : shown.sky(), shown != null && shown.nativeDisc(), clock(client), client.level.getRainLevel(partial),
                client.level.getThunderLevel(partial), probe.getValue(EnvironmentAttributes.SKY_COLOR, partial).toString(),
                probe.getValue(EnvironmentAttributes.FOG_COLOR, partial).toString(),
                probe.getValue(EnvironmentAttributes.SKY_FOG_END_DISTANCE, partial),
                probe.getValue(EnvironmentAttributes.SUN_ANGLE, partial),
                probe.getValue(EnvironmentAttributes.SUNRISE_SUNSET_COLOR, partial).w(),
                PreviewSession.arrivalWeatherPassCount());
        alpha = 0;
        shown = null;
        return result;
    }

    static Frame pixels(Inputs inputs, NativeImage image) {
        if (inputs == null) return null;
        // Sky-only upper/middle/lower columns at different distances from the
        // horizon, with cyan/gold opaque witnesses and ground control.
        int[][] coordinates = {{794, 40}, {822, 40}, {794, 140}, {822, 140}, {794, 240},
                {822, 240}, {330, 170}, {523, 170}, {530, 352}};
        int[] rgb = new int[coordinates.length];
        for (int i = 0; i < coordinates.length; i++) {
            int x = coordinates[i][0] * image.getWidth() / 854;
            int y = coordinates[i][1] * image.getHeight() / 480;
            rgb[i] = image.getPixel(x, y) & 0xffffff;
        }
        // Raw feature count, not a threshold claiming precipitation by itself.
        // Dry independently quantifies whether background, clouds or vanilla
        // particles give similar values to this rain-sensitive horizontal edge.
        int highlights = 0;
        for (int y = image.getHeight()/8; y < image.getHeight()/2; y++)
            for (int x = image.getWidth()*89/100; x < image.getWidth()*98/100; x++) {
                int center = image.getPixel(x, y), a = image.getPixel(x-1, y), b = image.getPixel(x+1, y);
                int luminosity = luma(center);
                if (luminosity >= luma(a) + 9 && luminosity >= luma(b) + 9) highlights++;
            }
        return new Frame(inputs, rgb, highlights);
    }

    private static int luma(int rgb) {
        return (54 * (rgb >>> 16 & 255) + 183 * (rgb >>> 8 & 255) + 19 * (rgb & 255)) >> 8;
    }
}
