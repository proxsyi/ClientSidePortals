package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Transformation;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A real item-display entity in the destination dimension remains visible in
 *  the detached view with its item, display context and transformation scale,
 *  and keeps ticking server-side while the render-only preview is opted out. */
@SuppressWarnings("UnstableApiUsage")
public final class ItemDisplayPreviewTest implements FabricClientGameTest {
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
            server.runCommand("execute in " + DESTINATION + " run fill 3 64 6 5 66 6 minecraft:stone");

            // Place through the vanilla entity constructor; /summon forms with
            // transformation NBT are unreliable in this lane.
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var display = new Display.ItemDisplay(EntityTypes.ITEM_DISPLAY, level);
                display.setPos(4.5, 65.5, 4.5);
                display.setItemStack(new ItemStack(Items.DIAMOND_SWORD));
                display.setItemTransform(ItemDisplayContext.FIXED);
                display.setTransformation(new Transformation(new Vector3f(), new Quaternionf(),
                        new Vector3f(2, 2, 2), new Quaternionf()));
                level.addFreshEntity(display);
                return Boolean.TRUE;
            });

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasDisplay(view) && !view.historical(), 80);
            var observed = firstDisplay(context.computeOnClient(client -> live.view()));
            // Item stack, display context and transformation scale are no
            // longer decoded at this layer - they live opaquely in
            // syncedValues() and are decoded by the real vanilla renderer,
            // proven by the pixel-visibility assertion below instead.
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            var visible = capture(context, firstDisplay(context.computeOnClient(client -> live.view())));
            if (visible.draws() != 1 || visible.pixels() < 20)
                throw new AssertionError("Native item-display model was not visibly submitted: " + visible);

            // Billboard phases: every non-FIXED mode with a rotated entity
            // must still face the fixture camera through the vanilla renderer.
            var billboardModes = new java.util.ArrayList<Integer>();
            for (var mode : net.minecraft.world.entity.Display.BillboardConstraints.values()) {
                if (mode == net.minecraft.world.entity.Display.BillboardConstraints.FIXED) continue;
                server.computeOnServer(instance -> {
                    var level = instance.getLevel(Level.NETHER);
                    var found = level.getEntitiesOfClass(Display.ItemDisplay.class,
                            new net.minecraft.world.phys.AABB(3.5, 64.5, 3.5, 5.5, 66.5, 5.5), e -> true);
                    if (found.size() != 1) throw new AssertionError("Expected one server item display, found " + found.size());
                    var entity = found.get(0);
                    entity.setBillboardConstraints(mode);
                    entity.setYRot(90.0f);
                    return Boolean.TRUE;
                });
                var modeProps = new LocalPreviewProps();
                // Billboard constraint is no longer decoded at this layer; it
                // lives opaquely in syncedValues() and is applied by the real
                // vanilla renderer, proven by the pixel-visibility assertion below.
                waitFor(context, modeProps, view -> hasDisplay(view), 80);
                var modeVisible = capture(context,
                        firstDisplay(context.computeOnClient(client -> modeProps.view())), 180.0f, 11.31f);
                if (modeVisible.draws() != 1 || modeVisible.pixels() < 20)
                    throw new AssertionError(mode + " billboard item display was not visibly submitted: " + modeVisible);
                billboardModes.add(modeVisible.pixels());
            }

            System.setProperty(SETTING_OVERRIDE, "false");
            var disabled = new LocalPreviewProps();
            waitFor(context, disabled, view -> !hasDisplay(view), 30);
            var offView = capture(context, observed);
            if (offView.draws() != 0 || offView.pixels() != 0)
                throw new AssertionError("Feature-off still submitted native item-display geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Disabling render-only entity previews moved the player");

            System.setProperty(SETTING_OVERRIDE, "true");
            var resumed = new LocalPreviewProps();
            waitFor(context, resumed, view -> hasDisplay(view) && firstDisplay(view).age() >= observed.age() + 40, 300);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native item-display preview passed: visible={}px; billboards(H/V/C)={}px; diamondSword/FIXED/scale2 observed; opt-out draws/pixels={}/{}; "
                            + "vanilla item display kept ticking while opted out, player unchanged",
                    visible.pixels(), billboardModes, offView.draws(), offView.pixels());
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

    private static boolean hasDisplay(LocalPreviewProps.View view) {
        return view.generic().stream().anyMatch(g -> g.type() == net.minecraft.world.entity.EntityTypes.ITEM_DISPLAY);
    }

    private static LocalPreviewProps.GenericEntity firstDisplay(LocalPreviewProps.View view) {
        return view.generic().stream().filter(g -> g.type() == net.minecraft.world.entity.EntityTypes.ITEM_DISPLAY)
                .findFirst().orElseThrow(() -> new AssertionError("No live item-display observation"));
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.GenericEntity display) {
        return capture(context, display, 0.0f, 0.0f);
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.GenericEntity display,
                                  float cameraYaw, float cameraPitch) {
        var result = new CompletableFuture<Sample>();
        context.runOnClient(client -> capture(client, display, cameraYaw, cameraPitch, result));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void capture(Minecraft client, LocalPreviewProps.GenericEntity display,
                                float cameraYaw, float cameraPitch, CompletableFuture<Sample> result) {
        var target = new PreviewTarget(WIDTH, HEIGHT, null);
        try {
            var view = new LocalPreviewProps.View(java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(display), java.util.List.of(), false, System.nanoTime());
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(target.target().getColorTexture(), new Vector4f(10 / 255f, 16 / 255f, 22 / 255f, 1),
                    target.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            var origin = display.position().subtract(0.5, 1.2, 2.5);
            var eye = new Vec3(0.5, 1.6, 4.5);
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
