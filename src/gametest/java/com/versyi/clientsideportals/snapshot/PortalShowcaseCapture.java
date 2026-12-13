package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** Optional, read-only capture of actual game frames in the isolated client fixture. */
@SuppressWarnings("UnstableApiUsage")
final class PortalShowcaseCapture {
    private static final String DIRECTORY = System.getProperty("clientSidePortals.mediaDir", "");
    private PortalShowcaseCapture() {}

    static boolean enabled() {
        return !DIRECTORY.isBlank();
    }

    static void still(ClientGameTestContext context, String name) {
        still(context, name, client -> client.gameRenderer.mainRenderTarget());
    }

    static void still(ClientGameTestContext context, String name, Function<Minecraft, RenderTarget> frame) {
        if (enabled()) capture(context, Path.of(DIRECTORY).resolve(name + ".png"), frame);
    }

    static Path path(String name) {
        if (!enabled()) throw new IllegalStateException("Media capture is not enabled");
        return Path.of(DIRECTORY).resolve(name + ".png");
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
            capture(context, dir.resolve(String.format(Locale.ROOT, "%03d.png", index)),
                    client -> client.gameRenderer.mainRenderTarget());
            context.waitTicks(ticksPerFrame);
        }
    }

    /** Capture a motion trajectory whose poses are driven by the test, not by this recorder. */
    static void motionSample(ClientGameTestContext context, String name, int index) {
        if (!enabled()) return;
        Path dir = Path.of(DIRECTORY).resolve(name);
        capture(context, dir.resolve(String.format(Locale.ROOT, "%03d.png", index)),
                client -> client.gameRenderer.mainRenderTarget());
    }

    private static void capture(ClientGameTestContext context, Path output, Function<Minecraft, RenderTarget> frame) {
        try {
            Files.createDirectories(output.getParent());
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        var saved = new CompletableFuture<Void>();
        context.runOnClient(client -> {
            RenderTarget target = frame.apply(client);
            if (target == null) {
                saved.completeExceptionally(new IllegalStateException("No render target for " + output.getFileName()));
                return;
            }
            Screenshot.takeScreenshot(target, image -> {
                try (image) {
                    image.writeToFile(output);
                    saved.complete(null);
                } catch (IOException | RuntimeException ex) {
                    saved.completeExceptionally(ex);
                }
            });
        });
        context.waitFor(client -> saved.isDone(), 100);
        saved.join();
    }
}
