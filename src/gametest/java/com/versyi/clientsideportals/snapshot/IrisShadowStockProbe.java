package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Screenshot;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;

/** Three-way GPU control: portal preview, stock portal, and pack colored shadows disabled. */
final class IrisShadowStockProbe {
    private IrisShadowStockProbe() {}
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
