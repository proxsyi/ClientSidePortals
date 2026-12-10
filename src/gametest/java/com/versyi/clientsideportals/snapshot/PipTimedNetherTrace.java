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
    private Overlay input;
    private boolean overflow, gap;
    private final ArrayList<CompletableFuture<String>> probes = new ArrayList<>();

    private record Overlay(RenderTarget target, int width, int height, String pose) {}
    private record View(long serial, PipScreenMask mask, RenderTarget target, String camera) {}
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

    void camera(PipScreenMask aperture, RenderTarget target, long serial, String camera) {
        if (active == this && aperture != null && target != null)
            pending = new View(serial, aperture, target, camera);
    }

    public static void noteBase(int alpha, RenderTarget target, int width, int height, String pose) {
        if (active != null) {
            active.selectedAlpha = alpha;
            active.input = new Overlay(target, width, height, pose);
        }
    }
    public static void notePeel(int remaining) { if (active != null) active.selectedPeel = remaining; }

    public static void afterGameRenderer() {
        if (active != null) {
            int alpha = active.selectedAlpha, peel = active.selectedPeel;
            var input = active.input;
            active.selectedAlpha = -1;
            active.selectedPeel = -1;
            active.input = null;
            active.record(alpha, peel, input);
        }
    }

    private void record(int alpha, int peel, Overlay input) {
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
        if (holds == 1 && stillHeld || blending && blends == 1 || adopted && lives == 1)
            capturePair(view, phase, alpha, peel, input, client.gui.hud.isHidden());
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
        context.waitFor(client -> captures.stream().allMatch(frame -> frame.green.isDone())
                && probes.stream().allMatch(CompletableFuture::isDone), 100);
        if (overflow || gap || !filmOrder || !fadeOrder || greatestPeel <= lastPeel || lastPeel < 1
                || holds < 3 || blends < 1 || lives < LIVE_FRAMES)
            throw new AssertionError("Timed PIP final-frame gap/budget/phase: " + summary(captures));
        for (var frame : captures) {
            if (frame.area < 512 || frame.green.join() < 20 || !expected.equals(frame.identities))
                throw new AssertionError("A completed timed final frame lost exact pixels/resources at "
                        + frame.serial + ": " + summary(captures) + " / " + probes.stream().map(CompletableFuture::join).toList());
        }
        org.slf4j.LoggerFactory.getLogger("client_side_portals_test").info(
                "Timed Nether final PIP trace: {} held, {} blend, {} live, real peel {}→{}, every captured frame retained scoped resources, min pixels {}",
                holds, blends, lives, greatestPeel, lastPeel, captures.stream().mapToInt(frame -> frame.green.join()).min().orElse(0));
    }

    private void capturePair(View view, String phase, int alpha, int peel, Overlay overlay, boolean hudHidden) {
        org.slf4j.LoggerFactory.getLogger("client_side_portals_test").info(
                "Timed overlay {} {} camera={} HUD hidden={} host={}x{} mask={} selected tex={}x{} sameHeld={} gui={}x{} pose={} alpha/peel={}/{}",
                phase, view.serial, view.camera, hudHidden, view.target.width, view.target.height, view.mask.coverage(),
                overlay == null ? 0 : overlay.target.width, overlay == null ? 0 : overlay.target.height,
                overlay != null && overlay.target == PreviewSession.pipLastHeldTarget(),
                overlay == null ? 0 : overlay.width, overlay == null ? 0 : overlay.height,
                overlay == null ? "none" : overlay.pose, alpha, peel);
        if (overlay != null) probes.add(savePhase(phase + "-sampled", overlay.target, view.mask));
        probes.add(savePhase(phase + "-final", view.target, view.mask));
    }

    private static CompletableFuture<String> savePhase(String label, RenderTarget target, PipScreenMask mask) {
        var answer = new CompletableFuture<String>();
        Screenshot.takeScreenshot(target, image -> {
            try (image) {
                var dir = java.nio.file.Path.of("pip-timed-overlay-witness");
                java.nio.file.Files.createDirectories(dir);
                image.writeToFile(dir.resolve(label + ".png"));
                int inside = 0, outside = 0, flipped = 0, solidGreen = 0, broad = 0;
                int left = image.getWidth(), top = image.getHeight(), right = -1, bottom = -1;
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    int c = image.getPixel(x, y), r = c >>> 16 & 255, g = c >>> 8 & 255, b = c & 255;
                    if (g > r + 12 && g > b + 15 && mask.containsPixel(x, y)) broad++;
                    if (!(g > 80 && g > r + 35 && r > b + 25)) continue;
                    solidGreen++;
                    if (mask.containsPixel(x, y)) inside++; else outside++;
                    if (mask.containsPixel(x, image.getHeight() - 1 - y)) flipped++;
                    left = Math.min(left, x); top = Math.min(top, y);
                    right = Math.max(right, x); bottom = Math.max(bottom, y);
                }
                answer.complete(label + " strict=[" + inside + " inside," + outside + " outside," + flipped
                        + " mirrored," + solidGreen + " total] broadInside=" + broad + ", bounds="
                        + left + "," + top + "…" + right + "," + bottom);
            } catch (java.io.IOException | RuntimeException failure) { answer.completeExceptionally(failure); }
        });
        return answer;
    }

    private String summary(List<Frame> frames) {
        return "held=" + holds + ", blend=" + blends + ", live=" + lives + ", overflow=" + overflow + ", gap=" + gap + ", film="
                + greatestPeel + "→" + lastPeel + ", monotone=" + filmOrder + "/" + fadeOrder
                + ", trace=" + frames.stream().map(frame -> frame.serial + ":" + frame.phase + "(" + frame.alpha + "):"
                + (frame.green.isDone() ? frame.green.join() : "pending") + "px/" + frame.identities.size()).toList();
    }
}
