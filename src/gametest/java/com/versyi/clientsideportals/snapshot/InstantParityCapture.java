package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.transition.PortalTransitions;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded real render-stream samples without blocking/waiting between frames. */
@SuppressWarnings("UnstableApiUsage")
public final class InstantParityCapture {
    static final boolean ENABLED = Boolean.getBoolean("clientSidePortals.testInstantParity");
    private static final int MAX_FRAMES = 360, LIVE_FRAMES = 6, AREA = 17 * 17;
    private static final AtomicReference<InstantParityCapture> ACTIVE = new AtomicReference<>();
    private static long serial;
    private final String label;
    private final long completedBefore;
    private final Sample[] samples = new Sample[MAX_FRAMES];
    private int frames, liveFrames;
    private volatile boolean done;

    private record Sample(long serial, Vec3 eye, float yaw, float pitch, boolean world,
                          boolean live, boolean held, int leftCyan, int rightCyan,
                          int leftGold, int rightGold, ArrivalAtmosphereTrace.Frame atmosphere) {}

    private InstantParityCapture(String label, long completedBefore) {
        this.label = label;
        this.completedBefore = completedBefore;
    }

    static InstantParityCapture start(Minecraft client, String label, long completedBefore) {
        InstantParityCapture capture = new InstantParityCapture(label, completedBefore);
        if (!ACTIVE.compareAndSet(null, capture)) throw new AssertionError("Render witness already armed");
        ArrivalAtmosphereTrace.arm();
        client.player.setDeltaMovement(Vec3.ZERO);
        client.player.setYRot(-90);
        client.player.setXRot(0);
        client.player.setOldRot();
        return capture;
    }

    public static void frame() {
        if (!ENABLED) return;
        long id = ++serial;
        InstantParityCapture capture = ACTIVE.get();
        if (capture != null) capture.observe(Minecraft.getInstance(), id);
        InstantTurnCapture.frame(id);
    }

