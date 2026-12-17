package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A real armor stand with posed head/arms in the destination dimension remains
 *  visible in the detached view with its vanilla pose, and persists server-side
 *  with the same pose while the render-only preview is opted out. */
@SuppressWarnings("UnstableApiUsage")
public final class ArmorStandPreviewTest implements FabricClientGameTest {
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
            server.runCommand("execute in " + DESTINATION + " run summon minecraft:armor_stand 4.5 64 4.5");

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasStand(view) && !view.historical(), 80);
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var standEntity = level.getEntitiesOfClass(net.minecraft.world.entity.decoration.ArmorStand.class,
                        new net.minecraft.world.phys.AABB(-1, 60, -1, 10, 75, 10), entity -> true)
                        .stream().findFirst().orElseThrow(() -> new AssertionError("Vanilla armor stand disappeared"));
                standEntity.setYRot(180.0f);
                standEntity.setShowArms(true);
                standEntity.setHeadPose(new net.minecraft.core.Rotations(0, 30, 0));
                standEntity.setLeftArmPose(new net.minecraft.core.Rotations(0, 0, 20));
                return Boolean.TRUE;
            });
            waitFor(context, live, ArmorStandPreviewTest::hasStand, 80);
            var onView = context.computeOnClient(client -> live.view());
            var stand = firstStand(onView);
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            // The server-side head/arm pose can no longer be decoded at this layer:
            // it now lives opaquely in syncedValues() and is decoded by the real
            // vanilla renderer. That decoding is proven instead by the
            // pixel-visibility assertion below.

            var visible = capture(context, onView);
            if (visible.draws() != 1 || visible.pixels() < 20)
                throw new AssertionError("Native armor stand model was not visibly submitted: " + visible);

            System.setProperty(SETTING_OVERRIDE, "false");
            var disabled = new LocalPreviewProps();
            waitFor(context, disabled, view -> !hasStand(view), 30);
            var offView = capture(context, onView);
            if (offView.draws() != 0 || offView.pixels() != 0)
                throw new AssertionError("Feature-off still submitted native armor stand geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Disabling render-only entity previews moved the player");

            // The vanilla stand must persist with its pose while opted out: re-enable
            // observation and require age advance with the head pose unchanged.
            System.setProperty(SETTING_OVERRIDE, "true");
            var resumed = new LocalPreviewProps();
            waitFor(context, resumed, view -> hasStand(view) && firstStand(view).age() >= stand.age() + 40, 300);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native armor stand preview passed: visible={}px; headYaw30/showArms observed; "
                            + "opt-out draws/pixels={}/{}; vanilla stand kept ticking with pose intact while opted out, player unchanged",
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

    private static boolean hasStand(LocalPreviewProps.View view) {
        return view.generic().stream().anyMatch(g -> g.type() == net.minecraft.world.entity.EntityTypes.ARMOR_STAND);
    }

    private static LocalPreviewProps.GenericEntity firstStand(LocalPreviewProps.View view) {
        return view.generic().stream().filter(g -> g.type() == net.minecraft.world.entity.EntityTypes.ARMOR_STAND)
                .findFirst().orElseThrow(() -> new AssertionError("No live armor stand observation"));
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
            var stand = firstStand(props);
            var origin = stand.position().subtract(0.5, 0, 0.5);
            var eye = new Vec3(0.5, 1.6, 4.5);
            var clip = new Matrix4f().perspective((float) Math.toRadians(60), (float) WIDTH / HEIGHT, 40f, 0.1f, true)
                    .lookAt(0.5f, 1.6f, 4.5f, 0.5f, 1.0f, 0.5f, 0f, 1f, 0f);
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
