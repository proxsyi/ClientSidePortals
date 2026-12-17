package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A live primed TNT remains visible in the detached view, flashes/swells with its
 *  vanilla fuse, and resolves by exploding server-side without preview interference. */
@SuppressWarnings("UnstableApiUsage")
public final class PrimedTntPreviewTest implements FabricClientGameTest {
    private static final String DESTINATION = "minecraft:the_nether";
    private static final Vec3 ANCHOR = new Vec3(4.5, 88, 4.5);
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
            server.runCommand("execute in " + DESTINATION + " run fill 4 63 4 4 63 4 minecraft:stone");
            server.runCommand("execute in " + DESTINATION + " run fill 4 64 4 4 110 4 minecraft:air");
            server.runCommand("execute in " + DESTINATION + " run summon minecraft:tnt 4.5 100 4.5 {Fuse:140}");

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasTnt(view) && !view.historical(), 80);
            var onView = context.computeOnClient(client -> live.view());
            var tnt = firstTnt(onView);
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            var visible = capture(context, onView);
            if (visible.draws() != 1 || visible.pixels() < 20)
                throw new AssertionError("Native primed-TNT model was not visibly submitted: " + visible);

            System.setProperty(SETTING_OVERRIDE, "false");
            var disabled = new LocalPreviewProps();
            waitFor(context, disabled, view -> view.primedTnts().isEmpty(), 30);
            var offView = capture(context, onView);
            if (offView.draws() != 0 || offView.pixels() != 0)
                throw new AssertionError("Feature-off still submitted native primed-TNT geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Disabling render-only entity previews moved the player");

            int[] fuse = server.computeOnServer(instance -> {
                var found = findFixture(instance.getLevel(Level.NETHER));
                return new int[]{found.getFuse(), (int) found.getY()};
            });
            if (fuse[0] >= tnt.fuse())
                throw new AssertionError("Feature-off changed or stalled the vanilla fuse: " + tnt.fuse() + " -> " + fuse[0]);

            System.setProperty(SETTING_OVERRIDE, "true");
            var resolved = new LocalPreviewProps();
            waitFor(context, resolved, view -> view.primedTnts().isEmpty(), 400);
            boolean gone = server.computeOnServer(instance -> {
                ServerLevel nether = instance.getLevel(Level.NETHER);
                return nether.getEntitiesOfClass(PrimedTnt.class, new AABB(3, 60, 3, 6, 110, 6),
                        entity -> entity.getBlockState().is(net.minecraft.world.level.block.Blocks.TNT)).isEmpty();
            });
            if (!gone) throw new AssertionError("Vanilla explosion did not resolve the primed TNT without a stale entity");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native primed-TNT preview passed: visible={}px; fuse {}->{} while opted out; "
                            + "opt-out draws/pixels={}/{}; vanilla explosion resolved, player unchanged",
                    visible.pixels(), tnt.fuse(), fuse[0], offView.draws(), offView.pixels());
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

    private static boolean hasTnt(LocalPreviewProps.View view) {
        return view.primedTnts().stream().anyMatch(tnt -> tnt.state().is(net.minecraft.world.level.block.Blocks.TNT));
    }

    private static LocalPreviewProps.PrimedTnt firstTnt(LocalPreviewProps.View view) {
        return view.primedTnts().stream()
                .filter(tnt -> tnt.state().is(net.minecraft.world.level.block.Blocks.TNT))
                .findFirst().orElseThrow(() -> new AssertionError("No live primed-TNT observation"));
    }

    private static PrimedTnt findFixture(ServerLevel level) {
        return level.getEntitiesOfClass(PrimedTnt.class, new AABB(3, 60, 3, 6, 110, 6),
                        entity -> entity.getBlockState().is(net.minecraft.world.level.block.Blocks.TNT))
                .stream().findFirst().orElseThrow(() -> new AssertionError("Vanilla primed TNT disappeared before explosion"));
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
            var tnt = firstTnt(props);
            var origin = tnt.position().subtract(0.5, 0, 0.5);
            var eye = new Vec3(0.5, 1.5, 4.5);
            var clip = new Matrix4f().perspective((float) Math.toRadians(60), (float) WIDTH / HEIGHT, 40f, 0.1f, true)
                    .lookAt(0.5f, 1.5f, 4.5f, 0.5f, 0.5f, 0.5f, 0f, 1f, 0f);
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
