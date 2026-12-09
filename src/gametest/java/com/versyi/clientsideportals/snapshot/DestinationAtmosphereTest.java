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
import net.minecraft.world.attribute.EnvironmentAttributeMap;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.attribute.SpatialAttributeInterpolator;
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
            var viewDistance = new CompletableFuture<int[]>();
            var nether = new CompletableFuture<int[]>();
            var end = new CompletableFuture<int[]>();
            context.runOnClient(client -> {
                verifyBiomeTransition();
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
                    quad(buffer, 0, -16, 1.35f, u, v);
                    quad(buffer, 8, -32, 3.6f, u, v);
                    try (var mesh = buffer.buildOrThrow()) {
                        var layer = new PreviewTarget.Layer(encoder.transientMemory().uploadGpu(mesh.vertexBuffer(), 16,
                                GpuBuffer.USAGE_VERTEX), mesh.drawState().indexCount());
                        target.drawUploaded(client, encoder, List.of(layer), projection, plane, Vec3.ZERO, null, atmosphere);
                        encoder.submit();
                    }
                }
                read(target, overworld);
                // Even when atmospheric fog is out of range, Minecraft's separate
                // user/server view-distance fog must still apply.
                var distanceTarget = new PreviewTarget(96, 96);
                var distanceEncoder = RenderSystem.getDevice().createCommandEncoder();
                float cap = client.options.getEffectiveRenderDistance() * 16f;
                var distanceProjection = new Matrix4f().perspective((float) Math.toRadians(60), 1, 4096, 0.1f, true);
                try (var storage = new ByteBufferBuilder(4096)) {
                    var buffer = new BufferBuilder(storage, PrimitiveTopology.QUADS, ChunkSectionLayer.SOLID.vertexFormat());
                    quad(buffer, -1.0f, -4, 0.45f, u, v);
                    quad(buffer, cap * 0.29f, -cap * 1.05f, cap * 0.12f, u, v);
                    try (var mesh = buffer.buildOrThrow()) {
                        var layer = new PreviewTarget.Layer(distanceEncoder.transientMemory().uploadGpu(mesh.vertexBuffer(), 16,
                                GpuBuffer.USAGE_VERTEX), mesh.drawState().indexCount());
                        var distanceAtmosphere = new SnapshotAtmosphere(Skybox.OVERWORLD, atmosphere.skyColor(),
                                atmosphere.fogColor(), 4096, 8192);
                        distanceTarget.drawUploaded(client, distanceEncoder, List.of(layer), distanceProjection, plane,
                                Vec3.ZERO, null, distanceAtmosphere);
                        distanceEncoder.submit();
                    }
                }
                read(distanceTarget, viewDistance);
                for (var pair : List.of(SnapshotAtmosphere.legacy("minecraft:the_nether"),
                        SnapshotAtmosphere.legacy("minecraft:the_end"))) {
                    var back = new PreviewTarget(96, 96);
                    var clear = RenderSystem.getDevice().createCommandEncoder();
                    back.drawUploaded(client, clear, List.of(), projection, plane, Vec3.ZERO, null, pair);
                    clear.submit();
                    read(back, pair.skybox() == Skybox.END ? end : nether);
                }
            });
            context.waitFor(client -> overworld.isDone() && viewDistance.isDone() && nether.isDone() && end.isDone(), 120);
            int[] world = overworld.join(), netherPixels = nether.join(), endPixels = end.join();
            // Identical stone texels at two distances: near stays a lit stone color, far takes destination red fog.
            int near = world[48 * 96 + 27], mid = world[48 * 96 + 48];
            int far = world[48 * 96 + 69], zenith = world[8 * 96 + 48];
            if (red(far) < 195 || green(far) > 24 || red(near) >= 195 || blue(zenith) < 180)
                throw new AssertionError("Destination sky/fog pixels did not separate: near=%x far=%x top=%x"
                        .formatted(near, far, zenith));
            // Sixteen blocks is half-way through this fixture's 8–24 block atmospheric ramp.
            // All three quads use identical texels and light coordinates, so a harsh cutoff
            // or a non-linear fog ramp cannot pass just by matching its end points.
            if (!nearMidpoint(red(near), red(mid), red(far))
                    || !nearMidpoint(green(near), green(mid), green(far))) {
                throw new AssertionError("Destination fog gradient did not interpolate: near=%x mid=%x far=%x"
                        .formatted(near, mid, far));
            }
            int[] cap = viewDistance.join();
            int nearCap = cap[48 * 96 + 27], beyondCap = cap[48 * 96 + 71];
            if (red(nearCap) >= 195 || red(beyondCap) < 195 || green(beyondCap) > 24) {
                throw new AssertionError("Native render-distance fog did not remain separate from atmosphere: near=%x far=%x"
                        .formatted(nearCap, beyondCap));
            }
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

    private static void verifyBiomeTransition() {
        var attribute = EnvironmentAttributes.FOG_COLOR;
        var crimson = EnvironmentAttributeMap.builder().set(attribute, new Vector3f(0.6f, 0.04f, 0.04f)).build();
        var warped = EnvironmentAttributeMap.builder().set(attribute, new Vector3f(0.05f, 0.4f, 0.2f)).build();
        var probe = new SpatialAttributeInterpolator();
        SnapshotNetherFog.blendBiomes(new Vec3(-32, 64, 0), (x, y, z) -> x < 0 ? crimson : warped, probe);
        float left = probe.applyAttributeLayer(attribute, attribute.defaultValue()).x();
        SnapshotNetherFog.blendBiomes(new Vec3(0, 64, 0), (x, y, z) -> x < 0 ? crimson : warped, probe);
        float boundary = probe.applyAttributeLayer(attribute, attribute.defaultValue()).x();
        SnapshotNetherFog.blendBiomes(new Vec3(32, 64, 0), (x, y, z) -> x < 0 ? crimson : warped, probe);
        float right = probe.applyAttributeLayer(attribute, attribute.defaultValue()).x();
        if (left < 0.59f || right > 0.06f || boundary >= left - 0.03f || boundary <= right + 0.03f) {
            throw new AssertionError("Detached fog did not blend saved Nether biome boundaries");
        }
    }

    private static boolean nearMidpoint(int near, int mid, int far) {
        return Math.abs(2 * mid - near - far) <= 10;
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
