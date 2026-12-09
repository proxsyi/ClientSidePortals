package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CompletableFuture;

@SuppressWarnings("UnstableApiUsage")
public final class NativePreviewPropsTest implements FabricClientGameTest {
    private static final int WIDTH = 256;
    private static final int HEIGHT = 144;

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        var baseline = new CompletableFuture<Sample>();
        var aged = new CompletableFuture<Sample>();
        var excluded = new CompletableFuture<Sample>();
        context.runOnClient(client -> {
            capture(client, 1, new Vector4f(0, 0, 0, 1), baseline);
            capture(client, 17, new Vector4f(0, 0, 0, 1), aged);
            capture(client, 17, new Vector4f(0, 0, 0, -4), excluded);
        });
        context.waitFor(client -> baseline.isDone() && aged.isDone() && excluded.isDone(), 100);
        var first = baseline.join();
        var next = aged.join();
        var clipped = excluded.join();
        if (first.draws != 2 || first.itemPixels < 12 || first.boatPixels < 100)
            throw new AssertionError("Native stone stack or oak boat was not drawn: " + first);
        if (next.draws != 2 || first.itemPixels == next.itemPixels && first.itemHash == next.itemHash)
            throw new AssertionError("Native age did not change the visible floating item: " + next);
        if (clipped.draws != 0 || clipped.itemPixels + clipped.boatPixels != 0)
            throw new AssertionError("Props escaped the detached exit plane: " + clipped);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Detached vanilla drops and boats passed: stone stack {}→{} pixels, oak boat {} pixels, exit clipped",
                first.itemPixels, next.itemPixels, first.boatPixels);
    }

    private static void capture(Minecraft client, float age, Vector4f plane, CompletableFuture<Sample> result) {
        var target = new PreviewTarget(WIDTH, HEIGHT);
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        encoder.clearColorAndDepthTextures(target.target().getColorTexture(), new Vector4f(0.04f, 0.06f, 0.08f, 1),
                target.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
        var eye = new Vec3(0, 1.3, 5);
        var clip = new Matrix4f().perspective((float) Math.toRadians(60), (float) WIDTH / HEIGHT, 40f, 0.1f, true)
                .lookAt(0f, 1.3f, 5f, 0f, 0.4f, 0f, 0f, 1f, 0f);
        var props = new LocalPreviewProps.View(
                List.of(new LocalPreviewProps.Item(new Vec3(-1.25, 0.2, 0), new ItemStack(Items.STONE, 32),
                        age, 0.17f, 1, LightCoordsUtil.FULL_BRIGHT)),
                List.of(new LocalPreviewProps.Boat(new Vec3(1.4, 0, 0), EntityTypes.OAK_BOAT, 35,
                        0, age, 2, 0, 0, 0, 0, 0, 0, false, LightCoordsUtil.FULL_BRIGHT)));
        final int rendered = NativePreviewProps.draw(client, encoder, target.target(), props, Vec3.ZERO, eye, clip, plane);
        encoder.submit();
        Screenshot.takeScreenshot(target.target(), image -> {
            try (image) {
                int background = image.getPixel(0, 0);
                int itemPixels = 0;
                int itemHash = 0;
                int boatPixels = 0;
                for (int y = 0; y < HEIGHT; y++) {
                    for (int x = 0; x < WIDTH; x++) {
                        int color = image.getPixel(x, y);
                        if (color == background) continue;
                        if (x < WIDTH / 2) {
                            itemPixels++;
                            itemHash = 31 * itemHash + color + x * 17 + y;
                        } else boatPixels++;
                    }
                }
                result.complete(new Sample(rendered, itemPixels, boatPixels, itemHash));
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            } finally {
                target.close();
            }
        });
    }

    private record Sample(int draws, int itemPixels, int boatPixels, int itemHash) {}
}
