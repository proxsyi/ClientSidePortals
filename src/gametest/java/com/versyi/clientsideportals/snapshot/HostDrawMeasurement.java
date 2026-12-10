package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.WeakHashMap;

/** Optional measurement in a disposable Sodium fixture. Never changes terrain commands. */
@SuppressWarnings("UnstableApiUsage")
public final class HostDrawMeasurement {
    private static final double PAD = 0.5, RIM = 0.125;
    private static final int SAMPLE_FRAMES = 80;
    private static HostDrawMeasurement active;
    private static Object solid;
    private static final WeakHashMap<Object, List<Section>> solidBatches = new WeakHashMap<>();
    private record Section(int x, int y, int z) {}
    private static boolean registered;
    private final PortalOpening portal;
    private final long started = System.nanoTime();
    private final int fullWidth, fullHeight;
    private long completeFrames = PreviewSession.frameCount();
    private long firstExactNs, firstActiveNs;
    private long sectionCommands, candidates, classificationNs;
    private long pendingCommands, pendingCandidates, pendingNs;
    private int frames, observedExactFrames;
    private boolean readyForCommands;
    private long renderCalls;

    private HostDrawMeasurement(PortalOpening portal, Minecraft client) {
        this.portal = portal;
        var target = client.gameRenderer.mainRenderTarget();
        fullWidth = target.width;
        fullHeight = target.height;
    }

    static boolean enabled() { return Boolean.getBoolean("clientSidePortals.hostDrawMeasurement"); }

