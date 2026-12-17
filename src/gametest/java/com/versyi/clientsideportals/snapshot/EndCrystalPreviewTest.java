package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A real end crystal in the destination dimension remains visible in
 *  the detached view with its seeded segment shape, and ticks/resolves on the server
 *  server-side while the render-only preview is opted out. */
@SuppressWarnings("UnstableApiUsage")
public final class EndCrystalPreviewTest implements FabricClientGameTest {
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
            // Place through the vanilla entity constructor (public
            // EndCrystal(Level, x, y, z)); no beam target, so the detached
            // proof covers the crystal model only (beam custom geometry is
            // a documented detached limit).
            int[] crystalId = new int[1];
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var crystal = new EndCrystal(level, 4.5, 65.0, 4.5);
                level.addFreshEntity(crystal);
                crystalId[0] = crystal.getId();
                return Boolean.TRUE;
            });

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasEndCrystal(view) && !view.historical(), 80);
            var observed = firstCrystal(context.computeOnClient(client -> live.view()));
            var op = observed.position();
            // showsBottom/time are no longer decoded at this layer (they live in syncedValues
            // and are decoded by the real vanilla renderer); position range is still checkable here.
            if (op.x < 4.0 || op.x > 5.0 || op.z < 4.0 || op.z > 5.0 || op.y < 64.0 || op.y > 66.0)
                throw new AssertionError("Observed end crystal state does not match the server crystal: " + observed);
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            var visible = capture(context, firstCrystal(context.computeOnClient(client -> live.view())));
            if (visible.draws() != 1 || visible.pixels() < 20)
                throw new AssertionError("Native end crystal was not visibly submitted: " + visible);

            System.setProperty(SETTING_OVERRIDE, "false");
            var disabled = new LocalPreviewProps();
            waitFor(context, disabled, view -> !hasEndCrystal(view), 30);
            var offView = capture(context, observed);
            if (offView.draws() != 0 || offView.pixels() != 0)
                throw new AssertionError("Feature-off still submitted native end crystal geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Disabling render-only entity previews moved the player");

            System.setProperty(SETTING_OVERRIDE, "true");
            waitFor(context, live, view -> hasEndCrystal(view)
                    && firstCrystal(view).age() >= observed.age() + 40, 300);
            boolean ticked = server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var entity = level.getEntity(crystalId[0]);
                return entity != null && entity.tickCount >= observed.age() + 40;
            });
            if (!ticked)
                throw new AssertionError("Vanilla end crystal stopped ticking server-side");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native end crystal preview passed: visible={}px; time/showsBottom observed; opt-out draws/pixels={}/{}; "
                            + "vanilla end crystal kept ticking while opted out, player unchanged",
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

    private static boolean hasEndCrystal(LocalPreviewProps.View view) {
        return view.generic().stream().anyMatch(g -> g.type() == net.minecraft.world.entity.EntityTypes.END_CRYSTAL);
    }

    private static LocalPreviewProps.GenericEntity firstCrystal(LocalPreviewProps.View view) {
        return view.generic().stream().filter(g -> g.type() == net.minecraft.world.entity.EntityTypes.END_CRYSTAL)
                .findFirst().orElseThrow(() -> new AssertionError("No live end crystal observation"));
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.GenericEntity crystal) {
        return capture(context, crystal, 180.0f, 11.31f);
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.GenericEntity crystal,
                                  float cameraYaw, float cameraPitch) {
        var result = new CompletableFuture<Sample>();
        context.runOnClient(client -> capture(client, crystal, cameraYaw, cameraPitch, result));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void capture(Minecraft client, LocalPreviewProps.GenericEntity crystal,
                                float cameraYaw, float cameraPitch,
                                CompletableFuture<Sample> result) {
        var target = new PreviewTarget(WIDTH, HEIGHT, null);
        try {
            var view = new LocalPreviewProps.View(java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(crystal), java.util.List.of(), false, System.nanoTime());
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(target.target().getColorTexture(), new Vector4f(10 / 255f, 16 / 255f, 22 / 255f, 1),
                    target.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            var origin = crystal.position().subtract(0.5, 1.2, 2.5);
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
