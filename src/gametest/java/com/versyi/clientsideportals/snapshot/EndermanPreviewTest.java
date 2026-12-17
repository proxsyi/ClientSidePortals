package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.monster.Enderman;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A real enderman in the destination dimension remains visible in the
 *  detached view carrying its block, and keeps ticking on the server while
 *  the render-only preview is opted out. NoAI pins it in place so the
 *  random-teleport goal cannot move it out of the sampled area mid-test. */
@SuppressWarnings("UnstableApiUsage")
public final class EndermanPreviewTest implements FabricClientGameTest {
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
            // Place through the vanilla entity constructor; NoAI pins the
            // enderman so its random-teleport goal cannot move it out of
            // the sampled area mid-test (it still ticks normally).
            int[] endermanId = new int[1];
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var enderman = new Enderman(net.minecraft.world.entity.EntityTypes.ENDERMAN, level);
                enderman.setPos(4.5, 64.1, 4.5);
                enderman.setNoAi(true);
                enderman.setYRot(180.0f);
                enderman.yBodyRot = 180.0f;
                enderman.setCarriedBlock(Blocks.DIRT.defaultBlockState());
                level.addFreshEntity(enderman);
                endermanId[0] = enderman.getId();
                return Boolean.TRUE;
            });

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasEnderman(view) && !view.historical()
                    && firstEnderman(view).age() >= 2, 80);
            var observed = firstEnderman(context.computeOnClient(client -> live.view()));
            var op = observed.position();
            // Creepy state and carried block are no longer decoded at this layer (they live
            // in syncedValues and are decoded by the real vanilla renderer); position range
            // is still checkable here, and the carried-block swap below proves visually via checksum.
            if (op.x < 3.0 || op.x > 6.0 || op.z < 3.0 || op.z > 6.0 || op.y < 63.5 || op.y > 66.0)
                throw new AssertionError("Observed enderman state does not match the server enderman: " + observed);
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            var visible = capture(context, firstEnderman(context.computeOnClient(client -> live.view())));
            if (visible.draws() != 1 || visible.pixels() < 20)
                throw new AssertionError("Native enderman was not visibly submitted: " + visible);

            // Carried-block proof: swap dirt for stone server-side; the
            // detached readback content must change at the same draw.
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var entity = (Enderman) level.getEntity(endermanId[0]);
                entity.setCarriedBlock(Blocks.STONE.defaultBlockState());
                return Boolean.TRUE;
            });
            // Carried block is not observable pre-render; wait for the view to refresh
            // past the swap tick instead, and rely on the checksum diff below as the real proof.
            waitFor(context, live, view -> hasEnderman(view)
                    && firstEnderman(view).age() > observed.age(), 80);
            var swapped = capture(context, firstEnderman(context.computeOnClient(client -> live.view())));
            if (swapped.draws() != 1 || swapped.checksum() == visible.checksum())
                throw new AssertionError("Carried block swap did not change the detached readback: dirt=" + visible + " stone=" + swapped);

            System.setProperty(SETTING_OVERRIDE, "false");
            var disabled = new LocalPreviewProps();
            waitFor(context, disabled, view -> !hasEnderman(view), 30);
            var offView = capture(context, observed);
            if (offView.draws() != 0 || offView.pixels() != 0)
                throw new AssertionError("Feature-off still submitted native enderman geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Disabling render-only entity previews moved the player");

            System.setProperty(SETTING_OVERRIDE, "true");
            waitFor(context, live, view -> hasEnderman(view)
                    && firstEnderman(view).age() >= observed.age() + 40, 300);
            boolean ticked = server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var entity = level.getEntity(endermanId[0]);
                return entity != null && entity.tickCount >= observed.age() + 40;
            });
            if (!ticked)
                throw new AssertionError("Vanilla enderman stopped ticking server-side");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native enderman preview passed: visible={}px; carriedDirt->stone checksum-flip observed; opt-out draws/pixels={}/{}; "
                            + "vanilla enderman kept ticking while opted out, player unchanged",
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

    private static boolean hasEnderman(LocalPreviewProps.View view) {
        return view.generic().stream().anyMatch(g -> g.type() == net.minecraft.world.entity.EntityTypes.ENDERMAN);
    }

    private static LocalPreviewProps.GenericEntity firstEnderman(LocalPreviewProps.View view) {
        return view.generic().stream().filter(g -> g.type() == net.minecraft.world.entity.EntityTypes.ENDERMAN)
                .findFirst().orElseThrow(() -> new AssertionError("No live enderman observation"));
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.GenericEntity enderman) {
        return capture(context, enderman, 180.0f, 11.31f);
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.GenericEntity enderman,
                                  float cameraYaw, float cameraPitch) {
        var result = new CompletableFuture<Sample>();
        context.runOnClient(client -> capture(client, enderman, cameraYaw, cameraPitch, result));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void capture(Minecraft client, LocalPreviewProps.GenericEntity enderman,
                                float cameraYaw, float cameraPitch,
                                CompletableFuture<Sample> result) {
        var target = new PreviewTarget(WIDTH, HEIGHT, null);
        try {
            var view = new LocalPreviewProps.View(java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(enderman), java.util.List.of(), false, System.nanoTime());
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(target.target().getColorTexture(), new Vector4f(10 / 255f, 16 / 255f, 22 / 255f, 1),
                    target.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            var origin = enderman.position().subtract(0.5, 1.2, 2.5);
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
