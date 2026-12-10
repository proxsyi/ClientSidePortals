package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Screenshot;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;

/** Three-way GPU control: portal preview, stock portal, and pack colored shadows disabled. */
final class IrisShadowStockProbe {
    private IrisShadowStockProbe() {}
    static void verifyNetherPresentation(ClientGameTestContext context, PortalOpening opening) {
        String gate = "clientSidePortals.probeIrisNetherPostResolve";
        context.runOnClient(c -> {
            IrisRouteFixture.verify();
            if (!c.gui.hud.isHidden()) c.gui.hud.toggle();
        });
        context.waitTicks(10);
        var detached = capture(context, true);
        var before = capture(context, false);
        PortalShowcaseCapture.still(context, "iris-nether-before-resolve");
        PortalShowcaseCapture.still(context, "iris-nether-native-target", c -> PreviewSession.activeTarget().target());
        long frames = context.computeOnClient(c -> PreviewSession.frameCount());
        try {
            System.setProperty(gate, "true");
            context.waitFor(c -> PreviewSession.isPreparedFor(c.level, opening)
                    && PreviewSession.frameCount() > frames + 5, 240);
            var after = capture(context, false);
            PortalShowcaseCapture.still(context, "iris-nether-after-resolve");
            context.runOnClient(c -> {
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            context.waitTicks(10);
            var stock = capture(context, false);
            int beforeMatches = rgbMatching(detached, before), afterMatches = rgbMatching(detached, after),
                    stockMatches = rgbMatching(detached, stock);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Iris Nether aperture native marker matches: pre-resolve {}, post-resolve {}, stock {}, total {}",
                    beforeMatches, afterMatches, stockMatches, stock.length);
            if (afterMatches < stock.length * 0.95 || beforeMatches >= stock.length * 0.80 || stockMatches >= stock.length * 0.80)
                throw new AssertionError("Bounded Iris Nether post-resolve did not visibly restore the detached frame");
        } finally {
            System.clearProperty(gate);
            context.runOnClient(c -> {
                AutomaticPreviews.enable(true);
                if (c.gui.hud.isHidden()) c.gui.hud.toggle();
            });
        }
    }

    private static int[] capture(ClientGameTestContext context, boolean detached) {
        var result = new CompletableFuture<int[]>();
        context.runOnClient(c -> Screenshot.takeScreenshot(
                detached ? PreviewSession.activeTarget().target() : c.gameRenderer.mainRenderTarget(), image -> {
                    try (image) {
                        int[] values = new int[225];
                        int i = 0;
                        for (int y = image.getHeight() / 2 - 7; y <= image.getHeight() / 2 + 7; y++)
                            for (int x = image.getWidth() / 2 - 7; x <= image.getWidth() / 2 + 7; x++)
                                values[i++] = image.getPixel(x, y);
                        result.complete(values);
                    }
                }));
        context.waitFor(c -> result.isDone(), 100);
        return result.join();
    }

    private static int rgbMatching(int[] expected, int[] observed) {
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

    static void verify(ClientGameTestContext context, PortalOpening opening) {
        if (!System.getProperty("clientSidePortals.expectedIrisPack", "").startsWith("Sildur's Enhanced Default"))
            throw new AssertionError("This fixture toggles an option specific to the pinned Sildur pack");
        context.runOnClient(c -> IrisRouteFixture.verify());
        context.waitTicks(12);
        int preview = floorPurplePixels(context);
        PortalShowcaseCapture.still(context, "sildur-floor-preview");
        context.runOnClient(client -> {
            AutomaticPreviews.enable(false);
            PreviewSession.stop();
        });
        try {
            context.waitTicks(16);
            int stock = floorPurplePixels(context);
            PortalShowcaseCapture.still(context, "sildur-floor-stock");
            setSildurColoredShadows(context, false);
            int shadowOff = floorPurplePixels(context);
            PortalShowcaseCapture.still(context, "sildur-floor-colored-shadow-disabled");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Sildur floor shadow diagnostic: preview {}, stock {}, stock with colored shadows off {} purple pixels",
                    preview, stock, shadowOff);
            if (preview < 150 || stock < preview * 0.8 || shadowOff > stock * 0.2)
                throw new AssertionError("Control did not isolate stock portal from Sildur colored shadows");
        } finally {
            setSildurColoredShadows(context, true);
            context.runOnClient(client -> AutomaticPreviews.enable(true));
        }
        // Reload retired the old meshes. Wait for the first complete new
        // composition before handing back to the ordinary outline fixture.
        context.waitFor(client -> PreviewSession.isPreparedFor(client.level, opening)
                && PreviewSession.hidePortalOutline(opening.corner()), 240);
    }

    private static void setSildurColoredShadows(ClientGameTestContext context, boolean enabled) {
        var options = new java.util.Properties();
        options.setProperty("Colored_Shadows", Boolean.toString(enabled));
        IrisRouteFixture.reload(context, options);
    }

    private static int floorPurplePixels(ClientGameTestContext context) {
        var result = new CompletableFuture<Integer>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int count = 0;
                for (int y = image.getHeight() * 77 / 100; y < image.getHeight() * 81 / 100; y++) {
                    for (int x = image.getWidth() * 35 / 100; x < image.getWidth() * 60 / 100; x++) {
                        int color = image.getPixel(x, y);
                        int r = (color >>> 16) & 255, g = (color >>> 8) & 255, b = color & 255;
                        if (b > r + 10 && r > g + 7 && b > g + 22) count++;
                    }
                }
                result.complete(count);
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

}
