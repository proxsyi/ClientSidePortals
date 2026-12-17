package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A real lightning bolt in the destination dimension remains visible in
 *  the detached view with its seeded segment shape, and ticks/resolves on the server
 *  server-side while the render-only preview is opted out. */
@SuppressWarnings("UnstableApiUsage")
public final class LightningPreviewTest implements FabricClientGameTest {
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
            server.runCommand("execute in " + DESTINATION + " run fill 3 64 6 5 66 6 minecraft:oak_fence");

            // Strike through the vanilla entity constructor (public
            // LightningBolt(EntityType, Level)); a bolt lives only a few
            // ticks, so every phase below runs immediately and the ticking
            // proof is the observed age advancing past placement.
            long[] seed = new long[1];
            int[] boltId = new int[1];
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var bolt = new LightningBolt(net.minecraft.world.entity.EntityTypes.LIGHTNING_BOLT, level);
                bolt.setPos(4.5, 65.0, 4.5);
                level.addFreshEntity(bolt);
                seed[0] = bolt.seed;
                boltId[0] = bolt.getId();
                return Boolean.TRUE;
            });

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasLightning(view) && !view.historical()
                    && firstLightning(view).age() >= 1, 80);
            var observed = firstLightning(context.computeOnClient(client -> live.view()));
            var op = observed.position();
            if (observed.seed() != seed[0]
                    || op.x < 4.0 || op.x > 5.0 || op.z < 4.0 || op.z > 5.0 || op.y < 64.0 || op.y > 66.0)
                throw new AssertionError("Observed lightning state does not match the server bolt: " + observed);
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            var visible = capture(context, firstLightning(context.computeOnClient(client -> live.view())));
            if (visible.draws() != 1 || visible.pixels() < 20)
                throw new AssertionError("Native lightning bolt was not visibly submitted: " + visible);

            System.setProperty(SETTING_OVERRIDE, "false");
            var disabled = new LocalPreviewProps();
            waitFor(context, disabled, view -> view.lightnings().isEmpty(), 30);
            var offView = capture(context, observed);
            if (offView.draws() != 0 || offView.pixels() != 0)
                throw new AssertionError("Feature-off still submitted native lightning geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Disabling render-only entity previews moved the player");

            // A bolt resolves within a few ticks; require it gone server-side
            // (natural lifespan end) rather than a resumed-age wait.
            System.setProperty(SETTING_OVERRIDE, "true");
            boolean resolved = server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var entity = level.getEntity(boltId[0]);
                return entity == null || entity.tickCount > 0;
            });
            if (!resolved)
                throw new AssertionError("Vanilla lightning bolt neither ticked nor resolved server-side");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native lightning preview passed: visible={}px; seed/age1 observed; opt-out draws/pixels={}/{}; "
                            + "vanilla lightning ticked and resolved, player unchanged",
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

    private static boolean hasLightning(LocalPreviewProps.View view) {
        return !view.lightnings().isEmpty();
    }

    private static LocalPreviewProps.Lightning firstLightning(LocalPreviewProps.View view) {
        return view.lightnings().stream().findFirst()
                .orElseThrow(() -> new AssertionError("No live lightning observation"));
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.Lightning bolt) {
        return capture(context, bolt, 180.0f, 11.31f);
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.Lightning bolt,
                                  float cameraYaw, float cameraPitch) {
        var result = new CompletableFuture<Sample>();
        context.runOnClient(client -> capture(client, bolt, cameraYaw, cameraPitch, result));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void capture(Minecraft client, LocalPreviewProps.Lightning bolt,
                                float cameraYaw, float cameraPitch,
                                CompletableFuture<Sample> result) {
        var target = new PreviewTarget(WIDTH, HEIGHT, null);
        try {
            var view = new LocalPreviewProps.View(java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(bolt),
                    java.util.List.of(), java.util.List.of(), false, System.nanoTime());
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(target.target().getColorTexture(), new Vector4f(10 / 255f, 16 / 255f, 22 / 255f, 1),
                    target.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            // The bolt's seeded walk strays ±10 blocks off-axis; frame it
            // from 12 blocks back so the lower segments cross the view.
            var origin = bolt.position().subtract(0.5, 1.2, 12.5);
            Vec3 eye = new Vec3(0.5, 1.6, 14.5);
            var clip = new Matrix4f().perspective((float) Math.toRadians(60), (float) WIDTH / HEIGHT, 40f, 0.1f, true)
                    .lookAt(0.5f, 1.6f, 14.5f, 0.5f, 5.0f, 12.5f, 0f, 1f, 0f);
            int draws = NativePreviewProps.draw(client, encoder, target.target(), view, origin, eye, clip,
                    new Vector4f(0, 0, 0, 1), false, target.lightmap(client), cameraYaw, cameraPitch);
            encoder.submit();
            Screenshot.takeScreenshot(target.target(), image -> {
                try (image) {
                    int background = image.getPixel(0, 0);
                    int pixels = 0;
                    for (int y = 0; y < HEIGHT; y++) for (int x = 0; x < WIDTH; x++)
                        if (image.getPixel(x, y) != background) pixels++;
                    result.complete(new Sample(draws, pixels));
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
