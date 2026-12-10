package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** A live Nether frame and the detached production pass, with the exact same camera. */
@SuppressWarnings("UnstableApiUsage")
public final class NativeNetherFrameTest implements FabricClientGameTest {
    private static final List<Probe> PROBES = List.of(
            new Probe("glowstone", 6.5f, 67.5f, 10),
            new Probe("magma", 7.5f, 67.5f, 10),
            new Probe("shroomlight", 8.5f, 67.5f, 10),
            new Probe("glass", 5.5f, 67.5f, 10),
            new Probe("netherrack", 8.5f, 66.5f, 10),
            new Probe("roof shadow", 10.5f, 66.5f, 10),
            new Probe("floor/lit", 7.5f, 65, 7.5f),
            new Probe("floor/beneath-roof", 10.5f, 65, 7.5f),
            new Probe("corner", 11.0f, 65.25f, 9.9f));

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")
                || Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        try (var game = context.worldBuilder().create()) {
            var server = game.getServer();
            String nether = "execute in minecraft:the_nether run ";
            server.runCommand(nether + "forceload add -16 -16 31 31");
            context.waitTicks(40);
            server.runCommand(nether + "fill 0 65 0 15 76 15 minecraft:air");
            server.runCommand(nether + "fill 0 64 0 15 64 15 minecraft:polished_blackstone_bricks");
            server.runCommand(nether + "fill 3 65 11 12 72 12 minecraft:netherrack");
            server.runCommand(nether + "fill 3 66 10 12 66 10 minecraft:crimson_nylium");
            server.runCommand(nether + "setblock 5 67 10 minecraft:cyan_stained_glass");
            server.runCommand(nether + "fill 10 68 6 13 68 12 minecraft:polished_blackstone_bricks");
            server.runCommand(nether + "fill 11 65 9 12 67 10 minecraft:polished_blackstone_bricks");
            server.runCommand(nether + "fill 2 64 1 5 68 1 minecraft:obsidian");
            server.runCommand(nether + "fill 3 65 1 4 67 1 minecraft:nether_portal[axis=x]");
            server.runCommand("gamemode creative @a");
            server.runCommand(nether + "tp @a 8.25 65 3.25 0 5");
            context.waitFor(client -> client.level.dimension().equals(Level.NETHER)
                    && client.gui.screen() == null && Math.abs(client.player.getZ() - 3.25) < 0.01
                    && client.level.getBlockState(new BlockPos(5, 67, 11)).is(Blocks.NETHERRACK), 240);
            game.getConnection().waitForChunksRender();
            // Place emitters after the player is actually tracking the Nether
            // chunks, so the comparison sees a committed light update, not a
            // freshly arrived chunk packet with stale/missing block light.
            server.runCommand(nether + "setblock 6 67 10 minecraft:glowstone");
            server.runCommand(nether + "setblock 7 67 10 minecraft:magma_block");
            server.runCommand(nether + "setblock 8 67 10 minecraft:shroomlight");
            var nearGlow = new BlockPos(6, 67, 9);
            var nearShroom = new BlockPos(8, 67, 9);
            var litFloor = new BlockPos(7, 65, 7);
            server.waitFor(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var lighting = level.getLightEngine().getLayerListener(LightLayer.BLOCK);
                return lighting.getLightValue(nearGlow) == 14 && lighting.getLightValue(nearShroom) == 14
                        && lighting.getLightValue(litFloor) == 9;
            }, 180);
            context.waitFor(client -> {
                var lighting = client.level.getLightEngine().getLayerListener(LightLayer.BLOCK);
                return client.level.getBlockState(new BlockPos(6, 67, 10)).is(Blocks.GLOWSTONE)
                        && lighting.getLightValue(nearGlow) == 14 && lighting.getLightValue(nearShroom) == 14
                        && lighting.getLightValue(litFloor) == 9;
            }, 180);
            game.getConnection().waitForChunksRender();
            var live = new CompletableFuture<FrameSamples>();
            var detached = new CompletableFuture<FrameSamples>();
            var projected = new ArrayList<int[]>();
            context.runOnClient(client -> { if (!client.gui.hud.isHidden()) client.gui.hud.toggle(); });
            context.waitTicks(20);
            // A screenshot scheduled from the test thread can see the previous
            // completed native frame while detached drawing samples this tick's atlas.
            // Evaluate the pair inside one post-world render callback: no animation
            // tick or atlas publish can happen between the two command submissions.
            var trace = new java.util.concurrent.atomic.AtomicReference<java.util.function.Consumer<LevelRenderContext>>();
            LevelRenderEvents.END_MAIN.register(render -> {
                var pending = trace.getAndSet(null);
                if (pending != null) pending.accept(render);
            });
            try {
                context.runOnClient(client -> trace.set(render -> {
                    var camera = render.levelState().cameraRenderState;
                    var eye = camera.pos;
                    // This scene occupies the single section rooted at (0,64,0).
                    var localEye = eye.subtract(0, 64, 0);
                    var clip = HostProjection.withView(camera.projectionMatrix, camera.viewRotationMatrix).translate(
                            (float) -localEye.x, (float) -localEye.y, (float) -localEye.z);
                    var host = render.gameRenderer().mainRenderTarget();
                    int w = host.width, h = host.height;
                    for (var probe : PROBES) {
                        var p = clip.transform(new Vector4f(probe.x, probe.y - 64, probe.z, 1));
                        projected.add(new int[] {(int) ((p.x / p.w + 1) * w / 2), (int) ((1 - p.y / p.w) * h / 2)});
                    }
                    Screenshot.takeScreenshot(host, image -> {
                        try (image) { live.complete(samples(image, projected)); }
                    });
                    var opening = new PortalOpening("minecraft:the_nether", new BlockPos(3, 65, 1), Direction.Axis.X, 2, 3);
                    try {
                        var captured = NetherSnapshots.capture(client.level, new ChunkPos(0, 0), eye, 1);
                        var region = SnapshotRegion.fromCapture(opening, captured);
                        var light = SnapshotBlockLight.rebuild(region);
                        logLightingInputs(client, region, light, eye);
                        var atmosphere = SnapshotNetherFog.create(client.level, region)
                                .at(eye, client.options.getEffectiveRenderDistance());
                        PreviewMeshProbe.compile(client, client.level, region, light, mesh -> {
                            var encoder = RenderSystem.getDevice().createCommandEncoder();
                            var layers = new ArrayList<PreviewTarget.Layer>();
                            for (var kind : ChunkSectionLayer.values()) {
                                var data = mesh.renderedLayers.get(kind);
                                if (data == null) continue;
                                var gpu = encoder.transientMemory().uploadGpu(data.vertexBuffer(), 16, GpuBuffer.USAGE_VERTEX);
                                layers.add(new PreviewTarget.Layer(gpu, data.drawState().indexCount(), 0, 0, 0,
                                        kind.translucent() ? mesh.transparencyState : null, false, kind));
                            }
                            var target = new PreviewTarget(w, h, region.lighting());
                            target.drawUploaded(client, encoder, layers, clip, new Vector4f(0, 0, 0, 1), localEye,
                                    null, atmosphere);
                            encoder.submit();
                            Screenshot.takeScreenshot(target.target(), image -> {
                                try (image) { detached.complete(samples(image, projected)); }
                                finally { target.close(); }
                            });
                        });
                    } catch (java.io.IOException failure) {
                        throw new java.io.UncheckedIOException(failure);
                    }
                    LoggerFactory.getLogger("client_side_portals_test").info(
                            "Paired native/detached Nether readbacks submitted in one world frame {}, tick {}, eye {}",
                            PreviewSession.worldFrameCount(), render.levelState().gameTime, eye);
                }));
                context.waitFor(client -> live.isDone() && detached.isDone(), 120);
            } finally {
                trace.set(null);
                context.runOnClient(client -> { if (client.gui.hud.isHidden()) client.gui.hud.toggle(); });
            }
            var nativeSamples = live.join();
            var detachedSamples = detached.join();
            logMagmaTexels(nativeSamples.magma(), detachedSamples.magma());
            verify(nativeSamples.averages(), detachedSamples.averages());
        }
    }

    private static void logLightingInputs(net.minecraft.client.Minecraft client, SnapshotRegion region,
                                          SnapshotBlockLight rebuilt, Vec3 eye) {
        var log = LoggerFactory.getLogger("client_side_portals_test");
        var nativeLight = client.gameRenderer.gameRenderState().lightmapRenderState;
        log.info("Matched Nether lightmap at {}: captured={}, live skylight={}, live block tint={}, live sky tint={}, live ambient={}",
                eye, region.lighting(), nativeLight.skyFactor, nativeLight.blockLightTint,
                nativeLight.skyLightColor, nativeLight.ambientColor);
        for (var probe : PROBES) {
            // Examine the air immediately in front of the wall face (or above the floor).
            var pos = BlockPos.containing(probe.x, probe.y + 0.01f, probe.z - 0.01f);
            var blockLight = rebuilt.engine().getLayerListener(LightLayer.BLOCK);
            var skyLight = rebuilt.engine().getLayerListener(LightLayer.SKY);
            int liveBlock = client.level.getLightEngine().getLayerListener(LightLayer.BLOCK).getLightValue(pos);
            int liveSky = client.level.getLightEngine().getLayerListener(LightLayer.SKY).getLightValue(pos);
            log.info("Matched Nether probe {} at {}: native light block/sky={}/{}, rebuilt={}/{}",
                    probe.name, pos, liveBlock, liveSky, blockLight.getLightValue(pos), skyLight.getLightValue(pos));
        }
        var magma = new BlockPos(7, 67, 10);
        var nativeLayers = client.level.getLightEngine().getLayerListener(LightLayer.BLOCK);
        var detachedLayers = rebuilt.engine().getLayerListener(LightLayer.BLOCK);
        var faces = new ArrayList<String>();
        for (int z = -1; z <= 1; z++) for (int y = -1; y <= 1; y++) for (int x = -1; x <= 1; x++) {
            var pos = magma.offset(x, y, z);
            var nativeState = client.level.getBlockState(pos);
            var detachedState = region.blockState(pos).orElseThrow();
            int nativeLightLevel = nativeLayers.getLightValue(pos), detachedLightLevel = detachedLayers.getLightValue(pos);
            if (nativeState != detachedState || nativeLightLevel != detachedLightLevel)
                faces.add(pos + ":" + nativeState + "/" + detachedState + ":" + nativeLightLevel + "/" + detachedLightLevel);
        }
        log.info("Magma AO input: option={}, cardinal={}, emission live/cache={}/{}, 3x3x3 differing light/state={}",
                client.options.ambientOcclusion().get(), region.cardinalLightType(),
                client.level.getBlockState(magma).getLightEmission(), region.blockState(magma).orElseThrow().getLightEmission(),
                faces);

    }

    private static final int DETAIL_RADIUS = 5;
    private static final int DETAIL_WIDTH = DETAIL_RADIUS * 2 + 1;

    private record FrameSamples(int[] averages, int[] magma) {}

    private static FrameSamples samples(com.mojang.blaze3d.platform.NativeImage image, List<int[]> centers) {
        var values = new int[centers.size() * 3];
        for (int i = 0; i < centers.size(); i++) {
            var xy = centers.get(i);
            int red = 0, green = 0, blue = 0;
            for (int y = -2; y <= 2; y++) for (int x = -2; x <= 2; x++) {
                int pixel = image.getPixel(xy[0] + x, xy[1] + y);
                red += pixel >> 16 & 255;
                green += pixel >> 8 & 255;
                blue += pixel & 255;
            }
            values[i * 3] = red / 25;
            values[i * 3 + 1] = green / 25;
            values[i * 3 + 2] = blue / 25;
        }
        int[] magma = new int[DETAIL_WIDTH * DETAIL_WIDTH];
        var center = centers.get(1);
        int i = 0;
        for (int y = -DETAIL_RADIUS; y <= DETAIL_RADIUS; y++) for (int x = -DETAIL_RADIUS; x <= DETAIL_RADIUS; x++)
            magma[i++] = image.getPixel(center[0] + x, center[1] + y);
        return new FrameSamples(values, magma);
    }

    private static void logMagmaTexels(int[] nativePixels, int[] detachedPixels) {
        // Offsets are observation only: never shift an ROI to manufacture a parity pass.
        int same = -1, best = Integer.MAX_VALUE, bestX = 0, bestY = 0;
        for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) {
            int error = 0;
            for (int y = 2; y < DETAIL_WIDTH - 2; y++) for (int x = 2; x < DETAIL_WIDTH - 2; x++) {
                int a = nativePixels[y * DETAIL_WIDTH + x];
                int b = detachedPixels[(y + dy) * DETAIL_WIDTH + x + dx];
                for (int c = 0; c <= 16; c += 8) error += Math.abs((a >> c & 255) - (b >> c & 255));
            }
            if (dx == 0 && dy == 0) same = error;
            if (error < best) { best = error; bestX = dx; bestY = dy; }
        }
        var log = LoggerFactory.getLogger("client_side_portals_test");
        int center = nativePixels.length / 2;
        log.info("Same-frame magma texels: native center {}, detached center {}; 7x7 L1 same={}, best={} at offset ({},{})",
                Integer.toHexString(nativePixels[center]), Integer.toHexString(detachedPixels[center]), same, best, bestX, bestY);
        log.info("Magma red matrix native={}, detached={}", rows(nativePixels), rows(detachedPixels));
    }

    private static List<String> rows(int[] pixels) {
        var output = new ArrayList<String>();
        for (int y = 0; y < DETAIL_WIDTH; y++) {
            var row = new java.util.StringJoiner(",");
            for (int x = 0; x < DETAIL_WIDTH; x++) row.add(Integer.toString(pixels[y * DETAIL_WIDTH + x] >>> 16 & 255));
            output.add(row.toString());
        }
        return List.copyOf(output);
    }

    private static void verify(int[] nativeFrame, int[] detachedFrame) {
        var log = LoggerFactory.getLogger("client_side_portals_test");
        int max = 0;
        for (int i = 0; i < PROBES.size(); i++) {
            int j = i * 3;
            int delta = Math.max(Math.abs(nativeFrame[j] - detachedFrame[j]),
                    Math.max(Math.abs(nativeFrame[j + 1] - detachedFrame[j + 1]),
                            Math.abs(nativeFrame[j + 2] - detachedFrame[j + 2])));
            log.info("Matched Nether frame {}: native=[{}, {}, {}], detached=[{}, {}, {}], max delta={}",
                    PROBES.get(i).name, nativeFrame[j], nativeFrame[j + 1], nativeFrame[j + 2],
                    detachedFrame[j], detachedFrame[j + 1], detachedFrame[j + 2], delta);
            max = Math.max(max, delta);
        }
        if (max > 7) throw new AssertionError("Matched Nether frame channel changed by " + max + " levels");
    }

    private record Probe(String name, float x, float y, float z) {}
}
