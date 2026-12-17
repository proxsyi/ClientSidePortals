package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A real text-display entity in the destination dimension is observed as a
 *  bounded literal label and rendered into the detached view through the same
 *  PortalTexts path the portal composites use, and keeps ticking server-side
 *  while nothing renders it. */
@SuppressWarnings("UnstableApiUsage")
public final class TextDisplayPreviewTest implements FabricClientGameTest {
    private static final String DESTINATION = "minecraft:the_nether";
    private static final Vec3 ANCHOR = new Vec3(4.5, 66, 4.5);
    private static final int WIDTH = 256;
    private static final int HEIGHT = 144;
    private static final String TEXT = "CSP TEXT 42";
    private static final String SETTING_OVERRIDE = "clientSidePortals.testNativeEntityPreviews";

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        System.setProperty(SETTING_OVERRIDE, "true");
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            var server = game.getServer();
            server.runCommand("execute in " + DESTINATION + " run forceload add 0 0");
            server.runCommand("execute in " + DESTINATION + " run fill 0 64 0 8 72 8 minecraft:air");
            server.runCommand("execute in " + DESTINATION + " run fill 3 64 6 5 66 6 minecraft:stone");

            int[] tickAtPlace = new int[1];
            int[] displayId = new int[1];
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var display = new Display.TextDisplay(EntityTypes.TEXT_DISPLAY, level);
                display.setPos(4.5, 65.5, 4.5);
                display.setText(Component.literal(TEXT));
                level.addFreshEntity(display);
                tickAtPlace[0] = display.tickCount;
                displayId[0] = display.getId();
                return Boolean.TRUE;
            });

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasText(view) && !view.historical(), 80);
            var observed = firstText(context.computeOnClient(client -> live.view()));
            if (!TEXT.equals(observed.text()))
                throw new AssertionError("Observed text-display label does not match the server entity: " + observed);
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            var visible = capture(context, List.of(observed));
            if (visible.pixels() < 20)
                throw new AssertionError("Native text-display label was not visibly submitted: " + visible);

            // Control: the same detached pass with no labels must draw nothing.
            var offView = capture(context, List.of());
            if (offView.pixels() != 0)
                throw new AssertionError("Empty label set still submitted text geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Detached text rendering moved the player");

            // Vanilla keeps ticking server-side while nothing renders the label.
            // The integrated server only advances while the client ticks, so wait
            // on client game time (the pig-fixture pattern), then read the server
            // entity's own tick count directly.
            long baseGameTime = context.computeOnClient(client -> client.level.getGameTime());
            var resumed = new LocalPreviewProps();
            context.waitFor(client -> {
                resumed.tick(client, DESTINATION, ANCHOR);
                var view = resumed.view();
                return view != null && hasText(view) && client.level.getGameTime() >= baseGameTime + 40;
            }, 300);
            boolean ticked = server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var entity = level.getEntity(displayId[0]);
                return entity != null && entity.tickCount >= tickAtPlace[0] + 40;
            });
            if (!ticked)
                throw new AssertionError("Vanilla text display stopped ticking server-side");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native text-display preview passed: visible={}px; literal/csp-text-42 observed; empty-labels pixels={}; "
                            + "vanilla text display kept ticking unrendered, player unchanged",
                    visible.pixels(), offView.pixels());
        } finally {
            System.clearProperty(SETTING_OVERRIDE);
        }
    }

    private static void waitFor(ClientGameTestContext context, LocalPreviewProps reader,
                                Predicate<LocalPreviewProps.View> predicate, int limit) {
        context.waitFor(client -> {
            reader.tick(client, DESTINATION, ANCHOR);
            var view = reader.view();
            return view != null && predicate.test(view);
        }, limit);
    }

    private static boolean hasText(LocalPreviewProps.View view) {
        return !view.texts().isEmpty();
    }

    private static SnapshotTexts firstText(LocalPreviewProps.View view) {
        return view.texts().stream().findFirst()
                .orElseThrow(() -> new AssertionError("No live text-display observation"));
    }

    private static Sample capture(ClientGameTestContext context, List<SnapshotTexts> labels) {
        var result = new CompletableFuture<Sample>();
        context.runOnClient(client -> capture(client, labels, result));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void capture(Minecraft client, List<SnapshotTexts> labels, CompletableFuture<Sample> result) {
        var target = new PreviewTarget(WIDTH, HEIGHT, null);
        try {
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(target.target().getColorTexture(), new Vector4f(10 / 255f, 16 / 255f, 22 / 255f, 1),
                    target.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            var origin = labels.isEmpty() ? new Vec3(4.0, 64.3, 2.0)
                    : labels.get(0).position().subtract(0.5, 1.2, 2.5);
            var eye = new Vec3(0.5, 1.6, 4.5);
            var clip = new Matrix4f().perspective((float) Math.toRadians(60), (float) WIDTH / HEIGHT, 40f, 0.1f, true)
                    .lookAt(0.5f, 1.6f, 4.5f, 0.5f, 1.2f, 0.5f, 0f, 1f, 0f);
            PortalTexts.drawDetached(client, encoder, target.target(), clip, new Vector4f(0, 0, 0, 1),
                    origin, eye, target.lightmap(client), labels, new TextCameraAngles(180.0f, 11.3f));
            encoder.submit();
            Screenshot.takeScreenshot(target.target(), image -> {
                try (image) {
                    int background = image.getPixel(0, 0);
                    int pixels = 0;
                    for (int y = 0; y < HEIGHT; y++) for (int x = 0; x < WIDTH; x++)
                        if (image.getPixel(x, y) != background) pixels++;
                    result.complete(new Sample(labels.isEmpty() ? 0 : 1, pixels));
                } catch (RuntimeException failure) {
                    result.completeExceptionally(failure);
                } finally {
                    target.close();
                }
            });
        } catch (RuntimeException failure) {
            target.close();
            result.completeExceptionally(failure);
        }
    }

    private record Sample(int draws, int pixels) {}
}
