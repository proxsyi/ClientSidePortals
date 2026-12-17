package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.monster.cubemob.Slime;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A real slime in the destination dimension remains visible in the
 *  detached view with its size/squish state, and keeps ticking on the
 *  server while the render-only preview is opted out. */
@SuppressWarnings("UnstableApiUsage")
public final class SlimePreviewTest implements FabricClientGameTest {
    private static final String DESTINATION = "minecraft:the_nether";
    private static final Vec3 ANCHOR = new Vec3(4.5, 66, 4.5);
    private static final int WIDTH = 256;
    private static final int HEIGHT = 144;
    private static final String SETTING_OVERRIDE = "clientSidePortals.testNativeEntityPreviews";

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        System.setProperty(SETTING_OVERRIDE, "true");
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            var server = game.getServer();
            server.runCommand("execute in " + DESTINATION + " run forceload add 0 0");
            server.runCommand("execute in " + DESTINATION + " run fill 0 64 0 8 100 8 minecraft:air");
            server.runCommand("execute in " + DESTINATION + " run fill 3 63 3 5 63 5 minecraft:stone");
            // Place through the vanilla entity constructor; size 3 at a
            // small size proves the size-scaled visibility radius and
            // submitted squish state.
            int[] slimeId = new int[1];
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var slime = new Slime(net.minecraft.world.entity.EntityTypes.SLIME, level);
                slime.setPos(4.5, 64.1, 4.5);
                slime.setSize(3, true);
                level.addFreshEntity(slime);
                slimeId[0] = slime.getId();
                return Boolean.TRUE;
            });

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasSlime(view) && !view.historical()
                    && firstSlime(view).age() >= 2, 80);
            var observed = firstSlime(context.computeOnClient(client -> live.view()));
            var op = observed.position();
            // Slime size is no longer decoded at this layer (it lives in syncedValues and is
            // decoded by the real vanilla renderer); position range is still checkable here.
            if (op.x < 3.0 || op.x > 6.0 || op.z < 3.0 || op.z > 6.0 || op.y < 63.5 || op.y > 66.0)
                throw new AssertionError("Observed slime state does not match the server slime: " + observed);
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            var visible = capture(context, firstSlime(context.computeOnClient(client -> live.view())));
            if (visible.draws() != 1 || visible.pixels() < 20)
                throw new AssertionError("Native slime was not visibly submitted: " + visible);

            // Resize proof: shrink to size 1 server-side; the detached
            // readback content/pixel count must change at the same draw.
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var entity = (Slime) level.getEntity(slimeId[0]);
                entity.setSize(1, false);
                return Boolean.TRUE;
            });
            // Size is not observable pre-render; wait for the view to refresh past the
            // resize tick instead, and rely on the checksum diff below as the real proof.
            waitFor(context, live, view -> hasSlime(view) && firstSlime(view).age() > observed.age(), 80);
            var shrunk = capture(context, firstSlime(context.computeOnClient(client -> live.view())));
            if (shrunk.draws() != 1 || shrunk.checksum() == visible.checksum())
                throw new AssertionError("Resize did not change the detached readback: size3=" + visible + " size1=" + shrunk);

            System.setProperty(SETTING_OVERRIDE, "false");
            var disabled = new LocalPreviewProps();
            waitFor(context, disabled, view -> !hasSlime(view), 30);
            var offView = capture(context, observed);
            if (offView.draws() != 0 || offView.pixels() != 0)
                throw new AssertionError("Feature-off still submitted native slime geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Disabling render-only entity previews moved the player");

            System.setProperty(SETTING_OVERRIDE, "true");
            waitFor(context, live, view -> hasSlime(view)
                    && firstSlime(view).age() >= observed.age() + 40, 300);
            boolean ticked = server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var entity = level.getEntity(slimeId[0]);
                return entity != null && entity.tickCount >= observed.age() + 40;
            });
            if (!ticked)
                throw new AssertionError("Vanilla slime stopped ticking server-side");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native slime preview passed: visible={}px; size3->size1 checksum-flip observed; opt-out draws/pixels={}/{}; "
                            + "vanilla slime kept ticking while opted out, player unchanged",
                    visible.pixels(), offView.draws(), offView.pixels());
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

    private static boolean hasSlime(LocalPreviewProps.View view) {
        return view.generic().stream().anyMatch(g -> g.type() == net.minecraft.world.entity.EntityTypes.SLIME);
    }

    private static LocalPreviewProps.GenericEntity firstSlime(LocalPreviewProps.View view) {
        return view.generic().stream().filter(g -> g.type() == net.minecraft.world.entity.EntityTypes.SLIME)
                .findFirst().orElseThrow(() -> new AssertionError("No live slime observation"));
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.GenericEntity slime) {
        return capture(context, slime, 180.0f, 11.31f);
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.GenericEntity slime,
                                  float cameraYaw, float cameraPitch) {
        var result = new CompletableFuture<Sample>();
        context.runOnClient(client -> capture(client, slime, cameraYaw, cameraPitch, result));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void capture(Minecraft client, LocalPreviewProps.GenericEntity slime,
                                float cameraYaw, float cameraPitch,
                                CompletableFuture<Sample> result) {
        var target = new PreviewTarget(WIDTH, HEIGHT, null);
        try {
            var view = new LocalPreviewProps.View(java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(slime), java.util.List.of(), false, System.nanoTime());
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(target.target().getColorTexture(), new Vector4f(10 / 255f, 16 / 255f, 22 / 255f, 1),
                    target.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            var origin = slime.position().subtract(0.5, 1.2, 2.5);
            Vec3 eye = new Vec3(0.5, 1.6, 4.5);
            var clip = new Matrix4f().perspective((float) Math.toRadians(60), (float) WIDTH / HEIGHT, 40f, 0.1f, true)
                    .lookAt(0.5f, 1.6f, 4.5f, 0.5f, 1.2f, 0.5f, 0f, 1f, 0f);
            int draws = NativePreviewProps.draw(client, encoder, target.target(), view, origin, eye, clip,
                    new Vector4f(0, 0, 0, 1), false, target.lightmap(client), cameraYaw, cameraPitch);
            encoder.submit();
            Screenshot.takeScreenshot(target.target(), image -> {
                try (image) {
                    int background = image.getPixel(0, 0);
                    int pixels = 0;
                    long checksum = 0;
                    for (int y = 0; y < HEIGHT; y++) for (int x = 0; x < WIDTH; x++) {
                        int pixel = image.getPixel(x, y);
                        if (pixel != background) pixels++;
                        checksum += pixel & 0xFFFFFFL;
                    }
                    result.complete(new Sample(draws, pixels, checksum));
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

    private record Sample(int draws, int pixels, long checksum) {}
}
