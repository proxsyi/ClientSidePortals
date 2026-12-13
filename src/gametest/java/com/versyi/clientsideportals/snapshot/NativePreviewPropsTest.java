package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.nbt.CompoundTag;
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
        var dark = new CompletableFuture<Sample>();
        var blockOnly = new CompletableFuture<Sample>();
        var skyOnly = new CompletableFuture<Sample>();
        var turned = new CompletableFuture<Sample>();
        var netherLight = new CompletableFuture<Sample>();
        var netherZero = new CompletableFuture<Sample>();
        var netherSky = new CompletableFuture<Sample>();
        var netherBlock = new CompletableFuture<Sample>();
        var skyless = SnapshotLighting.read(new CompoundTag(), "test:skyless");
        var skied = SnapshotLighting.read(new CompoundTag(), "test:with_sky", true);
        var configured = SnapshotLighting.read(roundTripLighting(skied), "test:with_sky", true);
        if (skyless.skyFactor() != 0 || skied.skyFactor() != 1.0f || configured.skyFactor() != 0.25f)
            throw new AssertionError("Legacy custom destinations borrowed world lighting or ignored saved lighting");
        var legacy = SnapshotLighting.read(new CompoundTag(), "minecraft:the_nether");
        var roundTrip = SnapshotLighting.read(legacy.toTag(), "minecraft:the_nether");
        if (!legacy.equals(roundTrip) || roundTrip.skyFactor() != 0 || roundTrip.ambientColor().x() <= 0)
            throw new AssertionError("Nether light profile did not preserve its destination inputs");
        try (var world = context.worldBuilder().create()) {
            world.getConnection().waitForChunksRender();
            context.runOnClient(client -> {
                var visible = new Vector4f(0, 0, 0, 1);
                capture(client, 1, visible, LightCoordsUtil.FULL_BRIGHT, 35, baseline);
                capture(client, 17, visible, LightCoordsUtil.FULL_BRIGHT, 35, aged);
                capture(client, 17, new Vector4f(0, 0, 0, -4), LightCoordsUtil.FULL_BRIGHT, 35, excluded);
                capture(client, 1, visible, LightCoordsUtil.pack(0, 0), 35, dark);
                capture(client, 1, visible, LightCoordsUtil.pack(12, 0), 35, blockOnly);
                capture(client, 1, visible, LightCoordsUtil.pack(0, 12), 35, skyOnly);
                capture(client, 1, visible, LightCoordsUtil.FULL_BRIGHT, 110, turned);
                capture(client, 1, visible, LightCoordsUtil.FULL_BRIGHT, 35, true, netherLight);
                capture(client, 1, visible, LightCoordsUtil.pack(0, 0), 35, true, roundTrip, netherZero);
                capture(client, 1, visible, LightCoordsUtil.pack(0, 12), 35, true, roundTrip, netherSky);
                capture(client, 1, visible, LightCoordsUtil.pack(12, 0), 35, true, roundTrip, netherBlock);
            });
            context.waitFor(client -> baseline.isDone() && aged.isDone() && excluded.isDone()
                    && dark.isDone() && blockOnly.isDone() && skyOnly.isDone() && turned.isDone() && netherLight.isDone()
                    && netherZero.isDone() && netherSky.isDone() && netherBlock.isDone(), 100);
        }
        var first = baseline.join();
        var next = aged.join();
        var clipped = excluded.join();
        if (first.draws != 2 || first.itemPixels < 12 || first.boatPixels < 100)
            throw new AssertionError("Native stone stack or oak boat was not drawn: " + first);
        if (next.draws != 2 || first.itemPixels == next.itemPixels && first.itemHash == next.itemHash)
            throw new AssertionError("Native age did not change the visible floating item: " + next);
        if (clipped.draws != 0 || clipped.itemPixels + clipped.boatPixels != 0)
            throw new AssertionError("Props escaped the detached exit plane: " + clipped);
        var shadowed = dark.join();
        var torch = blockOnly.join();
        var daylight = skyOnly.join();
        var yawChanged = turned.join();
        var nether = netherLight.join();
        if (shadowed.boatPixels != first.boatPixels || shadowed.boatRgb * 1.4 >= first.boatRgb)
            throw new AssertionError("Native dark and bright boats did not differ in light: " + first + " vs " + shadowed);
        if (torch.boatPixels != first.boatPixels || daylight.boatPixels != first.boatPixels
                || torch.boatHash == daylight.boatHash)
            throw new AssertionError("Boat lightmap collapsed independent block/sky channels: " + torch + " vs " + daylight);
        if (nether.boatPixels != first.boatPixels || nether.boatHash == first.boatHash)
            throw new AssertionError("Nether face lighting did not differ from the host direction: " + nether);
        var destinationDark = netherZero.join();
        var destinationSky = netherSky.join();
        var destinationBlock = netherBlock.join();
        if (destinationDark.boatPixels != first.boatPixels || destinationSky.boatHash != destinationDark.boatHash
                || destinationSky.boatHash == daylight.boatHash || destinationBlock.boatRgb <= destinationDark.boatRgb)
            throw new AssertionError("Destination lightmap did not suppress sky and retain block light: "
                    + destinationDark + " vs " + destinationSky + " vs " + destinationBlock);
        if (destinationDark.itemHash != first.itemHash || destinationSky.itemHash != first.itemHash
                || destinationBlock.itemHash != first.itemHash)
            throw new AssertionError("Destination boat lightmap changed native item pixels: first=" + first
                    + ", dark=" + destinationDark + ", sky=" + destinationSky + ", block=" + destinationBlock);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Destination lightmap isolated from host: oak boat RGB sum dark={} sky={} block={}; item unchanged",
                destinationDark.boatRgb, destinationSky.boatRgb, destinationBlock.boatRgb);
        if (yawChanged.boatShapeHash == first.boatShapeHash)
            throw new AssertionError("Boat silhouette did not reflect native yaw: " + first + " vs " + yawChanged);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Detached vanilla drops and boats passed: stone stack {}→{} pixels, oak boat {} pixels, exit clipped; "
                        + "boat RGB sum bright={} dark={} block-only={} sky-only={}; Nether face light and yaw changed",
                first.itemPixels, next.itemPixels, first.boatPixels, first.boatRgb, shadowed.boatRgb,
                torch.boatRgb, daylight.boatRgb);
    }

    private static CompoundTag roundTripLighting(SnapshotLighting source) {
        var tag = source.toTag();
        tag.putFloat("skyFactor", 0.25f);
        return tag;
    }

    private static void capture(Minecraft client, float age, Vector4f plane, int boatLight, float boatYaw,
                                CompletableFuture<Sample> result) {
        capture(client, age, plane, boatLight, boatYaw, false, result);
    }

    private static void capture(Minecraft client, float age, Vector4f plane, int boatLight, float boatYaw,
                                boolean netherLighting, CompletableFuture<Sample> result) {
        capture(client, age, plane, boatLight, boatYaw, netherLighting, null, result);
    }

    private static void capture(Minecraft client, float age, Vector4f plane, int boatLight, float boatYaw,
                                boolean netherLighting, SnapshotLighting lighting, CompletableFuture<Sample> result) {
        var target = new PreviewTarget(WIDTH, HEIGHT, lighting);
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        encoder.clearColorAndDepthTextures(target.target().getColorTexture(), new Vector4f(0.04f, 0.06f, 0.08f, 1),
                target.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
        var eye = new Vec3(0, 1.3, 5);
        var clip = new Matrix4f().perspective((float) Math.toRadians(60), (float) WIDTH / HEIGHT, 40f, 0.1f, true)
                .lookAt(0f, 1.3f, 5f, 0f, 0.4f, 0f, 0f, 1f, 0f);
        var props = new LocalPreviewProps.View(
                List.of(new LocalPreviewProps.Item(new Vec3(-1.25, 0.2, 0), new ItemStack(Items.STONE, 32),
                        age, 0.17f, 1, LightCoordsUtil.FULL_BRIGHT)),
                List.of(new LocalPreviewProps.Boat(new Vec3(1.4, 0, 0), EntityTypes.OAK_BOAT, boatYaw,
                        0, age, 2, 0, 0, 0, 0, 0, 0, false, boatLight)));
        final int rendered = NativePreviewProps.draw(client, encoder, target.target(), props, Vec3.ZERO, eye, clip, plane,
                netherLighting, target.lightmap(client));
        encoder.submit();
        Screenshot.takeScreenshot(target.target(), image -> {
            try (image) {
                int background = image.getPixel(0, 0);
                int itemPixels = 0;
                int itemHash = 0;
                int boatPixels = 0;
                int boatHash = 0;
                int boatShapeHash = 0;
                long boatRgb = 0;
                for (int y = 0; y < HEIGHT; y++) {
                    for (int x = 0; x < WIDTH; x++) {
                        int color = image.getPixel(x, y);
                        if (color == background) continue;
                        if (x < WIDTH / 2) {
                            itemPixels++;
                            itemHash = 31 * itemHash + color + x * 17 + y;
                        } else {
                            boatPixels++;
                            boatHash = 31 * boatHash + color;
                            boatShapeHash = 31 * boatShapeHash + x + WIDTH * y;
                            boatRgb += ((color >>> 16) & 255) + ((color >>> 8) & 255) + (color & 255);
                        }
                    }
                }
                result.complete(new Sample(rendered, itemPixels, boatPixels, itemHash, boatHash, boatShapeHash, boatRgb));
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            } finally {
                target.close();
            }
        });
    }

    private record Sample(int draws, int itemPixels, int boatPixels, int itemHash, int boatHash,
                          int boatShapeHash, long boatRgb) {}
}
