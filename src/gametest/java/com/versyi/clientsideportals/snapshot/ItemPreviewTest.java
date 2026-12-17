package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A real dropped item entity in the destination dimension remains visible in
 *  the detached view (cluster/bob state carried), and keeps ticking on the
 *  server while the render-only preview is opted out. */
@SuppressWarnings("UnstableApiUsage")
public final class ItemPreviewTest implements FabricClientGameTest {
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
            // Drop through the vanilla entity constructor (public
            // ItemEntity(Level, x, y, z, stack)); a 3-count cluster proves the
            // rendered-amount path. The item settles on the stone floor and
            // rests there bobbing, so every phase below can run slowly.
            int[] itemId = new int[1];
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var stack = new ItemStack(Items.DIAMOND_SWORD, 3);
                var item = new ItemEntity(level, 4.5, 64.2, 4.5, stack);
                level.addFreshEntity(item);
                itemId[0] = item.getId();
                return Boolean.TRUE;
            });

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasItem(view) && !view.historical()
                    && firstItem(view).age() >= 2, 80);
            var observed = firstItem(context.computeOnClient(client -> live.view()));
            var op = observed.position();
            if (!observed.stack().is(Items.DIAMOND_SWORD) || observed.stack().getCount() != 3
                    || op.x < 3.5 || op.x > 5.5 || op.z < 3.5 || op.z > 5.5 || op.y < 63.5 || op.y > 66.0)
                throw new AssertionError("Observed dropped item state does not match the server item: " + observed);
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            var visible = capture(context, firstItem(context.computeOnClient(client -> live.view())));
            if (visible.draws() != 1 || visible.pixels() < 20)
                throw new AssertionError("Native dropped item was not visibly submitted: " + visible);

            System.setProperty(SETTING_OVERRIDE, "false");
            var disabled = new LocalPreviewProps();
            waitFor(context, disabled, view -> view.items().isEmpty(), 30);
            var offView = capture(context, observed);
            if (offView.draws() != 0 || offView.pixels() != 0)
                throw new AssertionError("Feature-off still submitted native dropped item geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Disabling render-only entity previews moved the player");

            System.setProperty(SETTING_OVERRIDE, "true");
            waitFor(context, live, view -> hasItem(view)
                    && firstItem(view).age() >= observed.age() + 40, 300);
            boolean ticked = server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var entity = level.getEntity(itemId[0]);
                return entity != null && entity.tickCount >= observed.age() + 40;
            });
            if (!ticked)
                throw new AssertionError("Vanilla dropped item stopped ticking server-side");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native dropped item preview passed: visible={}px; sword3/cluster observed; opt-out draws/pixels={}/{}; "
                            + "vanilla dropped item kept ticking while opted out, player unchanged",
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

    private static boolean hasItem(LocalPreviewProps.View view) {
        return !view.items().isEmpty();
    }

    private static LocalPreviewProps.Item firstItem(LocalPreviewProps.View view) {
        return view.items().stream().findFirst()
                .orElseThrow(() -> new AssertionError("No live dropped item observation"));
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.Item item) {
        return capture(context, item, 180.0f, 11.31f);
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.Item item,
                                  float cameraYaw, float cameraPitch) {
        var result = new CompletableFuture<Sample>();
        context.runOnClient(client -> capture(client, item, cameraYaw, cameraPitch, result));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void capture(Minecraft client, LocalPreviewProps.Item item,
                                float cameraYaw, float cameraPitch,
                                CompletableFuture<Sample> result) {
        var target = new PreviewTarget(WIDTH, HEIGHT, null);
        try {
            var view = new LocalPreviewProps.View(java.util.List.of(item), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(), java.util.List.of(), false, System.nanoTime());
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(target.target().getColorTexture(), new Vector4f(10 / 255f, 16 / 255f, 22 / 255f, 1),
                    target.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            var origin = item.position().subtract(0.5, 1.2, 2.5);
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
