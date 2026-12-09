package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Screenshot;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/** Optional, read-only capture of actual game frames in the isolated client fixture. */
@SuppressWarnings("UnstableApiUsage")
final class PortalShowcaseCapture {
    private static final String DIRECTORY = System.getProperty("clientSidePortals.mediaDir", "");
    private PortalShowcaseCapture() {}

    static boolean enabled() {
        return !DIRECTORY.isBlank();
    }

    static void still(ClientGameTestContext context, String name) {
        if (enabled()) capture(context, Path.of(DIRECTORY).resolve(name + ".png"));
    }

    static void clip(ClientGameTestContext context, String name, int frames, int ticksPerFrame) {
        if (!enabled()) return;
        Path dir = Path.of(DIRECTORY).resolve(name);
        if (frames < 1 || ticksPerFrame < 1)
            throw new IllegalArgumentException("Capture requires positive frame count and spacing");
        try {
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("ticks-per-frame.txt"), ticksPerFrame + "\n");
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        for (int index = 0; index < frames; index++) {
            capture(context, dir.resolve(String.format(Locale.ROOT, "%03d.png", index)));
            context.waitTicks(ticksPerFrame);
        }
    }

    private static void capture(ClientGameTestContext context, Path output) {
        try {
            Files.createDirectories(output.getParent());
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        var saved = new CompletableFuture<Void>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                image.writeToFile(output);
                saved.complete(null);
            } catch (IOException | RuntimeException ex) {
                saved.completeExceptionally(ex);
            }
        }));
        context.waitFor(client -> saved.isDone(), 100);
        saved.join();
    }
}
