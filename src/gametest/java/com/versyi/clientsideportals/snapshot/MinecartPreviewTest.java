package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A real minecart rolling on rails in the destination dimension remains visible
 *  in the detached view, and keeps ticking server-side while the render-only
 *  preview is opted out. Plain carts carry an air display block. */
@SuppressWarnings("UnstableApiUsage")
public final class MinecartPreviewTest implements FabricClientGameTest {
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
            server.runCommand("execute in " + DESTINATION + " run fill 0 64 0 8 72 8 minecraft:air");
            server.runCommand("execute in " + DESTINATION + " run fill 0 63 0 8 63 8 minecraft:stone");
            server.runCommand("execute in " + DESTINATION + " run fill 0 64 4 8 64 4 minecraft:rail[shape=east_west]");
            server.runCommand("execute in " + DESTINATION + " run summon minecraft:minecart 1.5 65 4.5");

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasCart(view) && !view.historical(), 80);
            var start = firstCart(context.computeOnClient(client -> live.view()));
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            // Real rolling motion on the rails must show up in the observation.
            // A cart may settle, so apply periodic server-side pushes eastward
            // between bounded waits until the observed cart has travelled.
            Vec3 startPos = start.position();
            for (int cycle = 0; cycle < 6; cycle++) {
                var current = context.computeOnClient(client -> live.view());
                if (current != null && hasCart(current)
                        && horizontal(firstCart(current).position(), startPos) > 1.2) break;
                server.computeOnServer(instance -> {
                    findCart(instance.getLevel(Level.NETHER)).setDeltaMovement(0.35, 0, 0);
                    return Boolean.TRUE;
                });
                try {
                    waitFor(context, live, view -> hasCart(view)
                            && horizontal(firstCart(view).position(), startPos) > 1.2, 60);
                } catch (AssertionError timeout) {
                    // Cart still rolling/settled; next cycle re-pushes.
                }
            }
            var travelled = context.computeOnClient(client -> live.view());
            if (travelled == null || !hasCart(travelled)
                    || horizontal(firstCart(travelled).position(), startPos) <= 1.2)
                throw new AssertionError("Destination minecart did not roll under vanilla physics: start="
                        + startPos + " view=" + (travelled == null ? null : travelled.generic()));
            var onView = context.computeOnClient(client -> live.view());
            var cart = firstCart(onView);
            double rolled = horizontal(cart.position(), start.position());
            // Display-block state is no longer decoded at this layer; it lives
            // opaquely inside syncedValues() and is decoded by the real vanilla
            // renderer. The plain-vs-TNT display distinction is instead proven
            // below by the visible-pixel-count comparison.

            var visible = capture(context, onView);
            if (visible.draws() != 1 || visible.pixels() < 20)
                throw new AssertionError("Native minecart model was not visibly submitted: " + visible);

            // Phase 2: a custom display block (TNT) set server-side must appear in
            // the observation and add visible pixels through the block-model path.
            server.computeOnServer(instance -> {
                findCart(instance.getLevel(Level.NETHER)).setCustomDisplayBlockState(
                        java.util.Optional.of(net.minecraft.world.level.block.Blocks.TNT.defaultBlockState()));
                return Boolean.TRUE;
            });
            var displayReader = new LocalPreviewProps();
            // Display-block state is no longer decoded at this layer (it lives
            // opaquely inside syncedValues()); just wait for the cart to still
            // be observed, then prove the TNT display landed via the visible
            // pixel-count comparison below.
            waitFor(context, displayReader, MinecartPreviewTest::hasCart, 80);
            var displayView = context.computeOnClient(client -> displayReader.view());
            var display = capture(context, displayView);
            if (display.draws() != 1 || display.pixels() <= visible.pixels())
                throw new AssertionError("Native minecart display block did not add visible geometry: plain="
                        + visible + " display=" + display);
            onView = displayView;

            System.setProperty(SETTING_OVERRIDE, "false");
            var disabled = new LocalPreviewProps();
            waitFor(context, disabled, view -> view.generic().stream().noneMatch(
                    g -> g.type() == net.minecraft.world.entity.EntityTypes.MINECART), 30);
            var offView = capture(context, onView);
            if (offView.draws() != 0 || offView.pixels() != 0)
                throw new AssertionError("Feature-off still submitted native minecart geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Disabling render-only entity previews moved the player");

            // The vanilla cart must keep ticking while opted out: re-enable observation
            // and require the observed age to advance on the gametest tick clock.
            System.setProperty(SETTING_OVERRIDE, "true");
            var resumed = new LocalPreviewProps();
            waitFor(context, resumed, view -> hasCart(view) && firstCart(view).age() >= cart.age() + 40, 300);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native minecart preview passed: visible={}px; rolled {}m; display(TNT) visible={}px; opt-out draws/pixels={}/{}; "
                            + "vanilla minecart kept ticking while opted out, player unchanged",
                    visible.pixels(), rolled, display.pixels(), offView.draws(), offView.pixels());
        } finally {
            System.clearProperty(SETTING_OVERRIDE);
        }
    }

    private static double horizontal(Vec3 a, Vec3 b) {
        double dx = a.x - b.x, dz = a.z - b.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static void waitFor(ClientGameTestContext context, LocalPreviewProps reader,
                                Predicate<LocalPreviewProps.View> predicate, int limit) {
        context.waitFor(client -> {
            reader.tick(client, DESTINATION, ANCHOR);
            var view = reader.view();
            if (view == null || !predicate.test(view)) {
            }
            return view != null && predicate.test(view);
        }, limit);
    }

    private static boolean hasCart(LocalPreviewProps.View view) {
        return view.generic().stream().anyMatch(g -> g.type() == net.minecraft.world.entity.EntityTypes.MINECART);
    }

    private static LocalPreviewProps.GenericEntity firstCart(LocalPreviewProps.View view) {
        return view.generic().stream().filter(g -> g.type() == net.minecraft.world.entity.EntityTypes.MINECART)
                .findFirst().orElseThrow(() -> new AssertionError("No live minecart observation"));
    }

    private static AbstractMinecart findCart(ServerLevel level) {
        return level.getEntitiesOfClass(AbstractMinecart.class, new AABB(-1, 60, -1, 12, 75, 10), entity -> true)
                .stream().findFirst().orElseThrow(() -> new AssertionError("Vanilla minecart disappeared"));
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.View view) {
        var result = new CompletableFuture<Sample>();
        context.runOnClient(client -> capture(client, view, result));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void capture(Minecraft client, LocalPreviewProps.View props, CompletableFuture<Sample> result) {
        var target = new PreviewTarget(WIDTH, HEIGHT, null);
        try {
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(target.target().getColorTexture(), new Vector4f(10 / 255f, 16 / 255f, 22 / 255f, 1),
                    target.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            var cart = firstCart(props);
            var origin = cart.position().subtract(0.5, 0, 0.5);
            var eye = new Vec3(0.5, 1.6, 4.5);
            var clip = new Matrix4f().perspective((float) Math.toRadians(60), (float) WIDTH / HEIGHT, 40f, 0.1f, true)
                    .lookAt(0.5f, 1.6f, 4.5f, 0.5f, 0.9f, 0.5f, 0f, 1f, 0f);
            int draws = NativePreviewProps.draw(client, encoder, target.target(), props, origin, eye, clip,
                    new Vector4f(0, 0, 0, 1), false, target.lightmap(client));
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
