package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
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
            boolean uvWitness = Boolean.getBoolean("clientSidePortals.testSodiumMagmaUvWitness");
            var stockWitness = new CompletableFuture<int[]>();
            var baseWitness = new CompletableFuture<int[]>();
            var variantWitness = new CompletableFuture<int[]>();
            var authoredWitness = new CompletableFuture<int[]>();
            if (uvWitness) context.runOnClient(client -> {
                var loader = net.fabricmc.loader.api.FabricLoader.getInstance();
                if (!"0.9.4+mc26.3".equals(loader.getModContainer("sodium").orElseThrow().getMetadata().getVersion().getFriendlyString())
                        || loader.isModLoaded("iris") || !System.getProperty("os.name").startsWith("Mac")
                        || !"OpenGL".equalsIgnoreCase(RenderSystem.getDevice().getDeviceInfo().backendName())
                        || client.options.textureFiltering().get() != net.minecraft.client.TextureFilteringMethod.NONE
                        || client.options.getSoundSourceVolume(net.minecraft.sounds.SoundSource.MASTER) != 0f)
                    throw new AssertionError("Use pinned muted 26.3 Sodium 0.9.4, macOS OpenGL, and Texture Filtering None");
            });
            var live = new CompletableFuture<int[]>();
            var detached = new CompletableFuture<int[]>();
            var projected = new ArrayList<int[]>();
            context.runOnClient(client -> { if (!client.gui.hud.isHidden()) client.gui.hud.toggle(); });
            context.waitTicks(20);
            try {
                context.runOnClient(client -> {
                    var camera = client.gameRenderer.mainCamera();
                    var eye = camera.position();
                    // This scene occupies the single section rooted at (0,64,0).
                    var localEye = eye.subtract(0, 64, 0);
                    var clip = camera.getViewRotationProjectionMatrix(new Matrix4f()).translate(
                            (float) -localEye.x, (float) -localEye.y, (float) -localEye.z);
                    var host = client.gameRenderer.mainRenderTarget();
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
                            var diagnosticLayers = new ArrayList<PreviewTarget.Layer>();
                            var atlas = client.getTextureManager().getTexture(
                                    net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS).getTextureView();
                            for (var kind : ChunkSectionLayer.values()) {
                                var data = mesh.renderedLayers.get(kind);
                                if (data == null) continue;
                                var gpu = encoder.transientMemory().uploadGpu(data.vertexBuffer(), 16, GpuBuffer.USAGE_VERTEX);
                                layers.add(new PreviewTarget.Layer(gpu, data.drawState().indexCount(), 0, 0, 0,
                                        kind.translucent() ? mesh.transparencyState : null, false, kind));
                                if (uvWitness) {
                                    var localCopy = SodiumMagmaPhaseProbe.variant(kind, data.vertexBuffer(), atlas.getWidth(0), atlas.getHeight(0));
                                    diagnosticLayers.add(localCopy == null ? layers.getLast()
                                            : new PreviewTarget.Layer(encoder.transientMemory().uploadGpu(localCopy, 16, GpuBuffer.USAGE_VERTEX),
                                                    data.drawState().indexCount(), 0, 0, 0, null, false, kind));
                                }
                            }
                            var target = new PreviewTarget(w, h, region.lighting());
                            target.drawUploaded(client, encoder, layers, clip, new Vector4f(0, 0, 0, 1), localEye,
                                    null, atmosphere);
                            PreviewTarget adjusted = uvWitness ? new PreviewTarget(w, h, region.lighting()) : null;
                            if (adjusted != null) adjusted.drawUploaded(client, encoder, diagnosticLayers, clip,
                                    new Vector4f(0, 0, 0, 1), localEye, null, atmosphere);
                            var authored = uvWitness ? new PreviewTarget(w, h, region.lighting()) : null;
                            if (authored != null) {
                                var applied = SodiumMagmaPhaseProbe.authoredProjection(client);
                                if (host.width != w || host.height != h
                                        || host.getColorTexture().getFormat() != authored.target().getColorTexture().getFormat()
                                        || host.getDepthTexture().getFormat() != authored.target().getDepthTexture().getFormat())
                                    throw new AssertionError("Native and detached sampling require exact render surface format and dimensions");
                                var state = client.gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
                                var authoredEye = state.pos.subtract(0, 64, 0);
                                applied.translate((float) -authoredEye.x, (float) -authoredEye.y, (float) -authoredEye.z);
                                double maxCorner = SodiumMagmaPhaseProbe.cornerShift(clip, applied, w, h);
                                LoggerFactory.getLogger("client_side_portals_test").info(
                                        "Magma exact submitted clip vs camera helper: extent={}x{}, formats={}/{}, max corner displacement={}px, eye delta={}",
                                        w, h, host.getColorTexture().getFormat(), host.getDepthTexture().getFormat(),
                                        maxCorner, authoredEye.distanceTo(localEye));
                                authored.drawUploaded(client, encoder, layers, applied,
                                        new Vector4f(0, 0, 0, 1), authoredEye, null, atmosphere);
                            }
                            encoder.submit();
                            if (authored != null) {
                                Screenshot.takeScreenshot(authored.target(), image -> {
                                    try (image) { authoredWitness.complete(magmaNeighborhood(image, projected.get(1))); }
                                    finally { authored.close(); }
                                });
                            }
                            if (adjusted != null) {
                                // Native + unchanged detached + one-quad variant all read in this
                                // callback. The two detached routes share the exact command encoder.
                                Screenshot.takeScreenshot(host, image -> {
                                    try (image) { stockWitness.complete(magmaNeighborhood(image, projected.get(1))); }
                                });
                                Screenshot.takeScreenshot(adjusted.target(), image -> {
                                    try (image) { variantWitness.complete(magmaNeighborhood(image, projected.get(1))); }
                                    finally { adjusted.close(); }
                                });
                            }
                            Screenshot.takeScreenshot(target.target(), image -> {
                                try (image) {
                                    if (uvWitness) baseWitness.complete(magmaNeighborhood(image, projected.get(1)));
                                    detached.complete(samples(image, projected));
                                } finally { target.close(); }
                            });
                        });
                    } catch (java.io.IOException failure) {
                        throw new java.io.UncheckedIOException(failure);
                    }
                });
                context.waitFor(client -> live.isDone() && detached.isDone(), 120);
                if (uvWitness) {
                    context.waitFor(client -> stockWitness.isDone() && baseWitness.isDone() && variantWitness.isDone()
                            && authoredWitness.isDone(), 120);
                    var nativeTexels = stockWitness.join();
                    var base = baseWitness.join();
                    var variant = variantWitness.join();
                    LoggerFactory.getLogger("client_side_portals_test").info(
                            "Magma isolated compact UV phase (11x11, stock shader/sampler retained): raw→native L1={}, packed phase→native L1={}, raw→packed L1={}",
                            SodiumMagmaPhaseProbe.l1(base, nativeTexels), SodiumMagmaPhaseProbe.l1(variant, nativeTexels),
                            SodiumMagmaPhaseProbe.l1(base, variant));
                    var authored = authoredWitness.join();
                    LoggerFactory.getLogger("client_side_portals_test").info(
                            "Magma matrix-only discriminator (same native ROI): exact-host-clip→native L1={}, camera-helper→exact-host-clip L1={}",
                            SodiumMagmaPhaseProbe.l1(authored, nativeTexels), SodiumMagmaPhaseProbe.l1(base, authored));
                }
            } finally {
                context.runOnClient(client -> { if (client.gui.hud.isHidden()) client.gui.hud.toggle(); });
            }
            verify(live.join(), detached.join());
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
    }

    private static int[] magmaNeighborhood(com.mojang.blaze3d.platform.NativeImage image, int[] point) {
        var pixels = new int[11 * 11];
        for (int y = -5; y <= 5; y++) for (int x = -5; x <= 5; x++)
            pixels[(y + 5) * 11 + x + 5] = image.getPixel(point[0] + x, point[1] + y);
        return pixels;
    }

    private static int[] samples(com.mojang.blaze3d.platform.NativeImage image, List<int[]> centers) {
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
        return values;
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
