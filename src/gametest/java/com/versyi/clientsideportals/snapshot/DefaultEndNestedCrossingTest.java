package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.transition.PortalTransitions;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.level.Level;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Stock End -> Overworld real crossing, targeting the installed beta defaults, not the experimental mode. */
public final class DefaultEndNestedCrossingTest implements FabricClientGameTest {
    private static final int CAPACITY = 160;
    private static Trace active;
    private record Pixels(int terrain, int stockPurple) {}
    private record Sample(long frame, boolean held, boolean readyLive, boolean completed,
                          CompletableFuture<Pixels> pixels) {}
    private record Region(long frame, float left, float bottom, float right, float top) {}
    private static final class Trace {
        final List<Sample> frames = new ArrayList<>();
        final List<String> events = new ArrayList<>();
        final PortalCacheScope scope = PortalCacheScope.current(Minecraft.getInstance());
        final List<PreviewSession.PipIdentity> sourceLease = PreviewSession.pipCrossingWitness();
        final long files = PreviewSession.pipRetainFileAttempts();
        final long rejections = PortalTransitions.rejectedArrivalCount();
        final long rendered = PortalTransitions.endSnapshotFrameCount();
        final long commits = PortalTransitions.endSnapshotCommitCount();
        final long blends = PortalTransitions.endSnapshotBlendCount();
        final long completed = PortalTransitions.completedCount();
        long lastHeld = PreviewSession.pipHeldFrames(), lastLive = PreviewSession.pipLiveFrames();
        Region region;
        boolean overflow;
        String lastState;
        void note(String event) {
            if (events.size() < 24)
                events.add("worldFrame=" + PreviewSession.worldFrameCount() + " " + event);
        }
    }

    @Override public void runTest(ClientGameTestContext context) {
        for (String mode : List.of("testPipEndRoot", "testPipNetherHandoff", "testPipVertical",
                "testPipMixed", "testPipBranches", "testPipSharpen", "testNestedPortalPreviews")) {
            if (System.getProperty("clientSidePortals." + mode) != null)
                throw new AssertionError("The normal End handoff must not use runtime fixture flag " + mode);
        }
        PipEndCrossingTest.runCrossing(context, true);
    }

    static void arm() { active = new Trace(); }
    static void disarm() { active = null; }

    public static void retentionEvent(String phase, Minecraft client, net.minecraft.client.multiplayer.ClientLevel destination,
                                      NetherLanding landing, boolean accepted) {
        var trace = active;
        if (trace == null || trace.sourceLease.isEmpty()) return;
        var observed = PreviewSession.pipCrossingWitness();
        trace.note(phase + " root=" + (client.level == null ? null : client.level.dimension().identifier())
                + " expectedWorld=" + (destination == null ? null : destination.dimension().identifier())
                + " landing=" + landing + " scopeLive=" + (trace.scope != null
                && trace.scope.equals(PortalCacheScope.current(client)))
                + " sourceNodes=" + observed.size() + " matchesPreEntry=" + trace.sourceLease.equals(observed)
                + " retained=" + accepted + " stamp=" + stamp(trace));
    }

    private static String stamp(Trace trace) {
        return PreviewSession.pipRetainFileAttempts() == trace.files ? "unattempted"
                : String.valueOf(PreviewSession.pipLastRetainFiles());
    }

    private static void progress(Trace trace, Minecraft client) {
        if (trace.sourceLease.isEmpty()) return;
        long draws = PortalTransitions.endSnapshotFrameCount() - trace.rendered;
        long rejected = PortalTransitions.rejectedArrivalCount() - trace.rejections;
        var state = (client.level == null ? "no world" : client.level.dimension().identifier()) + " "
                + (client.gui.screen() == null ? "interactive" : client.gui.screen().getClass().getSimpleName())
                + " commit=" + (PortalTransitions.endSnapshotCommitCount() - trace.commits)
                + " rejected=" + rejected + " frame=" + (draws > 0)
                + " stamp=" + stamp(trace)
                + " heldNow=" + (PreviewSession.pipLastHeldTarget() != null)
                + " firstLive=" + (PreviewSession.pipLiveFrames() > trace.lastLive)
                + " finished=" + (PortalTransitions.completedCount() > trace.completed);
        if (!state.equals(trace.lastState)) {
            trace.note(state);
            trace.lastState = state;
        }
    }

    static String diagnostic() {
        var trace = active;
        if (trace == null) return "no armed nested trace";
        return "retention/order=" + trace.events + "; sampled first final frames="
                + trace.frames.stream().limit(10).map(frame -> "#" + frame.frame + " held=" + frame.held
                        + " live=" + frame.readyLive + " completed=" + frame.completed + " "
                        + (frame.pixels.isCompletedExceptionally() ? "unmeasurable"
                        : frame.pixels.getNow(null))).toList()
                + "; held=" + PreviewSession.pipHeldFrames() + " live=" + PreviewSession.pipLiveFrames()
                + " renderedDelta=" + (PortalTransitions.endSnapshotFrameCount() - trace.rendered);
    }

