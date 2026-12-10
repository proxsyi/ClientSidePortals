package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;
import com.versyi.clientsideportals.compat.iris.IrisHostResolve;
import java.util.concurrent.CompletableFuture;

/** Checks real-pack composition, without changing pack shaders or their shadows. */
final class IrisNetherSurfaceProbe {
    static final String GATE = "clientSidePortals.probeIrisNetherPostResolve";

    private IrisNetherSurfaceProbe() {}

    static void verify(ClientGameTestContext context, TestServerContext server, PortalOpening opening,
                       String name, boolean foreground) {
        boolean restoreHud = context.computeOnClient(c -> {
            IrisRouteFixture.verify();
            if (c.gui.hud.isHidden()) return false;
            c.gui.hud.toggle();
            return true;
        });
        try {
            context.waitTicks(10);
            var direct = capture(context, false);
            long priorLate = lateFrames(context);
            System.setProperty(GATE, "true");
            awaitLate(context, opening, priorLate);
            var resolved = capture(context, false);
            var detached = capture(context, true);
            PortalShowcaseCapture.still(context, name + "-detached", c -> PreviewSession.activeTarget().target());
            PortalShowcaseCapture.still(context, name + "-late");
            // Change scheduling only and verify that the prior path is restored.
            System.clearProperty(GATE);
            long priorDirect = context.computeOnClient(c -> PreviewSession.frameCount());
            long lastLate = lateFrames(context);
            context.waitFor(c -> PreviewSession.frameCount() > priorDirect + 5, 240);
            if (lateFrames(context) != lastLate)
                throw new AssertionError("Late Nether opt-out kept submitting after Iris resolve");
            var optout = capture(context, false);
            setPreview(context, false);
            context.waitTicks(10);
            var stock = capture(context, false);
            PortalShowcaseCapture.still(context, name + "-stock");
            int after = rgbMatching(detached, resolved), fallback = rgbMatching(detached, stock);
            int directParity = rgbMatching(detached, direct);
            int optoutParity = rgbMatching(detached, optout);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Iris Nether {} marker parity: direct {}, after Iris {}, stock {}, opt-out {}, of {}",
                    name, directParity, after, fallback, optoutParity, stock.length);
            if (after < stock.length * .95 || fallback >= stock.length * .80
                    || Math.abs(directParity - optoutParity) > stock.length * .12)
                throw new AssertionError("Late aperture missing distinct native terrain or opt-out control");
            if (foreground) verifyForeground(context, server, opening, name);
        } finally {
            System.clearProperty(GATE);
            setPreview(context, true);
            if (restoreHud) context.runOnClient(c -> { if (c.gui.hud.isHidden()) c.gui.hud.toggle(); });
        }
    }

    private static void verifyForeground(ClientGameTestContext context, TestServerContext server,
                                         PortalOpening opening, String name) {
        var blocker = new BlockPos(4, 84, -2);
        var fill = "fill 3 82 -2 4 86 -2 minecraft:";
        server.runCommand(fill + "iron_block");
        try {
            waitForBlocker(context, blocker);
            var idle = capture(context, false);
            var stock = capture(context, false);
            PortalShowcaseCapture.still(context, name + "-foreground-stock");
            // Warm via normal discovery before reinstating the occluder.
            server.runCommand(fill + "air");
            context.waitFor(c -> c.level.getBlockState(blocker).isAir(), 120);
            long before = lateFrames(context);
            System.setProperty(GATE, "true");
            setPreview(context, true);
            awaitLate(context, opening, before);
            before = lateFrames(context);
            server.runCommand(fill + "iron_block");
            waitForBlocker(context, blocker);
            awaitLate(context, opening, before);
            var preview = capture(context, false);
            int kept = rgbMatching(stock, preview), idleMatching = rgbMatching(stock, idle);
            PortalShowcaseCapture.still(context, name + "-foreground-late");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Iris Nether {} foreground: {}/{} blocker pixels retained, idle comparison {}",
                    name, kept, stock.length, idleMatching);
            if (idleMatching < stock.length * .95 || kept < stock.length * .95)
                throw new AssertionError("Late Iris aperture wrote over compiled foreground depth");
        } finally {
            server.runCommand(fill + "air");
        }
    }

    private static void waitForBlocker(ClientGameTestContext context, BlockPos blocker) {
        context.waitFor(c -> c.level.getBlockState(blocker).is(Blocks.IRON_BLOCK)
                && c.levelRenderer.isSectionCompiledAndVisible(blocker, 0), 160);
        context.waitTicks(12);
    }

    private static void setPreview(ClientGameTestContext context, boolean enabled) {
        context.runOnClient(c -> {
            AutomaticPreviews.enable(enabled);
            if (!enabled) PreviewSession.stop();
        });
    }

    static long lateFrames(ClientGameTestContext context) {
        return context.computeOnClient(c -> IrisHostResolve.lateNetherFrameCount());
    }

    private static void awaitLate(ClientGameTestContext context, PortalOpening opening, long frames) {
        context.waitFor(c -> PreviewSession.isPreparedFor(c.level, opening)
                && IrisHostResolve.lateNetherFrameCount() > frames + 5, 360);
    }

    static int[] capture(ClientGameTestContext context, boolean detached) {
        return capture(context, detached, 7);
    }

    static int[] capture(ClientGameTestContext context, boolean detached, int half) {
        var result = new CompletableFuture<int[]>();
        context.runOnClient(c -> Screenshot.takeScreenshot(
                detached ? PreviewSession.activeTarget().target() : c.gameRenderer.mainRenderTarget(), image -> {
                    try (image) {
                        int size = 1 + 2 * half;
                        int[] values = new int[size * size];
                        int i = 0;
                        for (int y = image.getHeight() / 2 - half; y <= image.getHeight() / 2 + half; y++)
                            for (int x = image.getWidth() / 2 - half; x <= image.getWidth() / 2 + half; x++)
                                values[i++] = image.getPixel(x, y);
                        result.complete(values);
                    }
                }));
        context.waitFor(c -> result.isDone(), 100);
        return result.join();
    }

    static int rgbMatching(int[] expected, int[] observed) {
        int count = 0;
        for (int i = 0; i < expected.length; i++) {
            int difference = 0;
            for (int shift = 0; shift <= 16; shift += 8)
                difference = Math.max(difference,
                        Math.abs((expected[i] >>> shift & 255) - (observed[i] >>> shift & 255)));
            if (difference <= 8) count++;
        }
        return count;
    }
}