    static void collect(ClientGameTestContext context, TestServerContext server, PortalOpening portal) {
        if (!enabled()) return;
        var loader = FabricLoader.getInstance();
        if (loader.isModLoaded("iris") || loader.getModContainer("sodium")
                .filter(mod -> mod.getMetadata().getVersion().getFriendlyString().equals("0.9.4+mc26.3")).isEmpty())
            throw new IllegalStateException("Host draw measurement requires the pinned Sodium profile without Iris");
        if (portal.axis() != Direction.Axis.X) throw new IllegalArgumentException("Fixture requires an X aperture");
        // An opaque wall just beyond the portal prevents this pose from even
        // submitting deeper source terrain. For the benchmark only, remove that
        // marker and keep repeatable sparse occupied sections deep behind the
        // aperture without building another wall.
        server.runCommand("fill -2 81 7 10 88 7 minecraft:air");
        for (int z : new int[]{24, 40, 56, 72, 88}) {
            server.runCommand("fill 4 79 " + z + " 7 82 " + z + " minecraft:stone");
            server.runCommand("fill 8 81 " + (z+3) + " 11 85 " + (z+3) + " minecraft:stone");
        }
        Runnable motion = () -> {
            for (int i = 0; i < 8; i++) {
                double x = i % 2 == 0 ? 3.4 : 4.6;
                server.runCommand("tp @a " + x + " 82 -2.0 0 0");
                context.waitTicks(2);
            }
        };
        server.runCommand("tp @a 4.0 82 -2.0 0 0");
        context.waitTicks(30);
        String baseline = FramePacing.measure(context, motion);
        server.runCommand("tp @a 4.0 82 -2.0 0 0");
        context.waitTicks(12);
        context.runOnClient(client -> {
            if (!registered) {
                LevelRenderEvents.END_MAIN.register(render -> {
                    if (active != null) active.endFrame();
                });
                registered = true;
            }
            AutomaticPreviews.enable(false);
            PreviewSession.stop();
        });
        context.waitTicks(9);
        context.runOnClient(client -> {
            active = new HostDrawMeasurement(portal, client);
            AutomaticPreviews.enable(true);
        });
        try {
            context.waitFor(client -> active.firstExactNs > 0, 300);
            String pacing = FramePacing.measure(context, motion);
            context.waitFor(client -> active.frames >= SAMPLE_FRAMES, 300);
            context.runOnClient(client -> {
                if (active.observedExactFrames == 0 || active.sectionCommands == 0)
                    throw new AssertionError("No paired source SOLID submission: frames=" + active.frames
                            + ", firstExactNs=" + active.firstExactNs + ", observed batch draws=" + active.renderCalls
                            + ", tracked SOLID batches=" + solidBatches.size());
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Host draw audit: {}; baseline moving window {}; instrumented moving window {}",
                        active.report(), baseline, pacing);
            });
            server.runCommand("fill 2 81 -26 6 81 -22 minecraft:stone");
            measureDistantApproach(context, server, portal, true);
            measureDistantApproach(context, server, portal, false);
        } finally {
            context.runOnClient(client -> active = null);
            server.runCommand("tp @a 4.0 82 -6.0 0 -6");
        }
    }

    private static void measureDistantApproach(ClientGameTestContext context, TestServerContext server,
                                                PortalOpening portal, boolean control) {
        String hold = "clientSidePortals.testHoldDistantWarmup";
        context.runOnClient(client -> {
            active = null;
            System.setProperty(hold, Boolean.toString(control));
            AutomaticPreviews.enable(false);
            PreviewSession.stop();
        });
        try {
            // Fixed floor and opposite yaw prevent a lucky direct ray or
            // different gravity/approach conditions between the two runs.
            server.runCommand("tp @a 4.0 82 -24.5 180 0");
            context.waitFor(client -> client.player != null && Math.abs(client.player.getZ() + 24.5) < 0.1
                    && Math.abs(Math.abs(client.player.getYRot()) - 180) < 1, 80);
            context.waitTicks(12);
            long drawBefore = context.computeOnClient(client -> PreviewSession.frameCount());
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            context.waitTicks(52);
            int prewarmed = context.computeOnClient(client -> PreviewSession.distantMeshedSectionCount());
            if (context.computeOnClient(client -> PreviewSession.frameCount() != drawBefore
                    || PreviewSession.activeTarget() != null || PreviewSession.isActiveFor(client.level, portal)))
                throw new AssertionError("Outer prewarm activated or drew an aperture outside its allowed distance");
            if (control && prewarmed != 0)
                throw new AssertionError("The control unexpectedly detected the portal while facing away");
            if (!control && prewarmed < 2)
                throw new AssertionError("Remembered distant aperture did not warm real resident sections: " + prewarmed);

            context.runOnClient(client -> active = new HostDrawMeasurement(portal, client));
            server.runCommand("tp @a 4.0 82 -2.0 0 0");
            context.waitFor(client -> active.firstExactNs > 0, 300);
            context.runOnClient(client -> LoggerFactory.getLogger("client_side_portals_test").info(
                    "Hidden approach wide-aperture {}: {} resident sections before entering draw range; "
                            + "command to first full-resolution exact frame {} ms",
                    control ? "control" : "remembered link", prewarmed, active.firstExactNs / 1_000_000.0));
        } finally {
            context.runOnClient(client -> System.clearProperty(hold));
        }
    }

    public static void beginBatch(Object batch, Object pass) {
        // Record actual post-facing-cull membership at command creation;
        // render draws the batch again even when Sodium reuses it unchanged.
        if (solid == null) {
            try {
                solid = pass.getClass().getClassLoader()
                        .loadClass("net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses")
                        .getField("SOLID").get(null);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Cannot resolve pinned Sodium opaque pass", e);
            }
        }
        if (pass == solid) solidBatches.computeIfAbsent(batch, ignored -> new ArrayList<>()).clear();
        else solidBatches.remove(batch);
    }

    public static void track(Object batch, int x, int y, int z) {
        var sections = solidBatches.get(batch);
        if (sections != null) sections.add(new Section(x, y, z));
    }

    public static void draw(Object batch) {
        HostDrawMeasurement m = active;
        if (m == null) return;
        m.renderCalls++;
        if (!m.readyForCommands) return;
        var sections = solidBatches.get(batch);
        if (sections == null || sections.isEmpty()) return;
        long start = System.nanoTime();
        var eye = Minecraft.getInstance().gameRenderer.mainCamera().position();
        for (Section section : sections) {
            m.pendingCommands++;
            if (m.contains(eye, section.x(), section.y(), section.z())) m.pendingCandidates++;
        }
        m.pendingNs += System.nanoTime() - start;
    }

    private boolean contains(Vec3 eye, int sectionX, int sectionY, int sectionZ) {
        double plane = portal.corner().getZ() + 0.5;
        double side = Math.signum(plane - eye.z);
        if (Math.abs(plane - eye.z) <= 0.5) return false;
        // Bias the source-facing plane outward; reject edge-bound geometry. The
        // half-block pad is a fixture convention, not a bound for arbitrary models.
        plane -= side * 0.13;
        double left = portal.corner().getX() + RIM, right = portal.corner().getX() + portal.width() - RIM;
        double bottom = portal.corner().getY() + RIM, top = portal.corner().getY() + portal.height() - RIM;
        for (int iz = 0; iz < 2; iz++) {
            double z = sectionZ * 16.0 + (iz == 0 ? -PAD : 16 + PAD);
            if ((z - plane) * side <= 0.26) return false;
            double f = (plane - eye.z) / (z - eye.z);
            for (int ix = 0; ix < 2; ix++) {
                double x = sectionX * 16.0 + (ix == 0 ? -PAD : 16 + PAD);
                double px = eye.x + (x - eye.x) * f;
                if (px <= left || px >= right) return false;
            }
            for (int iy = 0; iy < 2; iy++) {
                double y = sectionY * 16.0 + (iy == 0 ? -PAD : 16 + PAD);
                double py = eye.y + (y - eye.y) * f;
                if (py <= bottom || py >= top) return false;
            }
        }
        return true;
    }

    private void endFrame() {
        long total = PreviewSession.frameCount();
        var client = Minecraft.getInstance();
        boolean matched = PreviewSession.isActiveFor(client.level, portal);
        if (matched && firstActiveNs == 0) firstActiveNs = System.nanoTime() - started;
        boolean exact = total > completeFrames && matched
                && PreviewSession.lastTraversal() != null && PreviewSession.lastTraversal().reveal() == 0;
        completeFrames = total;
        if (exact) {
            var target = PreviewSession.activeTarget().target();
            if (target.width != fullWidth || target.height != fullHeight)
                throw new AssertionError("Exact preview was not full framebuffer size");
            if (firstExactNs == 0) firstExactNs = System.nanoTime() - started;
            if (pendingCommands > 0) observedExactFrames++;
            sectionCommands += pendingCommands;
            candidates += pendingCandidates;
            classificationNs += pendingNs;
        }
        readyForCommands = exact;
        if (firstExactNs != 0) frames++;
        pendingCommands = pendingCandidates = pendingNs = 0;
    }

    private String report() {
        return String.format(Locale.ROOT,
                "fresh preview from warm disk snapshot: detection/read/light to activation %.2f ms, activation to exact %.2f ms, "
                        + "total %.2f ms at %dx%d; %d paired exact frames with cached-or-rebuilt SOLID section submissions; "
                        + "%d / %d fixture-bound candidates; instrumented average %.3f µs per section",
                firstActiveNs / 1_000_000.0, (firstExactNs - firstActiveNs) / 1_000_000.0,
                firstExactNs / 1_000_000.0, fullWidth, fullHeight, observedExactFrames,
                candidates, sectionCommands, classificationNs / (Math.max(1, sectionCommands) * 1_000.0));
    }
}