    static void camera(LevelRenderContext context, PortalOpening portal) {
        var trace = active;
        var client = Minecraft.getInstance();
        if (trace == null || client.level == null || !client.level.dimension().equals(Level.OVERWORLD)) return;
        long frame = PreviewSession.worldFrameCount();
        // An invalid or offscreen ROI must not be silently carried from a preceding frame.
        trace.region = new Region(frame, 0, 0, 0, 0);
        var camera = context.levelState().cameraRenderState;
        if (camera == null || !camera.initialized || !camera.isFirstPerson) return;
        var sign = camera.pos.z - NetherViewTransform.center(portal).z;
        var points = PreviewSession.mask(portal, camera.pos, Math.copySign(.126, sign));
        var clip = HostProjection.withView(camera.projectionMatrix, camera.viewRotationMatrix);
        float left = Float.POSITIVE_INFINITY, right = Float.NEGATIVE_INFINITY;
        float bottom = Float.POSITIVE_INFINITY, top = Float.NEGATIVE_INFINITY;
        for (var point : points) {
            var q = new Vector4f(point.x(), point.y(), point.z(), 1).mul(clip);
            if (!q.isFinite() || q.w <= 0) return;
            left = Math.min(left, q.x / q.w);
            right = Math.max(right, q.x / q.w);
            bottom = Math.min(bottom, q.y / q.w);
            top = Math.max(top, q.y / q.w);
        }
        if (right - left < .08f || top - bottom < .08f || left <= -1 || right >= 1 || bottom <= -1 || top >= 1) return;
        trace.region = new Region(frame, left, bottom, right, top);
    }

    /** Invoked by a test-only RETURN mixin, after the real HUD arrival blend or native presentation. */
    public static void finalFrame() {
        var trace = active;
        var client = Minecraft.getInstance();
        if (trace == null) return;
        progress(trace, client);
        if (client.level == null || !client.level.dimension().equals(Level.OVERWORLD)) return;
        // A native loading/credits screen is a distinct control, not a visible portal frame.
        if (client.gui.screen() != null) return;
        if (trace.frames.size() >= CAPACITY) { trace.overflow = true; return; }
        long frame = PreviewSession.worldFrameCount();
        var region = trace.region;
        trace.region = null;
        boolean held = PreviewSession.pipHeldFrames() != trace.lastHeld;
        boolean live = PreviewSession.pipLiveFrames() != trace.lastLive;
        trace.lastHeld = PreviewSession.pipHeldFrames();
        trace.lastLive = PreviewSession.pipLiveFrames();
        var pixels = new CompletableFuture<Pixels>();
        trace.frames.add(new Sample(frame, held, live, PortalTransitions.completedCount() > trace.completed, pixels));
        if (region == null || region.frame != frame || region.left == region.right) {
            pixels.completeExceptionally(new AssertionError("No current projection of the actual visible Nether aperture on world frame " + frame));
            return;
        }
        Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int x = Math.round((.5f + .25f * (region.left + region.right)) * image.getWidth());
                int y = Math.round((.5f - .25f * (region.bottom + region.top)) * image.getHeight());
                int terrain = 0, purple = 0;
                for (int dy = -3; dy <= 3; dy++) for (int dx = -3; dx <= 3; dx++) {
                    int color = image.getPixel(x + dx, y + dy);
                    int r = color >>> 16 & 255, g = color >>> 8 & 255, b = color & 255;
                    if (g > 65 && g > r + 27 && g > b + 13) terrain++;
                    if (b > r + 6 && r > g + 15 && b > g + 24) purple++;
                }
                pixels.complete(new Pixels(terrain, purple));
            } catch (RuntimeException failure) {
                pixels.completeExceptionally(failure);
            }
        });
    }

    static void assertStockControl(ClientGameTestContext context) {
        context.waitFor(client -> active != null && active.frames.stream()
                .map(Sample::pixels).anyMatch(pixels -> pixels.isDone() && !pixels.isCompletedExceptionally()
                        && pixels.join().stockPurple >= 20 && pixels.join().terrain < 5), 120);
        int stock = context.computeOnClient(client -> {
            int sample = active.frames.stream().map(Sample::pixels)
                    .filter(pixels -> pixels.isDone() && !pixels.isCompletedExceptionally())
                    .map(CompletableFuture::join).mapToInt(Pixels::stockPurple).max().orElse(0);
            disarm();
            return sample;
        });
        org.slf4j.LoggerFactory.getLogger("client_side_portals_test").info(
                "Native first End return control: {} purple pixels in the same real projected aperture before a confirmed route could be retained.", stock);
    }

    static void assertTrace(ClientGameTestContext context) {
        context.waitFor(client -> active != null && active.frames.stream().filter(Sample::completed).count() >= 6, 180);
        var trace = context.computeOnClient(client -> {
            var finished = active;
            disarm();
            return finished;
        });
        if (trace.overflow || PortalTransitions.endSnapshotCommitCount() != trace.commits + 1
                || PortalTransitions.endSnapshotBlendCount() <= trace.blends || trace.frames.isEmpty())
            throw new AssertionError("Expected exact actual End commit and blend with a bounded complete trace.");
        boolean held = false, live = false;
        long previous = -1;
        for (var sample : trace.frames) {
            context.waitFor(client -> sample.pixels.isDone(), 80);
            var roi = sample.pixels.join();
            if (previous >= 0 && sample.frame != previous + 1)
                throw new AssertionError("Missed a complete destination game frame: " + previous + " -> " + sample.frame);
            if (roi.terrain < 30 || roi.stockPurple != 0)
                throw new AssertionError("A visible destination frame lacked the nested Emerald view or flashed stock film: "
                        + sample + " " + roi);
            held |= sample.held;
            live |= sample.readyLive && sample.completed;
            previous = sample.frame;
        }
        if (!held || !live) throw new AssertionError("Missing actual retained held or final adopted live publication.");
        org.slf4j.LoggerFactory.getLogger("client_side_portals_test").info(
                "Default End handoff: {} consecutive final frames with exact known aperture, zero stock-purple pixels, including real held/blend/live.", trace.frames.size());
    }
}
