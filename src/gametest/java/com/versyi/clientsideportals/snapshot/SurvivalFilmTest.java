package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.render.DetachedPortalRenderer;
import com.versyi.clientsideportals.render.PortalDrawRequest;
import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Screenshot;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Verifies the countdown cue uses the ordinary depth-tested aperture, rather than a screen tint. */
@SuppressWarnings("UnstableApiUsage")
public final class SurvivalFilmTest implements FabricClientGameTest {
    private static final int SIZE = 96;
    private static final List<List<Vector3fc>> APERTURE = List.of(List.of(
            new Vector3f(-0.5f, -0.5f, 0.5f), new Vector3f(0.5f, -0.5f, 0.5f),
            new Vector3f(0.5f, 0.5f, 0.5f), new Vector3f(-0.5f, 0.5f, 0.5f)));

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")
                || Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        float faint = PreviewSession.survivalFilmOpacity(true, true, 0.1, 0);
        if (faint < 0.10f || faint > 0.15f
                || PreviewSession.survivalFilmOpacity(true, true, 0.6, 0) >= faint
                || PreviewSession.survivalFilmOpacity(false, true, 0.1, 0) != 0
                || PreviewSession.survivalFilmOpacity(true, false, 0.1, 0) != 0
                || PreviewSession.survivalFilmOpacity(true, true, 1.1, 0) != 0
                || PreviewSession.survivalFilmOpacity(true, true, 0.1, 0.1f) != 0) {
            throw new AssertionError("The standby cue escaped its visible Survival approach");
        }
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            int[] clean = sample(context, 0, false);
            int[] clear = sample(context, 0, true);
            int[] shimmer = sample(context, faint, false);
            int[] blocked = sample(context, faint, true);
            int changed = 0;
            int max = 0;
            for (int i = 0; i < clean.length; i++) {
                if (clean[i] == shimmer[i]) continue;
                int x = i % SIZE, y = i / SIZE;
                if (x < 24 || x > 71 || y < 24 || y > 71)
                    throw new AssertionError("Vanilla texture escaped the cached preview mask");
                changed++;
                for (int shift : new int[]{0, 8, 16})
                    max = Math.max(max, Math.abs((clean[i] >>> shift & 255) - (shimmer[i] >>> shift & 255)));
            }
            if (changed < 500 || max > 37 || !Arrays.equals(clear, blocked))
                throw new AssertionError("The faint portal film was missing, too opaque or visible through foreground");
            int animated = 0;
            for (int i = 0; i < 10 && animated == 0; i++) {
                context.waitTicks(3);
                int[] frame = sample(context, faint, false);
                for (int x = 0; x < frame.length; x++) if (frame[x] != shimmer[x]) animated++;
            }
            if (animated < 50) throw new AssertionError("The detached portal film did not use the animated atlas");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Faint Survival aperture film changed {} pixels (largest channel step {}), animation changed {} pixels, no foreground leak",
                    changed, max, animated);
        }
    }

    private static int[] sample(ClientGameTestContext context, float opacity, boolean block) {
        var output = new CompletableFuture<int[]>();
        context.runOnClient(client -> {
            var preview = new PreviewTarget(SIZE, SIZE);
            var host = new PreviewTarget(SIZE, SIZE);
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(preview.target().getColorTexture(), new Vector4f(0.10f, 0.65f, 0.19f, 1),
                    preview.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            encoder.clearColorAndDepthTextures(host.target().getColorTexture(), new Vector4f(0.17f, 0.24f, 0.63f, 1),
                    host.target().getDepthTexture(), block ? 1.0 : RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            DetachedPortalRenderer.compose(encoder, PortalDrawRequest.screen(preview.target(), host.target(),
                    new Matrix4f(), APERTURE, 0, DetachedPortalRenderer.film(client, opacity, 2, 3)));
            encoder.submit();
            Screenshot.takeScreenshot(host.target(), image -> {
                try (image) {
                    output.complete(image.getPixels());
                } finally {
                    host.close();
                    preview.close();
                }
            });
        });
        context.waitFor(client -> output.isDone(), 100);
        return output.join();
    }
}
