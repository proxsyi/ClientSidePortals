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
                          int leftGold, int rightGold) {}

    private InstantParityCapture(String label, long completedBefore) {
        this.label = label;
        this.completedBefore = completedBefore;
    }

    static InstantParityCapture start(Minecraft client, String label, long completedBefore) {
        InstantParityCapture capture = new InstantParityCapture(label, completedBefore);
        if (!ACTIVE.compareAndSet(null, capture)) throw new AssertionError("Render witness already armed");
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
                            if (r > b + 40 && g > b + 40) counts[2 + side]++;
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
                        counts[0], counts[1], counts[2], counts[3]);
            }
        });
    }

    void awaitHeld(ClientGameTestContext context) {
        context.waitFor(c -> frames >= 2, 30);
    }

    void disarm() { ACTIVE.compareAndSet(this, null); }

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
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "{}: {} consecutive final renders retained the same paired offcenter destination landmarks ({} live)",
                    label, frames, liveFrames);
        } finally {
            ACTIVE.compareAndSet(this, null);
        }
    }
}
