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
                            if (g > r + 20 && b > r + 20) counts[side]++;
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
            for (int i = 0; i < frames; i++) {
                var frame = samples[i];
                boolean cyanLeft = frame.leftCyan >= AREA * 3/4 && frame.rightGold >= AREA * 3/4;
                boolean cyanRight = frame.rightCyan >= AREA * 3/4 && frame.leftGold >= AREA * 3/4;
                boolean originalCyanLeft = anchor.leftCyan >= AREA * 3/4;
                if (frame.serial != anchor.serial + i || !frame.world || frame.eye.distanceToSqr(anchor.eye) > 0.0001
                        || Math.abs(Mth.wrapDegrees(frame.yaw + 90)) > .1f || Math.abs(frame.pitch) > .1f
                        || !(originalCyanLeft ? cyanLeft : cyanRight)) {
                    throw new AssertionError(label + " lost pose or destination in consecutive frame " + i + ": " + frame + "; anchor=" + anchor);
                }
            }
            if (ArrivalAtmosphereTrace.ENABLED) verifyAtmosphere();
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
        }
        LoggerFactory.getLogger("client_side_portals_test").info(
                "{} atmosphere {}: first blend {}, first live {}, max per-channel consecutive deltas held {}, blend (incl. first live) {}, live {}",
                label, ArrivalAtmosphereTrace.WET ? "wet" : "dry", firstBlend, firstLive,
                java.util.Arrays.toString(heldDelta), java.util.Arrays.toString(blendDelta), java.util.Arrays.toString(liveDelta));
        if (Boolean.getBoolean("clientSidePortals.testNativeArrivalSky") != (nativeDiscFrames > 0))
            throw new AssertionError("Selected stock disc did not match trace: native frames=" + nativeDiscFrames);
        if (!sawPartial || sawWeather != ArrivalAtmosphereTrace.WET)
            throw new AssertionError("No real fade or wrong detached precipitation control, partial=" + sawPartial
                    + " weatherPasses=" + sawWeather);
    }

    private static int maxChannelDifference(int a, int b) {
        return Math.max(Math.abs((a >>> 16) - (b >>> 16)),
                Math.max(Math.abs((a >>> 8 & 255) - (b >>> 8 & 255)), Math.abs((a & 255) - (b & 255))));
    }
}
