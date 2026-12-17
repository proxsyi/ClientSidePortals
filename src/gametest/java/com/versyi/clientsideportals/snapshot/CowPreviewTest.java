package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A real cow wandering in the destination dimension remains visible in the detached
 *  view with vanilla pose/walk animation, and keeps ticking server-side while the
 *  render-only preview is opted out. */
@SuppressWarnings("UnstableApiUsage")
public final class CowPreviewTest implements FabricClientGameTest {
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
            server.runCommand("execute in " + DESTINATION + " run fill 0 64 0 8 65 0 minecraft:stone");
            server.runCommand("execute in " + DESTINATION + " run fill 0 64 8 8 65 8 minecraft:stone");
            server.runCommand("execute in " + DESTINATION + " run fill 0 64 0 0 65 8 minecraft:stone");
            server.runCommand("execute in " + DESTINATION + " run fill 8 64 0 8 65 8 minecraft:stone");
            server.runCommand("execute in " + DESTINATION + " run summon minecraft:cow 4.5 64.1 4.5");

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasCow(view) && !view.historical(), 80);
            var start = firstCow(context.computeOnClient(client -> live.view()));
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            // Real vanilla motion inside the pen must show up in the observation.
            // A cow may idle for a long while, so apply periodic server-side velocity
            // impulses (the same delta movement AI steering produces) toward a pen
            // corner between bounded waits until the observed cow has travelled.
            Vec3 startPos = start.position();
            for (int cycle = 0; cycle < 6; cycle++) {
                var current = context.computeOnClient(client -> live.view());
                if (current != null && hasCow(current)
                        && horizontal(firstCow(current).position(), startPos) > 1.2) break;
                server.computeOnServer(instance -> {
                    var cowEntity = findCow(instance.getLevel(Level.NETHER));
                    double dx = 7.0 - cowEntity.getX(), dz = 7.0 - cowEntity.getZ();
                    double length = Math.max(0.1, Math.sqrt(dx * dx + dz * dz));
                    cowEntity.setDeltaMovement(dx / length * 0.3, 0, dz / length * 0.3);
                    return Boolean.TRUE;
                });
                try {
                    waitFor(context, live, view -> hasCow(view)
                            && horizontal(firstCow(view).position(), startPos) > 1.2, 60);
                } catch (AssertionError timeout) {
                    // Cow still travelling/idle; next cycle re-impulses.
                }
            }
            var travelled = context.computeOnClient(client -> live.view());
            if (travelled == null || !hasCow(travelled)
                    || horizontal(firstCow(travelled).position(), startPos) <= 1.2)
                throw new AssertionError("Destination cow did not travel under vanilla entity physics: start="
                        + startPos + " view=" + (travelled == null ? null : travelled.generic()));
            var onView = context.computeOnClient(client -> live.view());
            var cow = firstCow(onView);
            double wandered = horizontal(cow.position(), start.position());

            var visible = capture(context, onView);
            if (visible.draws() != 1 || visible.pixels() < 20)
                throw new AssertionError("Native cow model was not visibly submitted: " + visible);

            System.setProperty(SETTING_OVERRIDE, "false");
            var disabled = new LocalPreviewProps();
            waitFor(context, disabled, view -> !hasCow(view), 30);
            var offView = capture(context, onView);
            if (offView.draws() != 0 || offView.pixels() != 0)
                throw new AssertionError("Feature-off still submitted native cow geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Disabling render-only entity previews moved the player");

            // The vanilla cow must keep ticking while opted out: re-enable observation
            // (rendering stays off for the opt-out capture above) and require the
            // observed age to advance on the gametest tick clock.
            System.setProperty(SETTING_OVERRIDE, "true");
            var resumed = new LocalPreviewProps();
            waitFor(context, resumed, view -> hasCow(view) && firstCow(view).age() >= cow.age() + 40, 300);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native cow preview passed: visible={}px; wandered {}m; opt-out draws/pixels={}/{}; "
                            + "vanilla cow kept ticking while opted out, player unchanged",
                    visible.pixels(), wandered, offView.draws(), offView.pixels());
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
            return view != null && predicate.test(view);
        }, limit);
    }

    private static boolean hasCow(LocalPreviewProps.View view) {
        return view.generic().stream().anyMatch(g -> g.type() == net.minecraft.world.entity.EntityTypes.COW);
    }

    private static LocalPreviewProps.GenericEntity firstCow(LocalPreviewProps.View view) {
        return view.generic().stream().filter(g -> g.type() == net.minecraft.world.entity.EntityTypes.COW)
                .findFirst().orElseThrow(() -> new AssertionError("No live cow observation"));
    }

    private static Cow findCow(ServerLevel level) {
        return level.getEntitiesOfClass(Cow.class, new AABB(-1, 60, -1, 10, 75, 10), entity -> true)
                .stream().findFirst().orElseThrow(() -> new AssertionError("Vanilla cow disappeared"));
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
            var cow = firstCow(props);
            var origin = cow.position().subtract(0.5, 0, 0.5);
            var eye = new Vec3(0.5, 1.6, 4.5);
            var clip = new Matrix4f().perspective((float) Math.toRadians(60), (float) WIDTH / HEIGHT, 40f, 0.1f, true)
                    .lookAt(0.5f, 1.6f, 4.5f, 0.5f, 0.8f, 0.5f, 0f, 1f, 0f);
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
