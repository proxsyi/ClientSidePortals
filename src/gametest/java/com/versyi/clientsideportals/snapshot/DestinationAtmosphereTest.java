package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;

@SuppressWarnings("UnstableApiUsage")
public final class DestinationAtmosphereTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")
                || Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            var overworld = new CompletableFuture<int[]>();
            var nether = new CompletableFuture<int[]>();
            var end = new CompletableFuture<int[]>();
            context.runOnClient(client -> {
                SnapshotAtmosphere captured = SnapshotAtmosphere.capture(client.level, client.player.getEyePosition());
                if (captured.skybox() != Skybox.OVERWORLD
                        || !captured.equals(SnapshotAtmosphere.read(captured.toTag(), "minecraft:overworld")))
                    throw new AssertionError("Native destination atmosphere did not round trip");
                var atmosphere = new SnapshotAtmosphere(Skybox.OVERWORLD, new Vector3f(0.3f, 0.55f, 1),
                        new Vector3f(0.85f, 0.04f, 0.04f), 8, 24);
                var projection = new Matrix4f().perspective((float) Math.toRadians(60), 1, 128, 0.1f, true);
                var plane = new Vector4f(0, 0, 0, 1);
                var atlas = (TextureAtlas) client.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS);
                var sprite = atlas.getSprite(Identifier.withDefaultNamespace("block/stone"));
                float u = (sprite.getU0() + sprite.getU1()) * 0.5f, v = (sprite.getV0() + sprite.getV1()) * 0.5f;
                var target = new PreviewTarget(96, 96);
                var encoder = RenderSystem.getDevice().createCommandEncoder();
                try (var storage = new ByteBufferBuilder(4096)) {
                    var buffer = new BufferBuilder(storage, PrimitiveTopology.QUADS, ChunkSectionLayer.SOLID.vertexFormat());
                    quad(buffer, -1.0f, -4, 0.45f, u, v);
                    quad(buffer, 8, -32, 3.6f, u, v);
                    try (var mesh = buffer.buildOrThrow()) {
                        var layer = new PreviewTarget.Layer(encoder.transientMemory().uploadGpu(mesh.vertexBuffer(), 16,
                                GpuBuffer.USAGE_VERTEX), mesh.drawState().indexCount());
                        target.drawUploaded(client, encoder, List.of(layer), projection, plane, Vec3.ZERO, null, atmosphere);
                        encoder.submit();
                    }
                }
                read(target, overworld);
                for (var pair : List.of(SnapshotAtmosphere.legacy("minecraft:the_nether"),
                        SnapshotAtmosphere.legacy("minecraft:the_end"))) {
                    var back = new PreviewTarget(96, 96);
                    var clear = RenderSystem.getDevice().createCommandEncoder();
                    back.drawUploaded(client, clear, List.of(), projection, plane, Vec3.ZERO, null, pair);
                    clear.submit();
                    read(back, pair.skybox() == Skybox.END ? end : nether);
                }
            });
            context.waitFor(client -> overworld.isDone() && nether.isDone() && end.isDone(), 120);
            int[] world = overworld.join(), netherPixels = nether.join(), endPixels = end.join();
            // Identical stone texels at two distances: near stays a lit stone color, far takes destination red fog.
            int near = world[48 * 96 + 27], far = world[48 * 96 + 69], zenith = world[8 * 96 + 48];
            if (red(far) < 195 || green(far) > 24 || red(near) >= 195 || blue(zenith) < 180)
                throw new AssertionError("Destination sky/fog pixels did not separate: near=%x far=%x top=%x"
                        .formatted(near, far, zenith));
            if (red(netherPixels[0]) <= blue(netherPixels[0]) * 3)
                throw new AssertionError("Nether empty background did not use destination fog");
            var colors = new HashSet<Integer>();
            for (int pixel : endPixels) colors.add(pixel);
            if (colors.size() < 5) throw new AssertionError("End sky did not sample the native texture: " + colors.size());
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Detached GPU atmosphere passed: near={} far={} sky={} End texture={} colors",
                    "%x".formatted(near), "%x".formatted(far), "%x".formatted(zenith), colors.size());
        }
    }

    private static int red(int color) { return (color >>> 16) & 255; }
    private static int green(int color) { return (color >>> 8) & 255; }
    private static int blue(int color) { return color & 255; }

    private static void quad(BufferBuilder buffer, float x, float z, float h, float u, float v) {
        for (float[] corner : new float[][] {{-h,-h},{h,-h},{h,h},{-h,h}}) {
            buffer.addVertex(x + corner[0], corner[1], z).setColor(255, 255, 255, 255)
                    .setUv(u, v).setUv2(240, 240);
        }
    }

    private static void read(PreviewTarget target, CompletableFuture<int[]> result) {
        Screenshot.takeScreenshot(target.target(), image -> {
            try (image) {
                int[] pixels = new int[image.getWidth() * image.getHeight()];
                for (int y = 0; y < image.getHeight(); y++)
                    for (int x = 0; x < image.getWidth(); x++)
                        pixels[y * image.getWidth() + x] = image.getPixel(x, y);
                result.complete(pixels);
            } finally {
                target.close();
            }
        });
    }
}