    private void observe(Minecraft client, long id) {
        if (frames >= MAX_FRAMES || done) return;
        var camera = client.gameRenderer.mainCamera();
        boolean live = PortalTransitions.completedCount() > completedBefore;
        boolean world = client.level != null && client.level.dimension().equals(Level.OVERWORLD)
                && client.gui.screen() == null;
        boolean held = Boolean.getBoolean("clientSidePortals.testHoldCreativeArrivalScene");
        Vec3 eye = camera.position();
        float yaw = camera.yRot(), pitch = camera.xRot();
        // Accept camera interpolation only before the first anchored held frame;
        // once armed, a loading screen or moved camera is counted as a bad frame.
        if (frames == 0 && (!held || !world || Math.abs(Mth.wrapDegrees(yaw + 90)) > .1f
                || Math.abs(pitch) > .1f)) return;
        var atmosphere = ArrivalAtmosphereTrace.inputs(client);
        int index = frames++;
        if (live) liveFrames++;
        boolean finalLive = live && liveFrames == LIVE_FRAMES;
        if (frames == MAX_FRAMES || finalLive) done = true;
        Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                var counts = new int[4];
                for (int side = 0; side < 2; side++) {
                    int cx = image.getWidth() / 2 + (side == 0 ? -96 : 96) * image.getHeight() / 480;
                    int cy = image.getHeight() / 2 - 24 * image.getHeight() / 480;
                    for (int y = cy - 8; y <= cy + 8; y++)
                        for (int x = cx - 8; x <= cx + 8; x++) {
                            int pix = image.getPixel(x, y), r = pix >>> 16 & 255, g = pix >>> 8 & 255, b = pix & 255;
                            boolean cyan = ArrivalAtmosphereTrace.WET
                                    ? b >= g + 6 && b >= r + 20
                                    : g > r + 20 && b > r + 20;
                            if (cyan) counts[side]++;
                            // Low sun attenuates brightness; in atmosphere-only controls use
                            // gold chroma, not a daylight-only fixed brightness gap.
                            boolean gold = ArrivalAtmosphereTrace.ENABLED
                                    ? r >= g && (long) r + g >= 4L * b && g >= b + 8
                                    : r > b + 40 && g > b + 40;
                            if (gold) counts[2 + side]++;
                        }
                }
                String directory = System.getProperty("clientSidePortals.mediaDir", "");
                if (!directory.isBlank() && (index == 0 || finalLive)) {
                    try {
                        Files.createDirectories(Path.of(directory));
                        image.writeToFile(Path.of(directory).resolve(label + (index == 0 ? "-matching-pose-held" : "-matching-pose-live") + ".png"));
                    } catch (IOException error) {
                        throw new UncheckedIOException(error);
                    }
                }
                samples[index] = new Sample(id, eye, yaw, pitch, world, live, held,
                        counts[0], counts[1], counts[2], counts[3], ArrivalAtmosphereTrace.pixels(atmosphere, image));
            }
        });
    }

    void awaitHeld(ClientGameTestContext context) {
        context.waitFor(c -> frames >= 2, 30);
    }

    void disarm() { ACTIVE.compareAndSet(this, null); ArrivalAtmosphereTrace.disarm(); }

    void verify(ClientGameTestContext context) {
        try {
            context.waitFor(c -> {
                if (!done) return false;
                for (int i = 0; i < frames; i++) if (samples[i] == null) return false;
                return true;
            }, 160);
            var raw = new ArrayList<String>();
            for (int i = 0; i < frames; i++) raw.add(samples[i].toString());
            String directory = System.getProperty("clientSidePortals.mediaDir", "");
            if (!directory.isBlank()) {
                try {
                    Files.createDirectories(Path.of(directory));
                    Files.write(Path.of(directory).resolve(label + "-consecutive.txt"), raw);
                } catch (IOException problem) {
                    throw new UncheckedIOException(problem);
                }
            }
            if (!samples[0].held || !samples[1].held || liveFrames != LIVE_FRAMES)
                throw new AssertionError(label + " missed held/live endpoints; frames=" + frames + ", live=" + liveFrames + ", first=" + samples[0] + ", last=" + samples[frames - 1]);
            var anchor = samples[0];
            // A bicolor off-center target proves the visual pair and same camera,
            // even if general loading/frame counters happen to report success.
            AssertionError geometry = null;
            for (int i = 0; i < frames; i++) {
                var frame = samples[i];
                boolean cyanLeft = frame.leftCyan >= AREA * 3/4 && frame.rightGold >= AREA * 3/4;
                boolean cyanRight = frame.rightCyan >= AREA * 3/4 && frame.leftGold >= AREA * 3/4;
                boolean originalCyanLeft = anchor.leftCyan >= AREA * 3/4;
                if (frame.serial != anchor.serial + i || !frame.world || frame.eye.distanceToSqr(anchor.eye) > 0.0001
                        || Math.abs(Mth.wrapDegrees(frame.yaw + 90)) > .1f || Math.abs(frame.pitch) > .1f
                        || !(originalCyanLeft ? cyanLeft : cyanRight)
                        || ArrivalAtmosphereTrace.WET && frame.atmosphere.wallEdgeRows() < 8) {
                    geometry = new AssertionError(label + " lost pose, color identity, or stationary wall edge at frame "
                            + i + ": " + frame + "; anchor=" + anchor);
                    break;
                }
            }
            if (ArrivalAtmosphereTrace.ENABLED) {
                try { verifyAtmosphere(); }
                catch (AssertionError control) {
                    if (geometry == null) throw control;
                    geometry.addSuppressed(control);
                }
            }
            if (geometry != null) throw geometry;
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "{}: {} consecutive final renders retained the same paired offcenter destination landmarks ({} live)",
                    label, frames, liveFrames);
        } finally {
            disarm();
        }
    }

    private void verifyAtmosphere() {
        var start = samples[0].atmosphere.input();
        // This is a diagnostic: require exact controlled conditions and real
        // renders, not an arbitrary sky RGB tolerance. An observed jump must
        // remain in the data and cannot be normalized into a pass.
        if (start.alpha() != 255 || start.detached() == null)
            throw new AssertionError("No observed held destination atmosphere at fixed pose: " + start);
        boolean sawPartial = false, sawWeather = false;
        int priorAlpha = 255;
        int[] heldDelta = new int[9], blendDelta = new int[9], liveDelta = new int[9];
        var prior = samples[0].atmosphere.rgb();
        int firstBlend = -1, firstLive = -1, nativeDiscFrames = 0;
        int matchedFrames = 0;
        long priorMatched = start.matchedWeatherDraws();
        boolean expectMatchingTime = ArrivalAtmosphereTrace.WET
                && Boolean.getBoolean("clientSidePortals.testNativeArrivalWeatherTime");
        for (int i = 0; i < frames; i++) {
            var sample = samples[i];
            var input = sample.atmosphere.input();
            if (input.clock() != start.clock() || input.clock() % 24000 != ArrivalAtmosphereTrace.CLOCK % 24000
                    || !ArrivalAtmosphereTrace.rainMatches(input.rain()) || input.thunder() != 0f)
                throw new AssertionError("Clock/rain controls moved at frame " + sample.serial + ": " + input);
            if (input.alpha() > priorAlpha || sample.live && input.alpha() != 0
                    || input.alpha() > 0 && input.detached() == null)
                throw new AssertionError("Missing or invalid submitted blend at frame " + sample.serial + ": " + input);
            priorAlpha = input.alpha();
            if (input.nativeDisc()) nativeDiscFrames++;
            if (input.alpha() > 0 && input.alpha() < 255) {
                sawPartial = true;
                if (firstBlend == -1) firstBlend = i;
            }
            if (sample.live && firstLive == -1) firstLive = i;
            var delta = input.alpha() == 255 ? heldDelta : input.alpha() > 0 || i == firstLive ? blendDelta : liveDelta;
            for (int r = 0; r < delta.length; r++)
                delta[r] = Math.max(delta[r], maxChannelDifference(prior[r], sample.atmosphere.rgb()[r]));
            prior = sample.atmosphere.rgb();
            if (input.weatherPasses() > start.weatherPasses()) sawWeather = true;
            if (input.matchedWeatherDraws() > priorMatched) {
                var observed = input.matchedWeatherTime();
                if (observed == null || observed.gameTick() != input.actualWeatherGameTick()
                        || Math.abs(observed.partial() - input.actualWeatherPartial()) > 1e-6)
                    throw new AssertionError("Actual emitted precipitation used a different time than native: " + input);
                matchedFrames++;
            }
            priorMatched = input.matchedWeatherDraws();
        }
        LoggerFactory.getLogger("client_side_portals_test").info(
                "{} atmosphere {}: first blend {}, first live {}, max per-channel consecutive deltas held {}, blend (incl. first live) {}, live {}",
                label, ArrivalAtmosphereTrace.WET ? "wet" : "dry", firstBlend, firstLive,
                java.util.Arrays.toString(heldDelta), java.util.Arrays.toString(blendDelta), java.util.Arrays.toString(liveDelta));
        if (Boolean.getBoolean("clientSidePortals.testNativeArrivalSky") != (nativeDiscFrames > 0))
            throw new AssertionError("Selected stock disc did not match trace: native frames=" + nativeDiscFrames);
        if (expectMatchingTime ? matchedFrames < Math.max(1, firstLive - 2) : matchedFrames != 0)
            throw new AssertionError("Unexpected number of phase-matched precipitation draws: " + matchedFrames
                    + " across " + firstLive + " held/blend renders");
        LoggerFactory.getLogger("client_side_portals_test").info("{} matched-weather renders: {}", label, matchedFrames);
        verifyOpenRain(firstBlend, firstLive);
        if (!sawPartial || sawWeather != ArrivalAtmosphereTrace.WET)
            throw new AssertionError("No real fade or wrong detached precipitation control, partial=" + sawPartial
                    + " weatherPasses=" + sawWeather);
    }

    private void verifyOpenRain(int blend, int live) {
        if (!ArrivalAtmosphereTrace.WET) {
            for (int i = 0; i < frames; i++)
                if (samples[i].atmosphere.openRainCount() != 0)
                    throw new AssertionError("Dry rain witness contaminated at render " + samples[i].serial);
            return;
        }
        if (blend < 2 || live - blend < 2 || frames - live < 2)
            throw new AssertionError("Wet analysis missed a held/blend/live motion phase");
        var settledHeld = rainStats(0, blend);
        var transitioning = rainStats(blend, live);
        var settledLive = rainStats(live, frames);
        int area = samples[0].atmosphere.rainArea();
        // Prior live/held wet controls measured 828–1414 hits of 18060 at
        // these coordinates; dry hit zero. This floor is intentionally far
        // below steady rain, but rejects isolated stray particles or a missed crop.
        int visibleFloor = Math.max(16, area / 200);
        int reference = Math.min(settledHeld.median, settledLive.median);
        int jointFloor = Math.max(visibleFloor, reference / 2);
        // Even a single rain-free/suddenly much thinner frame matters during
        // the handoff. Do not average away a one-frame discontinuity.
        for (int i = 0; i < frames; i++) {
            int observed = samples[i].atmosphere.openRainCount();
            if (observed < jointFloor)
                throw new AssertionError("Open rain coverage dropped at render " + samples[i].serial + ": "
                        + observed + "/" + area + ", steady-reference floor " + jointFloor
                        + "; held " + settledHeld + ", blend " + transitioning + ", live " + settledLive);
        }
        for (var phase : new RainStats[]{settledHeld, transitioning, settledLive})
            if (phase.movingComparisons * 2 < phase.comparisons)
                throw new AssertionError("Rain froze across consecutive renders: " + phase);
        // Report the actual boundary changes as well as the independent
        // per-phase minima; each run's raw evidence remains private.
        LoggerFactory.getLogger("client_side_portals_test").info(
                "{} open-rain area {}, held {}, blend {}, live {}; first blend coverage {}→{}, first live {}→{}",
                label, area, settledHeld, transitioning, settledLive,
                samples[blend-1].atmosphere.openRainCount(), samples[blend].atmosphere.openRainCount(),
                samples[live-1].atmosphere.openRainCount(), samples[live].atmosphere.openRainCount());
    }

    private record RainStats(int minimum, int median, int maximum, int movingComparisons, int comparisons) {}

    private RainStats rainStats(int begin, int end) {
        int[] counts = new int[end - begin];
        int moving = 0, floor = Math.max(8, samples[begin].atmosphere.rainArea() / 1000);
        for (int i = begin; i < end; i++) {
            var sample = samples[i].atmosphere;
            counts[i - begin] = sample.openRainCount();
            if (i > begin && sample.rainMotion(samples[i-1].atmosphere) >= floor) moving++;
        }
        java.util.Arrays.sort(counts);
        return new RainStats(counts[0], counts[counts.length/2], counts[counts.length-1], moving, counts.length-1);
    }

    private static int maxChannelDifference(int a, int b) {
        return Math.max(Math.abs((a >>> 16) - (b >>> 16)),
                Math.max(Math.abs((a >>> 8 & 255) - (b >>> 8 & 255)), Math.abs((a & 255) - (b & 255))));
    }
}
