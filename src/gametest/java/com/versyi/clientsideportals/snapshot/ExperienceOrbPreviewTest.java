package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A real experience orb in the destination dimension remains visible in
 *  the detached view with its value/icon, and keeps ticking
 *  server-side while the render-only preview is opted out. */
@SuppressWarnings("UnstableApiUsage")
public final class ExperienceOrbPreviewTest implements FabricClientGameTest {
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
            server.runCommand("execute in " + DESTINATION + " run fill 3 64 6 5 66 6 minecraft:oak_fence");

            // Spawn through the vanilla entity constructor, far enough from
            // the player spawn that orb attraction cannot collect it mid-test
            // (public ExperienceOrb(Level, double, double, double, int)).
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var orb = new ExperienceOrb(level, 7.5, 65.8, 7.5, 17);
                level.addFreshEntity(orb);
                return Boolean.TRUE;
            });

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasExperienceOrb(view) && !view.historical(), 80);
            var observed = firstExperienceOrb(context.computeOnClient(client -> live.view()));
            var op = observed.position();
            if (observed.value() != 17 || observed.icon() < 0 || observed.icon() > 9
                    || op.x < 6.0 || op.x > 9.0 || op.z < 6.0 || op.z > 9.0 || op.y < 63.0 || op.y > 67.0)
                throw new AssertionError("Observed experience-orb state does not match the server orb: " + observed);
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            var visible = capture(context, firstExperienceOrb(context.computeOnClient(client -> live.view())));
            if (visible.draws() != 1 || visible.pixels() < 20)
                throw new AssertionError("Native experience-orb model was not visibly submitted: " + visible);

            System.setProperty(SETTING_OVERRIDE, "false");
            var disabled = new LocalPreviewProps();
            waitFor(context, disabled, view -> view.experienceOrbs().isEmpty(), 30);
            var offView = capture(context, observed);
            if (offView.draws() != 0 || offView.pixels() != 0)
                throw new AssertionError("Feature-off still submitted native experience-orb geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Disabling render-only entity previews moved the player");

            System.setProperty(SETTING_OVERRIDE, "true");
            var resumed = new LocalPreviewProps();
            waitFor(context, resumed, view -> hasExperienceOrb(view) && firstExperienceOrb(view).age() >= observed.age() + 10, 120);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native experience-orb preview passed: visible={}px; value17/icon observed; opt-out draws/pixels={}/{}; "
                            + "vanilla experience orb kept ticking while opted out, player unchanged",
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

    private static boolean hasExperienceOrb(LocalPreviewProps.View view) {
        return !view.experienceOrbs().isEmpty();
    }

    private static LocalPreviewProps.ExperienceOrb firstExperienceOrb(LocalPreviewProps.View view) {
        return view.experienceOrbs().stream().findFirst()
                .orElseThrow(() -> new AssertionError("No live experience-orb observation"));
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.ExperienceOrb orb) {
        var result = new CompletableFuture<Sample>();
        context.runOnClient(client -> capture(client, orb, result));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void capture(Minecraft client, LocalPreviewProps.ExperienceOrb orb,
                                CompletableFuture<Sample> result) {
        var target = new PreviewTarget(WIDTH, HEIGHT, null);
        try {
            var view = new LocalPreviewProps.View(java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(), java.util.List.of(), java.util.List.of(orb), java.util.List.of(),
                    java.util.List.of(), java.util.List.of(), false, System.nanoTime());
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(target.target().getColorTexture(), new Vector4f(10 / 255f, 16 / 255f, 22 / 255f, 1),
                    target.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            var origin = orb.position().subtract(0.5, 1.2, 2.5);
            var eye = new Vec3(0.5, 1.6, 4.5);
            var clip = new Matrix4f().perspective((float) Math.toRadians(60), (float) WIDTH / HEIGHT, 40f, 0.1f, true)
                    .lookAt(0.5f, 1.6f, 4.5f, 0.5f, 1.2f, 0.5f, 0f, 1f, 0f);
            int draws = NativePreviewProps.draw(client, encoder, target.target(), view, origin, eye, clip,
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
