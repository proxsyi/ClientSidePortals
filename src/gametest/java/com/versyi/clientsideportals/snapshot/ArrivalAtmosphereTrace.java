package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.level.Level;

import java.util.Arrays;
import java.util.BitSet;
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
    private static long matchedWeatherDraws;
    private static PortalWeather.Timing matchedWeatherTime;

    public static void matchedWeatherDraw(Object observed) {
        if (ENABLED && observed instanceof PortalWeather.Timing time) {
            matchedWeatherTime = time;
            matchedWeatherDraws++;
        }
    }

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
                   float sunriseAlpha, long weatherPasses, long actualWeatherGameTick,
                   float actualWeatherPartial, long matchedWeatherDraws, PortalWeather.Timing matchedWeatherTime) {}
    record Frame(Inputs input, int[] rgb, int wallEdgeRows, int rainArea, BitSet openRain) {
        int openRainCount() { return openRain.cardinality(); }
        int rainMotion(Frame previous) {
            var changed = (BitSet) openRain.clone();
            changed.xor(previous.openRain);
            return changed.cardinality();
        }
        @Override public String toString() {
            return input.toString() + " rgb=" + Arrays.toString(Arrays.stream(rgb)
                    .mapToObj(n -> String.format("%06x", n)).toArray()) + " wallEdgeRows=" + wallEdgeRows + " openRain=" + openRainCount() + "/" + rainArea
                    + " openRainSignature=" + openRain.hashCode();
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
                PreviewSession.arrivalWeatherPassCount(), client.level.getGameTime(), partial,
                matchedWeatherDraws, matchedWeatherTime);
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
        // A separate exposed gold surface at z>=10 (right side of the wall)
        // identifies blue precipitation against an independently verified
        // zero-blue dry control, without interpreting intrinsic sky/cyan blue
        // as water. Stay within the golden projected face and above hand/HUD.
        int left = 632 * image.getWidth() / 854, right = 718 * image.getWidth() / 854;
        int top = 64 * image.getHeight() / 480, bottom = 274 * image.getHeight() / 480;
        var open = new BitSet((right - left) * (bottom - top));
        for (int y = top; y < bottom; y++)
            for (int x = left; x < right; x++) {
                int rgbValue = image.getPixel(x, y);
                int r = rgbValue >>> 16 & 255, g = rgbValue >>> 8 & 255, b = rgbValue & 255;
                if (b >= g + 9 && b >= r + 8) open.set((y - top) * (right - left) + x - left);
            }
        // The literal centered projection of the cyan/gold split is a
        // stationary edge: require opposed color sign well either side, then
        // require the transition in the same 5-pixel bin, across distinct rows.
        // Rain fog can warm cyan without changing this signed channel contrast.
        int edgeRows = 0, centerX = image.getWidth() / 2;
        for (int row : new int[]{136, 152, 168, 184, 200, 216, 256, 272, 288}) {
            int y = row * image.getHeight() / 480;
            if (redMinusBlue(image.getPixel(centerX - 12, y)) > -20
                    || redMinusBlue(image.getPixel(centerX + 12, y)) < 20) continue;
            for (int x = centerX - 2; x <= centerX + 2; x++) {
                if (redMinusBlue(image.getPixel(x-1,y)) < 0 && redMinusBlue(image.getPixel(x,y)) >= 0) {
                    edgeRows++;
                    break;
                }
            }
        }
        return new Frame(inputs, rgb, edgeRows, (right - left) * (bottom - top), open);
    }

    private static int redMinusBlue(int pixel) { return (pixel >>> 16 & 255) - (pixel & 255); }
}
