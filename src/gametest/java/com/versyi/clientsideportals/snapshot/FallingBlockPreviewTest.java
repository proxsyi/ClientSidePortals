package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A real falling block remains visible in the detached view and resolves to terrain on landing. */
@SuppressWarnings("UnstableApiUsage")
public final class FallingBlockPreviewTest implements FabricClientGameTest {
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
            server.runCommand("execute in " + DESTINATION + " run summon minecraft:falling_block 4.5 110 4.5 "
                    + "{BlockState:{id:\"minecraft:anvil\"},Time:0,DropItem:0b,HurtEntities:0b}");

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasAnvil(view) && !view.historical(), 80);
            var onView = context.computeOnClient(client -> live.view());
            var anvil = firstAnvil(onView);
            double startY = anvil.position().y();
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            var visible = capture(context, onView);
            if (visible.draws() != 1 || visible.pixels() < 20)
                throw new AssertionError("Native falling-block model was not visibly submitted: " + visible);

            System.setProperty(SETTING_OVERRIDE, "false");
            var disabled = new LocalPreviewProps();
            waitFor(context, disabled, view -> view.fallingBlocks().isEmpty(), 30);
            var offView = capture(context, onView);
            if (offView.draws() != 0 || offView.pixels() != 0)
                throw new AssertionError("Feature-off still submitted native falling-block geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Disabling render-only entity previews moved the player");

            double movingY = server.computeOnServer(instance -> findFixture(instance.getLevel(Level.NETHER)).getY());
            if (!(movingY < startY - 0.1))
                throw new AssertionError("Feature-off changed or stalled vanilla falling-block motion: " + startY + " -> " + movingY);
            boolean landingCellStillAir = server.computeOnServer(instance ->
                    instance.getLevel(Level.NETHER).getBlockState(new BlockPos(4, 64, 4)).isAir());
            if (!landingCellStillAir)
                throw new AssertionError("Preview changed the destination landing cell before vanilla impact");

            System.setProperty(SETTING_OVERRIDE, "true");
            var landing = new LocalPreviewProps();
            waitFor(context, landing, view -> view.fallingBlocks().isEmpty(), 180);
            boolean landed = server.computeOnServer(instance -> {
                ServerLevel nether = instance.getLevel(Level.NETHER);
                return nether.getBlockState(new BlockPos(4, 64, 4)).is(net.minecraft.world.level.block.Blocks.ANVIL)
                        && nether.getEntitiesOfClass(FallingBlockEntity.class, new AABB(3, 63, 3, 6, 128, 6),
                                entity -> entity.getBlockState().is(net.minecraft.world.level.block.Blocks.ANVIL)).isEmpty();
            });
            if (!landed) throw new AssertionError("Vanilla landing did not resolve to an anvil block without a stale entity");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native falling-block preview passed: visible={}px; motion {}→{}; opt-out draws/pixels={}/{}; "
                            + "vanilla anvil landing resolved, player unchanged",
                    visible.pixels(), startY, movingY, offView.draws(), offView.pixels());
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

    private static boolean hasAnvil(LocalPreviewProps.View view) {
        return view.fallingBlocks().stream().anyMatch(block -> block.state().is(net.minecraft.world.level.block.Blocks.ANVIL));
    }

    private static LocalPreviewProps.FallingBlock firstAnvil(LocalPreviewProps.View view) {
        return view.fallingBlocks().stream()
                .filter(block -> block.state().is(net.minecraft.world.level.block.Blocks.ANVIL))
                .findFirst().orElseThrow(() -> new AssertionError("No live anvil falling-block observation"));
    }

    private static FallingBlockEntity findFixture(ServerLevel level) {
        return level.getEntitiesOfClass(FallingBlockEntity.class, new AABB(3, 63, 3, 6, 128, 6),
                        entity -> entity.getBlockState().is(net.minecraft.world.level.block.Blocks.ANVIL))
                .stream().findFirst().orElseThrow(() -> new AssertionError("Vanilla falling block disappeared before landing"));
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
            var block = firstAnvil(props);
            var origin = block.position().subtract(0.5, 0, 0.5);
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
