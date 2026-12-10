package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.versyi.clientsideportals.transition.PortalTransitions;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Disposable-only final-world-frame observer. It never changes route or renderer decisions. */
public final class PipTimedNetherTrace {
    private static final int MAX_FRAMES = 192;
    private static final int LIVE_FRAMES = 6;
    private static PipTimedNetherTrace active;

    private final List<PreviewSession.PipIdentity> expected;
    private final ArrayList<Frame> trace = new ArrayList<>();
    private final long doneAt;
    private long liveAt, lastSerial = -1;
    private int holds, blends, lives;
    private int selectedAlpha = -1, selectedPeel = -1;
    private int greatestPeel = -1, lastPeel = -1, lastBlendAlpha = 255;
    private boolean filmOrder = true, fadeOrder = true;
    private View pending;
    private boolean overflow, gap;

    private record View(long serial, PipScreenMask mask, RenderTarget target) {}
    private record Frame(long serial, String phase, int alpha, double area,
                         List<PreviewSession.PipIdentity> identities, CompletableFuture<Integer> green) {}

    PipTimedNetherTrace(List<PreviewSession.PipIdentity> expected) {
        this.expected = List.copyOf(expected);
        doneAt = PortalTransitions.completedCount();
        liveAt = PreviewSession.pipLiveFrames();
    }

    void install() { active = this; }
    void close() { if (active == this) active = null; }
    int holds() { return holds; }
    boolean finished() { return lives >= LIVE_FRAMES || overflow || gap; }

    void camera(PipScreenMask aperture, RenderTarget target, long serial) {
        if (active == this && aperture != null && target != null)
            pending = new View(serial, aperture, target);
    }

    public static void noteBase(int alpha) { if (active != null) active.selectedAlpha = alpha; }
    public static void notePeel(int remaining) { if (active != null) active.selectedPeel = remaining; }

    public static void afterGameRenderer() {
        if (active != null) {
            int alpha = active.selectedAlpha, peel = active.selectedPeel;
            active.selectedAlpha = -1;
            active.selectedPeel = -1;
            active.record(alpha, peel);
        }
    }

    private void record(int alpha, int peel) {
        var client = Minecraft.getInstance();
        if (client.level == null || !client.level.dimension().equals(Level.NETHER) || finished()) return;
        if (peel > 0) {
            filmOrder &= lastPeel < 0 || peel <= lastPeel;
            greatestPeel = Math.max(greatestPeel, peel);
            lastPeel = peel;
        }
        var view = pending;
        if (client.gui.screen() != null || view == null || view.serial == lastSerial) return;
        long live = PreviewSession.pipLiveFrames();
        boolean stillHeld = alpha == 255;
        boolean blending = alpha > 0 && alpha < 255;
        boolean adopted = alpha < 0 && live > liveAt && PortalTransitions.completedCount() > doneAt;
        liveAt = live;
        if (blending) {
            fadeOrder &= alpha <= lastBlendAlpha;
            lastBlendAlpha = alpha;
        }
        if (trace.isEmpty() && !stillHeld) return; // only start with an actual fully held final frame
        String phase = blending ? "blend" : stillHeld ? "held" : adopted ? "live" : "gap";
        gap |= lastSerial >= 0 && view.serial != lastSerial + 1 || phase.equals("gap");
        lastSerial = view.serial;
        if (trace.size() >= MAX_FRAMES) { overflow = true; return; }
        if (stillHeld) holds++;
        if (blending) blends++;
        if (adopted && !blending) lives++;
        var pixels = new CompletableFuture<Integer>();
        trace.add(new Frame(view.serial, phase, alpha, view.mask.coverage().coveredPixels(),
                PreviewSession.pipCrossingWitness(), pixels));
        Screenshot.takeScreenshot(view.target, image -> {
            try (image) {
                int seen = 0;
                var bounds = view.mask.coverage();
                for (int y = (int) Math.floor(bounds.top()); y < Math.ceil(bounds.bottom()) && y < image.getHeight(); y++)
                    for (int x = (int) Math.floor(bounds.left()); x < Math.ceil(bounds.right()) && x < image.getWidth(); x++) {
                        if (!view.mask.containsPixel(x, y)) continue;
                        int c = image.getPixel(x, y), r = c >>> 16 & 255, g = c >>> 8 & 255, b = c & 255;
                        if (g > 80 && g > r + 35 && r > b + 25) seen++;
                    }
                pixels.complete(seen);
            } catch (RuntimeException failure) { pixels.completeExceptionally(failure); }
        });
    }

    void verify(ClientGameTestContext context) {
        context.waitFor(client -> finished(), 230);
        var captures = context.computeOnClient(client -> List.copyOf(trace));
        context.waitFor(client -> captures.stream().allMatch(frame -> frame.green.isDone()), 100);
        if (overflow || gap || !filmOrder || !fadeOrder || greatestPeel <= lastPeel || lastPeel < 1
                || holds < 3 || blends < 1 || lives < LIVE_FRAMES)
            throw new AssertionError("Timed PIP final-frame gap/budget/phase: " + summary(captures));
        for (var frame : captures) {
            if (frame.area < 512 || frame.green.join() < 20 || !expected.equals(frame.identities))
                throw new AssertionError("A completed timed final frame lost exact pixels/resources at "
                        + frame.serial + ": " + summary(captures));
        }
        org.slf4j.LoggerFactory.getLogger("client_side_portals_test").info(
                "Timed Nether final PIP trace: {} held, {} blend, {} live, real peel {}→{}, every captured frame retained scoped resources, min pixels {}",
                holds, blends, lives, greatestPeel, lastPeel, captures.stream().mapToInt(frame -> frame.green.join()).min().orElse(0));
    }

    private String summary(List<Frame> frames) {
        return "held=" + holds + ", blend=" + blends + ", live=" + lives + ", overflow=" + overflow + ", gap=" + gap + ", film="
                + greatestPeel + "→" + lastPeel + ", monotone=" + filmOrder + "/" + fadeOrder
                + ", trace=" + frames.stream().map(frame -> frame.serial + ":" + frame.phase + "(" + frame.alpha + "):"
                + (frame.green.isDone() ? frame.green.join() : "pending") + "px/" + frame.identities.size()).toList();
    }
}
