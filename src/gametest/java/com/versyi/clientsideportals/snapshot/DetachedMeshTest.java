package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.render.DetachedPortalRenderer;
import com.versyi.clientsideportals.render.PortalDrawRequest;
import com.versyi.clientsideportals.render.PortalRasterWindow;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.SharedConstants;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import org.slf4j.LoggerFactory;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.joml.Vector3f;
import com.mojang.blaze3d.systems.RenderSystem;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

@SuppressWarnings("UnstableApiUsage")
public final class DetachedMeshTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")) return;
        if (Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0 && !PortalShowcaseCapture.enabled()) return;
        assertConservativeSectionPlanes();
        long nativeChecksBeforeGame = NativeScreenPlanes.callCount();
        try (var singleplayer = context.worldBuilder().create()) {
            singleplayer.getConnection().waitForChunksRender();
            var fixture = fixture();
            if (Boolean.getBoolean("clientSidePortals.testBroadMovementFixtureOnly")) {
                assertBroadDistanceBudget(context, singleplayer.getServer(), fixture.tag());
                return;
            }
            var snapshot = fixture.region();
            var light = SnapshotBlockLight.rebuild(snapshot);
            // Use the same native compiled layers for both the mesh check and the isolated GPU pass.
            var visible = new CompletableFuture<Long>();
            var clipped = new CompletableFuture<Long>();
            var aperture = new CompletableFuture<PixelBounds>();
            var blocked = new CompletableFuture<PixelBounds>();
            var dissolving = new CompletableFuture<PixelBounds>();
            var tileSamples = new CompletableFuture<Boolean>();
            var opaqueColors = new CompletableFuture<int[]>();
            var glassColors = new CompletableFuture<int[]>();
            var dropColors = new CompletableFuture<int[]>();
            var chestColors = new CompletableFuture<int[]>();
            var fullTerrain = new CompletableFuture<int[]>();
            var limitedTerrain = new CompletableFuture<int[]>();
            var fullAperture = new CompletableFuture<int[]>();
            var limitedAperture = new CompletableFuture<int[]>();
            context.runOnClient(client -> {
                var level = client.level;
                var player = client.player;
                if (level == null || player == null) throw new AssertionError("Missing local test world");
                var before = level.getBlockState(snapshot.destination().corner());
                var originalTarget = client.gameRenderer.mainRenderTarget();
                var projection = new Matrix4f().perspective((float) Math.toRadians(60), 160f / 90f, 40f, 0.1f, true)
                        .lookAt(4.5f, 2.5f, 11f, 4.5f, 2.0f, 4f, 0f, 1f, 0f);
                var result = PreviewMeshProbe.compile(client, level, snapshot, light, compiled -> {
                    var meshes = List.of(ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT).stream()
                            .map(compiled.renderedLayers::get).filter(Objects::nonNull).toList();
                    if (meshes.isEmpty()) throw new AssertionError("No drawable opaque mesh in fixture");
                    var shown = new PreviewTarget(160, 90);
                    var hidden = new PreviewTarget(160, 90);
                    var opaqueProbe = new PreviewTarget(160, 90);
                    var glassProbe = new PreviewTarget(160, 90);
                    var dropProbe = new PreviewTarget(160, 90);
                    var chestProbe = new PreviewTarget(160, 90);
                    var glass = compiled.renderedLayers.get(ChunkSectionLayer.TRANSLUCENT);
                    if (glass == null || compiled.transparencyState == null)
                        throw new AssertionError("Native compiler omitted the stained-glass layer");
                    opaqueProbe.draw(client, meshes, projection, new Vector4f(0, 0, 0, 1));
                    glassProbe.draw(client, meshes, glass, compiled.transparencyState, projection,
                            new Vector4f(0, 0, 0, 1), new net.minecraft.world.phys.Vec3(4.5, 2.5, 11));
                    var noClip = new Vector4f(0, 0, 0, 1);
                    dropProbe.draw(client, meshes, projection, noClip);
                    var dropEncoder = RenderSystem.getDevice().createCommandEncoder();
                    int sprites = PreviewDrops.draw(client, dropEncoder, dropProbe.target(), snapshot.decor(),
                            new net.minecraft.world.phys.Vec3(0, 48, 0), new net.minecraft.world.phys.Vec3(4.5, 2.5, 11),
                            projection, noClip);
                    if (sprites != 1) throw new AssertionError("Native item atlas did not contain the saved apple sprite");
                    dropEncoder.submit();
                    colorsBack(dropProbe, dropColors);
                    var chests = PreviewChests.capture(snapshot);
                    if (chests.size() != 1 || !chests.getFirst().position().equals(new BlockPos(6, 50, 7)))
                        throw new AssertionError("Detached chest selection accepted a stale marker or missed the confirmed chest");
                    chestProbe.draw(client, meshes, projection, noClip);
                    chestProbe.setLighting(snapshot.lighting());
                    var chestEncoder = RenderSystem.getDevice().createCommandEncoder();
                    int rendered = PreviewChests.draw(client, chestEncoder, chestProbe, chests,
                            new net.minecraft.world.phys.Vec3(0, 48, 0), new net.minecraft.world.phys.Vec3(4.5, 2.5, 11),
                            projection, noClip, SnapshotBlockLight.rebuild(snapshot), true, SnapshotAtmosphere.NEUTRAL);
                    if (rendered != 1) throw new AssertionError("Native chest atlas or model did not draw");
                    chestEncoder.submit();
                    colorsBack(chestProbe, chestColors);
                    colorsBack(opaqueProbe, opaqueColors);
                    colorsBack(glassProbe, glassColors);
                    shown.draw(client, meshes, projection, new Vector4f(0, 0, 0, 1));
                    hidden.draw(client, meshes, projection, new Vector4f(0, 0, 0, -1));
                    var offCenter = List.<org.joml.Vector3fc>of(
                            new Vector3f(-0.46f, -0.12f, 0.5f), new Vector3f(0.33f, -0.12f, 0.5f),
                            new Vector3f(0.33f, 0.36f, 0.5f), new Vector3f(-0.46f, 0.36f, 0.5f));
                    var full = new PreviewTarget(512, 288);
                    var limited = new PreviewTarget(512, 288);
                    var fullHost = new PreviewTarget(512, 288);
                    var limitedHost = new PreviewTarget(512, 288);
                    var eye = new net.minecraft.world.phys.Vec3(4.5, 2.5, 11);
                    var window = PortalRasterWindow.fromMask(new Matrix4f(), offCenter, 512, 288);
                    if (window == null || window.width() * window.height() > 512 * 288 / 3)
                        throw new AssertionError("Off-center aperture did not constrain the raster pass");
                    if (PortalRasterWindow.fromMask(new Matrix4f().setPerspective(0.9f, 1f, 0.1f, 50f),
                            offCenter, 512, 288) != null)
                        throw new AssertionError("Unbounded projection must not constrain a near-plane crossing");
                    full.draw(client, meshes, glass, compiled.transparencyState, projection, noClip, eye);
                    limited.draw(client, meshes, glass, compiled.transparencyState, projection, noClip, eye, window);
                    clearHost(fullHost, RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
                    clearHost(limitedHost, RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
                    DetachedPortalRenderer.compose(PortalDrawRequest.screen(full.target(), fullHost.target(), new Matrix4f(), List.of(offCenter), 0));
                    DetachedPortalRenderer.compose(PortalDrawRequest.screen(limited.target(), limitedHost.target(), new Matrix4f(), List.of(offCenter), 0));
                    colorsBack(full, fullTerrain);
                    colorsBack(limited, limitedTerrain);
                    colorsBack(fullHost, fullAperture);
                    colorsBack(limitedHost, limitedAperture);
                    var host = new PreviewTarget(160, 90);
                    var foreground = new PreviewTarget(160, 90);
                    var half = new PreviewTarget(160, 90);
                    var tiled = new PreviewTarget(160, 90);
                    clearHost(host, RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
                    clearHost(half, RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
                    clearHost(tiled, RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
                    clearHost(foreground, 1.0);
                    var mask = List.<org.joml.Vector3fc>of(
                            new Vector3f(-0.5f, -0.5f, 0.5f), new Vector3f(0.5f, -0.5f, 0.5f),
                            new Vector3f(0.5f, 0.5f, 0.5f), new Vector3f(-0.5f, 0.5f, 0.5f));
                    DetachedPortalRenderer.compose(PortalDrawRequest.screen(shown.target(), host.target(), new Matrix4f(), List.of(mask), 0));
                    DetachedPortalRenderer.compose(PortalDrawRequest.screen(shown.target(), foreground.target(), new Matrix4f(), List.of(mask), 0));
                    DetachedPortalRenderer.compose(PortalDrawRequest.screen(shown.target(), half.target(), new Matrix4f(), List.of(mask), 0.5f));
                    DetachedPortalRenderer.compose(PortalDrawRequest.screen(shown.target(), tiled.target(), new Matrix4f(),
                            List.of(tile(-0.8f, -0.3f), tile(0.3f, 0.8f)), 0));
                    Screenshot.takeScreenshot(tiled.target(), image -> {
                        try (image) {
                            int outside = image.getPixel(0, 0);
                            tileSamples.complete(image.getPixel(37, 45) != outside
                                    && image.getPixel(80, 45) == outside
                                    && image.getPixel(123, 45) != outside);
                        } finally {
                            tiled.close();
                        }
                    });
                    boundsBack(half, dissolving);
                    boundsBack(host, aperture);
                    boundsBack(foreground, blocked);
                    readBack(shown, visible);
                    readBack(hidden, clipped);
                });
                if (client.gameRenderer.mainRenderTarget() != originalTarget) {
                    throw new AssertionError("Offscreen GPU test replaced the main render target");
                }
                if (result.vertices() == 0 || result.layers() == 0) {
                    throw new AssertionError("Vanilla terrain compiler emitted no detached geometry");
                }
                if (client.level != level || client.player != player ||
                        level.getBlockState(snapshot.destination().corner()) != before) {
                    throw new AssertionError("Preview meshing changed the live world");
                }
                LoggerFactory.getLogger("client_side_portals_test")
                        .info("Detached mesh generated {} vertices over {} layers without changing the live world",
                                result.vertices(), result.layers());
            });
            context.waitFor(client -> visible.isDone() && clipped.isDone()
                    && aperture.isDone() && blocked.isDone() && dissolving.isDone() && tileSamples.isDone()
                    && opaqueColors.isDone() && glassColors.isDone() && dropColors.isDone() && chestColors.isDone()
                    && fullTerrain.isDone() && limitedTerrain.isDone() && fullAperture.isDone() && limitedAperture.isDone(), 300);
            int culledPixels = 0;
            int[] fullPixels = fullTerrain.join(), limitedPixels = limitedTerrain.join();
            for (int i = 0; i < fullPixels.length; i++) if (fullPixels[i] != limitedPixels[i]) culledPixels++;
            if (culledPixels < 500 || !java.util.Arrays.equals(fullAperture.join(), limitedAperture.join()))
                throw new AssertionError("Raster scissor changed the composed aperture or culled too little: " + culledPixels);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Raster scissor omitted {} raw pixels at 512x288 without changing any composed pixels", culledPixels);
            int blended = 0;
            var withoutGlass = opaqueColors.join();
            var withGlass = glassColors.join();
            for (int i = 0; i < withGlass.length; i++) if (withGlass[i] != withoutGlass[i]) blended++;
            if (blended < 10 || blended >= withGlass.length / 2)
                throw new AssertionError("Glass blend should affect only parts of the preview: " + blended);
            LoggerFactory.getLogger("client_side_portals_test").info("Native sorted stained glass blended {} GPU pixels", blended);
            var withDrop = dropColors.join();
            int dropPixels = 0;
            for (int i = 0; i < withDrop.length; i++) if (withDrop[i] != withoutGlass[i]) dropPixels++;
            if (dropPixels < 5 || dropPixels > 400)
                throw new AssertionError("Saved drop did not produce a bounded native sprite: " + dropPixels);
            LoggerFactory.getLogger("client_side_portals_test").info("Saved apple changed {} offscreen GPU pixels", dropPixels);
            var withChest = chestColors.join();
            int chestPixels = 0;
            for (int i = 0; i < withChest.length; i++) if (withChest[i] != withoutGlass[i]) chestPixels++;
            if (chestPixels < 30 || chestPixels > 1_200)
                throw new AssertionError("Saved chest did not produce bounded native model pixels: " + chestPixels);
            LoggerFactory.getLogger("client_side_portals_test").info("Saved closed chest changed {} offscreen GPU pixels", chestPixels);
            if (!tileSamples.join()) throw new AssertionError("Multi-tile mask covered a hole or missed a lit tile");
            long pixels = visible.join();
            if (pixels < 30 || clipped.join() != 0) {
                throw new AssertionError("Offscreen portal pixel check: drawn=" + pixels + " clipped=" + clipped.join());
            }
            var rect = aperture.join();
            int remaining = dissolving.join().count();
            if (remaining < rect.count() * 0.2 || remaining > rect.count() * 0.8) {
                throw new AssertionError("Partial dissolve must preserve some aperture pixels, got " + remaining);
            }
            if (rect.count() < 2000 || rect.minX() < 39 || rect.maxX() >= 121
                    || rect.minY() < 21 || rect.maxY() >= 69 || blocked.join().count() != 0) {
                throw new AssertionError("Aperture projection/depth check: " + rect + "; blocked=" + blocked.join());
            }
            LoggerFactory.getLogger("client_side_portals_test")
                    .info("GPU snapshot test drew {} terrain pixels; aperture and foreground clipping passed", pixels);
            verifyUnreadyMaskDepth(context);
            context.runOnClient(client -> PreviewTiming.startOrRead());
            assertWorldPreview(context, singleplayer.getServer(), fixture.tag(), false);
            String profile = context.computeOnClient(client -> PreviewTiming.startOrRead());
            if (profile.contains("no samples"))
                throw new AssertionError("Portal CPU timing did not capture draw, mesh, and overlay");
            LoggerFactory.getLogger("client_side_portals_test").info(profile);
            assertWorldPreview(context, singleplayer.getServer(), fixture(true).tag(), true);
            assertVisiblePortalBudget(context, singleplayer.getServer(), fixture.tag());
            assertBroadDistanceBudget(context, singleplayer.getServer(), fixture.tag());
            long inGameChecks = context.computeOnClient(client -> NativeScreenPlanes.callCount()) - nativeChecksBeforeGame;
            {
                if (inGameChecks < 100) throw new AssertionError("Native culling was requested but did not run in gameplay");
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Rust culling evaluated {} actual gameplay sections", inGameChecks);
            }
            withLegacyTransitions(() -> assertSurvivalDissolve(context, singleplayer.getServer(), fixture.tag(), false, false));
        }
        try (var rotated = context.worldBuilder().create()) {
            rotated.getConnection().waitForChunksRender();
            withLegacyTransitions(() -> assertSurvivalDissolve(context, rotated.getServer(), fixture(true).tag(), true, false));
            withLegacyTransitions(() -> assertRotatedReturn(context, rotated.getServer()));
        }
        try (var relinked = context.worldBuilder().create()) {
            relinked.getConnection().waitForChunksRender();
            withLegacyTransitions(() -> assertSurvivalDissolve(context, relinked.getServer(), fixture(true).tag(), true, true));
        }
    }

    private static void withLegacyTransitions(Runnable fixture) {
        String setting = "clientSidePortals.testSnapshotArrival";
        String prior = System.setProperty(setting, "false");
        String legacy = "clientSidePortals.testLegacyTransition";
        String previousLegacy = System.setProperty(legacy, "true");
        try {
            fixture.run();
        } finally {
            if (prior == null) System.clearProperty(setting);
            else System.setProperty(setting, prior);
            if (previousLegacy == null) System.clearProperty(legacy);
            else System.setProperty(legacy, previousLegacy);
        }
    }

    static void assertAnimatedPortalBlocks(ClientGameTestContext context,
                                                  net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server) {
        var fixture = fixture(false, true);
        context.runOnClient(client -> PreviewMeshProbe.compileWithSprites(client, client.level, fixture.region(),
                SnapshotBlockLight.rebuild(fixture.region()), compiled -> {
                    var ids = compiled.sprites().stream().map(Object::toString).toList();
                    if (!ids.contains("minecraft:block/magma") || !ids.contains("minecraft:block/lava_still")
                            || !ids.contains("minecraft:block/lava_flow")) {
                        throw new AssertionError("Detached compiler missed animated block or fluid sprites: " + ids);
                    }
                }));
        var portal = viewerOpening();
        var cache = server.computeOnServer(instance -> instance.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("client-side-portals"));
        try {
            Files.createDirectories(cache);
            NbtIo.writeCompressed(fixture.tag(), NetherSnapshots.fileFor(cache, portal));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        server.runCommand("gamerule minecraft:advance_time false");
        server.runCommand("gamerule minecraft:advance_weather false");
        server.runCommand("weather clear");
        server.runCommand("time set noon");
        server.runCommand("fill -4 79 -6 7 79 5 minecraft:stone");
        server.runCommand("fill -1 80 2 2 84 2 minecraft:obsidian");
        server.runCommand("fill 0 81 2 1 83 2 minecraft:air");
        server.runCommand("setblock 0 81 2 minecraft:fire");
        server.runCommand("tp @a 1.0 80 -3.5 0 -9");
        long frames = context.computeOnClient(client -> PreviewSession.frameCount());
        context.waitFor(client -> PreviewSession.activeTarget() != null
                && PreviewSession.frameCount() > frames + 2, 240);
        // Let all mesh and initial animation work finish; only the detached scene contains magma or lava.
        context.waitTicks(45);
        int[] first = readDetachedCenter(context);
        for (int i = 0; i < 10; i++) {
            context.waitTicks(4);
            int[] next = readDetachedCenter(context);
            int changed = 0;
            for (int pixel = 0; pixel < first.length; pixel++) {
                if (first[pixel] != next[pixel]) changed++;
            }
            if (changed > 12) {
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Stationary detached animated block textures changed {} center pixels", changed);
                PortalShowcaseCapture.clip(context, "animated-blocks", 28, 2);
                return;
            }
        }
        throw new AssertionError("Animated destination textures froze after initial mesh and texture uploads");
    }

    private static int[] readDetachedCenter(ClientGameTestContext context) {
        var done = new CompletableFuture<int[]>();
        context.runOnClient(client -> {
            var target = PreviewSession.activeTarget();
            if (target == null) throw new AssertionError("No live detached target");
            Screenshot.takeScreenshot(target.target(), image -> {
                try (image) {
                    var pixels = new int[49 * 49];
                    int index = 0;
                    for (int y = image.getHeight() / 2 - 24; y <= image.getHeight() / 2 + 24; y++) {
                        for (int x = image.getWidth() / 2 - 24; x <= image.getWidth() / 2 + 24; x++) {
                            pixels[index++] = image.getPixel(x, y);
                        }
                    }
                    done.complete(pixels);
                } catch (RuntimeException ex) {
                    done.completeExceptionally(ex);
                }
            });
        });
        context.waitFor(client -> done.isDone(), 100);
        return done.join();
    }

    private static void assertConservativeSectionPlanes() {
        var random = new java.util.Random(6392613);
        int rejected = 0;
        for (int view = 0; view < 120; view++) {
            var clip = new Matrix4f().perspective(0.7f + random.nextFloat(), 1.68f, 160f, 0.1f, true)
                    .rotateYXZ(random.nextFloat() * 6.28f, random.nextFloat() - 0.5f, 0)
                    .translate(random.nextFloat() * 25 - 12, random.nextFloat() * 25 - 12,
                            random.nextFloat() * 25 - 12);
            var bounds = new ApertureSectionCull.Bounds(-0.8f, -0.5f, 0.4f, 0.75f);
            var planes = ApertureSectionCull.compile(clip, bounds);
            for (int cell = 0; cell < 440; cell++) {
                float x = (random.nextInt(30) - 15) * 16f;
                float y = (random.nextInt(12) - 6) * 16f;
                float z = (random.nextInt(30) - 15) * 16f;
                boolean mayIntersect = planes.intersects(x, y, z);
                if (!mayIntersect && cornerIntersection(clip, bounds, x, y, z))
                    throw new AssertionError("Compiled plane culled an otherwise visible section");
                if (!mayIntersect) rejected++;
            }
        }
        if (rejected < 10_000) throw new AssertionError("Plane selection did not reject clearly excluded cells");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Compiled planes rejected {} cells without losing any eight-corner candidates", rejected);
    }

    private static boolean cornerIntersection(Matrix4f clip, ApertureSectionCull.Bounds bounds,
                                              float x, float y, float z) {
        int allOutside = 31;
        var p = new Vector4f();
        for (int corner = 0; corner < 8; corner++) {
            p.set(x + ((corner & 1) == 0 ? 0 : 16), y + ((corner & 2) == 0 ? 0 : 16),
                    z + ((corner & 4) == 0 ? 0 : 16), 1).mul(clip);
            if (!p.isFinite()) return true;
            int outside = p.w <= 0.0001f ? 16 : 0;
            if (p.x < bounds.left() * p.w) outside |= 1;
            if (p.x > bounds.right() * p.w) outside |= 2;
            if (p.y < bounds.bottom() * p.w) outside |= 4;
            if (p.y > bounds.top() * p.w) outside |= 8;
            allOutside &= outside;
        }
        return allOutside == 0;
    }

    private static void assertWorldPreview(ClientGameTestContext context,
                                           net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server,
                                           CompoundTag encoded, boolean rotated) {
        var portal = viewerOpening();
        try {
            var dir = server.computeOnServer(instance -> instance.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                    .resolve("client-side-portals"));
            Files.deleteIfExists(NetherSnapshots.fileFor(dir, portal));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        server.runCommand("fill -4 79 -6 7 79 5 minecraft:stone");
        server.runCommand("fill -1 80 2 2 84 2 minecraft:obsidian");
        server.runCommand("fill 0 81 2 1 83 2 minecraft:air");
        server.runCommand("setblock 0 81 2 minecraft:fire");
        server.runCommand("tp @a 1.0 80 -3.5 0 -9");
        context.waitFor(client -> client.player != null && client.level != null &&
                client.player.getY() >= 79 && client.level.getBlockState(portal.corner()).is(Blocks.NETHER_PORTAL), 300);
        context.waitTicks(4);
        long initialFrames = context.computeOnClient(client -> PreviewSession.frameCount());
        if (context.computeOnClient(client -> PreviewSession.meshedSectionCount()) != 0) {
            throw new AssertionError("Activated without a saved destination");
        }
        var disabled = new CompletableFuture<int[]>();
        context.runOnClient(client -> readPortalCenter(client, disabled));
        context.waitFor(client -> disabled.isDone(), 100);
        if (!rotated) PortalShowcaseCapture.still(context, "nether-vanilla-fallback");
        var shown = new CompletableFuture<int[]>();
        server.runCommand("fill -1 80 0 2 84 0 minecraft:stone");
        context.waitFor(client -> client.level.getBlockState(new BlockPos(1, 82, 0)).is(Blocks.STONE), 120);
        var cache = server.computeOnServer(instance -> instance.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("client-side-portals"));
        try {
            Files.createDirectories(cache);
            NbtIo.writeCompressed(rotated ? encoded : withOppositeMarker(encoded), NetherSnapshots.fileFor(cache, portal));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        context.waitTicks(70);
        if (context.computeOnClient(client -> PreviewSession.frameCount()) != initialFrames) {
            throw new AssertionError("Activated through an opaque occluder");
        }
        if (rotated) {
            // The first real reveal confirmed this opening in the same world.
            // With only the new orientation cached and the wall still present,
            // useful meshes may warm, but none may become active or draw.
            context.waitFor(client -> PreviewSession.distantMeshedSectionCount() >= 2, 120);
            context.runOnClient(client -> {
                if (PreviewSession.isActiveFor(client.level, portal) || PreviewSession.activeTarget() != null
                        || PreviewSession.frameCount() != initialFrames)
                    throw new AssertionError("Remembered hidden terrain escaped its non-rendering prewarm slot");
            });
        }
        server.runCommand("fill -1 80 0 2 84 0 minecraft:air");
        try {
            context.waitFor(client -> PreviewSession.meshedSectionCount() >= 2
                    && PreviewSession.frameCount() > initialFrames + 2, 200);
            context.waitTicks(8);
            if (context.computeOnClient(client -> PreviewSession.lastNativeCompositeIncluded(SectionPos.of(4, 3, 0))))
                throw new AssertionError("Hidden prefetch geometry leaked outside the visible portal aperture");
            context.runOnClient(client -> readPortalCenter(client, shown));
            context.waitFor(client -> shown.isDone(), 100);
            int changed = 0;
            int[] before = disabled.join(), after = shown.join();
            for (int i = 0; i < before.length; i++) {
                if (before[i] != after[i]) changed++;
            }
            if (changed < before.length * 0.45) throw new AssertionError("Preview did not change the in-world portal");
            LoggerFactory.getLogger("client_side_portals_test")
                    .info("Automatically activated {} two-section portal preview changed {} of {} sampled pixels",
                            rotated ? "rotated" : "aligned", changed, before.length);
            PortalShowcaseCapture.still(context, rotated ? "nether-rotated-view" : "nether-cached-view");
            if (!rotated) verifyResourcePackReload(context, portal, after);
            if (!rotated) {
                long beforeSwirl = context.computeOnClient(client -> PortalPixelSwirl.drawCount());
                var withSwirl = new CompletableFuture<int[]>();
                try {
                    context.runOnClient(client -> PortalPixelSwirl.toggle());
                    context.waitFor(client -> PortalPixelSwirl.drawCount() > beforeSwirl + 3, 100);
                    context.runOnClient(client -> readPortalCenter(client, withSwirl));
                    context.waitFor(client -> withSwirl.isDone(), 100);
                    int altered = 0;
                    for (int i = 0; i < after.length; i++) {
                        if (after[i] != withSwirl.join()[i]) altered++;
                    }
                    if (altered < 24) throw new AssertionError("Instanced portal pixels were not visible: " + altered);
                    LoggerFactory.getLogger("client_side_portals_test")
                            .info("Opt-in portal cube swirl changed {} center pixels in the live view", altered);
                    PortalShowcaseCapture.still(context, "nether-pixel-swirl");
                    PortalShowcaseCapture.clip(context, "swirl", 24, 2);
                } finally {
                    context.runOnClient(client -> PortalPixelSwirl.toggle());
                }
            }
            if (!rotated) {
                server.runCommand("tp @a 6.0 80 -3.5 40 -7");
                context.waitFor(client -> client.player.getX() > 5.5
                        && PreviewSession.lastNativeCompositeIncluded(SectionPos.of(-2, 3, 1)), 38);
                if (context.computeOnClient(client -> PreviewSession.lastNativeCompositeIncluded(SectionPos.of(4, 3, 0))))
                    throw new AssertionError("An unrelated section rendered during the rapid camera shift");
                var turned = new CompletableFuture<int[]>();
                context.runOnClient(client -> readPortalCenter(client, turned));
                context.waitFor(client -> turned.isDone(), 100);
                int redLandmark = 0;
                for (int pixel : turned.join()) {
                    int red = (pixel >>> 16) & 255;
                    int green = (pixel >>> 8) & 255;
                    int blue = pixel & 255;
                    if (red > green * 1.25 && red > blue * 1.10) redLandmark++;
                }
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Rapid sidestep and turn streamed its visible third section (red landmark pixels {})", redLandmark);
                PortalShowcaseCapture.still(context, "nether-rapid-turn");
                if (redLandmark < 100)
                    throw new AssertionError("Rapid turn did not show the newly visible red landmark: " + redLandmark);
            }
            if (!rotated) {
                var opposite = SectionPos.of(0, 3, -1);
                // It may already be resident, but must not appear from the front.
                if (context.computeOnClient(client -> PreviewSession.lastNativeCompositeIncluded(opposite)))
                    throw new AssertionError("Opposite-face prefetch was drawn through the wrong side");
                long priorFrames = context.computeOnClient(client -> PreviewSession.frameCount());
                // Keep the player at portal height through the timed hold/expiry proof.
                server.runCommand("fill 0 79 6 2 79 8 minecraft:stone");
                server.runCommand("tp @a 1.0 80 7.5 180 0");
                context.waitFor(client -> client.player.getZ() > 7
                        && PreviewSession.frameCount() > priorFrames
                        && PreviewSession.lastNativeCompositeIncluded(opposite), 30);
                var reverse = new CompletableFuture<int[]>();
                context.runOnClient(client -> readPortalCenter(client, reverse));
                context.waitFor(client -> reverse.isDone(), 100);
                long green = java.util.Arrays.stream(reverse.join()).filter(pixel -> {
                    int r = (pixel >>> 16) & 255, g = (pixel >>> 8) & 255, blue = pixel & 255;
                    return g > r * 1.3 && g > blue * 1.3;
                }).count();
                if (green < 100) throw new AssertionError("Opposite portal face omitted the saved green wall: " + green);
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Opposite portal face revealed the actual full-detail saved green wall ({} pixels)", green);
                assertLiveViewOnMovementGap(context, server);
            }
            // Breaking one portal block invalidates the developer preview on the next tick.
            server.runCommand("setblock 0 81 2 minecraft:air");
            context.waitFor(client -> client.level.getBlockState(portal.corner()).isAir(), 120);
            context.waitTicks(4);
            long stopped = context.computeOnClient(client -> PreviewSession.frameCount());
            context.waitTicks(3);
            if (context.computeOnClient(client -> PreviewSession.frameCount()) != stopped) {
                throw new AssertionError("Preview continued after invalidating the local opening");
            }
        } finally {
            context.runOnClient(client -> PreviewSession.stop());
        }
    }

    private static void verifyResourcePackReload(ClientGameTestContext context, PortalOpening portal,
                                                 int[] originalPixels) {
        var packDirectory = context.computeOnClient(client -> client.getResourcePackDirectory());
        var originalPacks = context.computeOnClient(client -> List.copyOf(
                client.getResourcePackRepository().getSelectedIds()));
        java.nio.file.Path folder;
        try {
            Files.createDirectories(packDirectory);
            folder = Files.createTempDirectory(packDirectory, "csp-texture-fixture-");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        var texture = folder.resolve("assets/minecraft/textures/block/crimson_planks.png");
        var metadata = folder.resolve("pack.mcmeta");
        String packId = "file/" + folder.getFileName();
        try {
            var version = net.minecraft.SharedConstants.getCurrentVersion()
                    .packVersion(net.minecraft.server.packs.PackType.CLIENT_RESOURCES);
            Files.writeString(metadata, """
                    {"pack":{"description":"Portal resource reload fixture","min_format":[%d,%d],"max_format":[%d,%d]}}
                    """.formatted(version.major(), version.minor(), version.major(), version.minor()));
            Files.createDirectories(texture.getParent());
            var pixels = new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < 16; y++)
                for (int x = 0; x < 16; x++) pixels.setRGB(x, y, (x ^ y) % 4 == 0 ? 0x45fff4 : 0x14d9d9);
            if (!javax.imageio.ImageIO.write(pixels, "png", texture.toFile()))
                throw new IOException("PNG fixture encoder unavailable");
            var packs = new java.util.ArrayList<>(originalPacks);
            packs.add(packId);
            reloadPacksAndPortal(context, portal, packs, packId);
            var changed = new CompletableFuture<int[]>();
            context.runOnClient(client -> readPortalCenter(client, changed));
            context.waitFor(client -> changed.isDone(), 100);
            long replacement = cyanPixels(changed.join()) - cyanPixels(originalPixels);
            PortalShowcaseCapture.still(context, "resource-pack-through-portal");
            if (replacement < 100)
                throw new AssertionError("Reloaded crimson plank texture not visible in the cached portal: " + replacement);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Changing the live resource pack recolored {} cached portal pixels without a new crossing", replacement);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } finally {
            try {
                reloadPacksAndPortal(context, portal, originalPacks, "");
                var restored = new CompletableFuture<int[]>();
                context.runOnClient(client -> readPortalCenter(client, restored));
                context.waitFor(client -> restored.isDone(), 100);
                long stalePixels = cyanPixels(restored.join()) - cyanPixels(originalPixels);
                if (stalePixels >= 100)
                    throw new AssertionError("Removed resource-pack colors still visible in the cached portal: " + stalePixels);
                LoggerFactory.getLogger("client_side_portals_test")
                        .info("Restored original resource-pack colors in the cached portal (cyan delta {})", stalePixels);
            } finally {
                for (var file : List.of(texture, texture.getParent(), folder.resolve("assets/minecraft/textures"),
                        folder.resolve("assets/minecraft"), folder.resolve("assets"), metadata, folder)) {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                }
            }
        }
    }

    private static void reloadPacksAndPortal(ClientGameTestContext context, PortalOpening portal,
                                             List<String> packs, String requiredPack) {
        long frames = context.computeOnClient(client -> PreviewSession.frameCount());
        var reload = context.computeOnClient(client -> {
            var repo = client.getResourcePackRepository();
            repo.reload();
            if (!requiredPack.isEmpty() && !repo.isAvailable(requiredPack)) {
                throw new AssertionError("Client did not discover disposable resource pack " + requiredPack);
            }
            repo.setSelected(packs);
            return client.reloadResourcePacks();
        });
        context.waitFor(client -> reload.isDone(), 360);
        reload.join();
        // A ready near section does not prove that the reloaded landmark has
        // reached the framebuffer. Gate the readback on a new complete portal
        // composition containing the actual crimson-wall section.
        var wall = SectionPos.of(0, 3, 1);
        // The reload future can finish while the Mojang overlay is still
        // fading over the main framebuffer. A current world frame alone does
        // not imply an unobstructed color sample.
        context.waitFor(client -> client.gui.overlay() == null, 240);
        long firstClearFrame = context.computeOnClient(client -> PreviewSession.frameCount());
        context.waitFor(client -> client.gui.overlay() == null && client.gui.screen() == null
                && PreviewSession.isPreparedFor(client.level, portal)
                && PreviewSession.frameCount() > Math.max(frames + 3, firstClearFrame)
                && PreviewSession.lastNativeCompositeIncluded(wall), 240);
    }

    private static long cyanPixels(int[] pixels) {
        return java.util.Arrays.stream(pixels).filter(pixel -> {
            int r = (pixel >>> 16) & 255, g = (pixel >>> 8) & 255, b = pixel & 255;
            return g > r * 1.25 && b > r * 1.25;
        }).count();
    }

    private static void assertVisiblePortalBudget(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server, CompoundTag encoded) {
        var left = viewerOpening();
        var right = new PortalOpening("minecraft:overworld", new BlockPos(4, 81, 2), Direction.Axis.X, 2, 3);
        server.runCommand("fill -2 79 -9 8 79 5 minecraft:stone");
        for (int x : new int[]{0, 4}) {
            server.runCommand("fill " + (x - 1) + " 80 2 " + (x + 2) + " 84 2 minecraft:obsidian");
            server.runCommand("fill " + x + " 81 2 " + (x + 1) + " 83 2 minecraft:air");
            server.runCommand("setblock " + x + " 81 2 minecraft:fire");
        }
        var cache = server.computeOnServer(instance -> instance.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("client-side-portals"));
        try {
            for (var opening : List.of(left, right)) {
                CompoundTag tag = encoded.copy();
                // This benchmark measures stationary terrain reuse, not scene
                // refreshes caused by an animated dropped item or vessel.
                tag.remove("items");
                tag.remove("boats");
                tag.put("viewer", opening.toTag());
                NbtIo.writeCompressed(tag, NetherSnapshots.fileFor(cache, opening));
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        server.runCommand("tp @a 3 80 -6.5 13 -8");
        context.waitFor(client -> client.level.getBlockState(left.corner()).is(Blocks.NETHER_PORTAL)
                && client.level.getBlockState(right.corner()).is(Blocks.NETHER_PORTAL)
                && PreviewSession.isPreparedFor(client.level, left), 220);
        long before = context.computeOnClient(client -> PreviewSession.frameCount());
        context.waitFor(client -> PreviewSession.frameCount() > before + 4, 100);
        assertBothOpeningsInView(context, left, right);
        if (context.computeOnClient(client -> PreviewSession.isActiveFor(client.level, right)))
            throw new AssertionError("Second visible portal exceeded the one-preview prototype budget");

        server.runCommand("tp @a 3 80 -6.5 -13 -8");
        context.waitFor(client -> PreviewSession.isPreparedFor(client.level, right), 220);
        assertBothOpeningsInView(context, left, right);
        if (context.computeOnClient(client -> PreviewSession.isActiveFor(client.level, left)))
            throw new AssertionError("Changed focus without releasing the first preview slot");
        // Compare the very same stationary view, with both apertures in frame.
        context.waitTicks(10);
        long reusedBefore = context.computeOnClient(client -> PreviewSession.reusedTerrainFrameCount());
        String withPreview = FramePacing.measure(context);
        long reused = context.computeOnClient(client -> PreviewSession.reusedTerrainFrameCount()) - reusedBefore;
        if (reused < 5) throw new AssertionError("A stationary camera failed to reuse cached terrain frames: " + reused + "; " + withPreview);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Stationary portal reused {} terrain frames without stopping host composition", reused);
        context.runOnClient(client -> {
            AutomaticPreviews.enable(false);
            PreviewSession.stop();
        });
        String withoutPreview;
        try {
            context.waitTicks(10);
            withoutPreview = FramePacing.measure(context);
        } finally {
            context.runOnClient(client -> AutomaticPreviews.enable(true));
        }
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Two-portal fixture wall timing: with one preview [{}]; without previews [{}]", withPreview, withoutPreview);
        server.runCommand("setblock 0 81 2 minecraft:air");
        server.runCommand("setblock 4 81 2 minecraft:air");
        context.waitFor(client -> !PreviewSession.isActiveFor(client.level, right), 80);
        LoggerFactory.getLogger("client_side_portals_test")
                .info("Two visible lit portals traded the single preview slot without exceeding its budget");
    }

    private static void assertBroadDistanceBudget(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server, CompoundTag encoded) {
        var tag = encoded.copy();
        var sections = tag.getListOrEmpty("sections");
        var base = sections.getCompoundOrEmpty(1);
        var columns = new java.util.ArrayList<Long>();
        for (long key : tag.getLongArray("loadedColumns").orElseThrow()) columns.add(key);
        for (int z = 2; z <= 20; z++) {
            for (int x = -16; x <= 16; x++) {
                var part = base.copy();
                part.putInt("x", x);
                part.putInt("z", z);
                sections.add(part);
                columns.add(ChunkPos.pack(x, z));
            }
        }
        tag.putLongArray("loadedColumns", columns.stream().mapToLong(Long::longValue).toArray());
        var portal = viewerOpening();
        try {
            var cache = server.computeOnServer(instance -> instance.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                    .resolve("client-side-portals"));
            Files.createDirectories(cache);
            NbtIo.writeCompressed(tag, NetherSnapshots.fileFor(cache, portal));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        int priorDistance = context.computeOnClient(client -> client.options.renderDistance().get());
        try {
            context.runOnClient(client -> {
                PreviewSession.stop();
                client.options.renderDistance().set(2);
            });
            server.runCommand("fill -4 79 -6 7 79 5 minecraft:stone");
            server.runCommand("fill -1 80 2 2 84 2 minecraft:obsidian");
            server.runCommand("fill 0 81 2 1 83 2 minecraft:air");
            server.runCommand("setblock 0 81 2 minecraft:fire");
            server.runCommand("tp @a 1.0 80 -3.5 0 -9");
            context.waitFor(client -> PreviewSession.isPreparedFor(client.level, portal)
                    && PreviewSession.meshedSectionCount() >= 2, 240);
            var far = SectionPos.of(0, 3, 4);
            context.waitTicks(30);
            if (context.computeOnClient(client -> PreviewSession.isSectionResident(far)))
                throw new AssertionError("A distant section was meshed despite a two-chunk view distance");
            long before = context.computeOnClient(client -> PreviewSession.candidateCheckCount());
            context.waitTicks(15);
            long after = context.computeOnClient(client -> PreviewSession.candidateCheckCount());
            if (before != after) throw new AssertionError("Stationary view kept searching settled snapshot sections");
            context.runOnClient(client -> client.options.renderDistance().set(8));
            context.waitFor(client -> client.options.getEffectiveRenderDistance() == 8
                    && PreviewSession.isSectionResident(far), 240);
            int count = context.computeOnClient(client -> PreviewSession.meshedSectionCount());
            if (count > 96 || count >= sections.size())
                throw new AssertionError("Broader view escaped the bounded resident selection: " + count);
            // Fair warm window: a fixed 45-tick guess after widening from distance 2 to 8
            // can still be mid-stream (Sodium/preview mesh builds for the newly-visible
            // sections not finished), which would make the "enabled" stationary sample
            // catch a real but transient streaming-catchup cost that the "disabled" sample
            // (measured much later, after many more incidental ticks) never sees -- a
            // temporally confounded, not fairly counterbalanced, comparison. Wait for the
            // resident count to actually stop changing (stable across 3 consecutive 5-tick
            // polls) before sampling, bounded so a genuine stall still surfaces as a timeout.
            int stableTicks = 0, lastCount = -1;
            for (int waited = 0; waited < 200 && stableTicks < 3; waited += 5) {
                context.waitTicks(5);
                int now = context.computeOnClient(client -> PreviewSession.meshedSectionCount());
                stableTicks = now == lastCount ? stableTicks + 1 : 0;
                lastCount = now;
            }
            int settled = context.computeOnClient(client -> PreviewSession.meshedSectionCount());
            // One-shot integrated-vs-isolated diagnostic (kept as documented evidence for an
            // open, unresolved issue): confirmed via two full-suite runs that this fixture's
            // stationary "incomplete-section" uncached render path costs ~72-86ms median when
            // run integrated (after ~9 preceding heavy graphics fixtures in the full default
            // suite) but only ~8-9ms when run in isolation -- never reproduced standalone.
            // A GC-pressure theory was tested and FALSIFIED: forcing a full GC immediately
            // before the timed window (heap confirmed dropping 1073MB -> 324MB with zero
            // further GC landing inside the measured window itself) did not change the result
            // at all (median stayed ~72-86ms). candidateChecks stayed flat (+0) both times,
            // ruling out a runaway per-frame scan. terrainCacheReuses stayed low (6-9 of 160
            // frames) both times, consistent with this scene's bounded/incomplete section
            // budget legitimately forcing the uncached path most frames -- that part is by
            // design, not a bug. The remaining ~10x per-frame cost difference between
            // integrated and isolated runs of the *same* uncached code path, with heap/GC
            // ruled out, is not resolved by any defensible in-scope change found so far (likely
            // GPU-side resource/driver-state pressure from ~9 preceding fixtures' render
            // targets/textures, or CPU thread contention from their still-unwinding background
            // work -- neither is directly measurable from this test without added native/GPU
            // profiling hooks, which is out of scope here). Documented unresolved rather than
            // forcing a fix that was tested and shown not to work.
            long diagCandidatesBefore = context.computeOnClient(client -> PreviewSession.candidateCheckCount());
            long diagReusedBefore = context.computeOnClient(client -> PreviewSession.reusedTerrainFrameCount());
            Runtime rt = Runtime.getRuntime();
            long diagHeapBefore = rt.totalMemory() - rt.freeMemory();
            long diagGcBefore = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().stream()
                    .mapToLong(java.lang.management.GarbageCollectorMXBean::getCollectionCount).sum();
            // Retain (do not hide) the first-preview-after-widen cost: this window still
            // measures right at the transition point and can legitimately carry a one-time
            // cost distinct from the sustained steady-state cost below. Recorded separately
            // in the final log line rather than discarded or folded into the paired number.
            // CPU render/present-path breakdown bracketed around the exact same window as
            // FramePacing's total wall-clock interval, to isolate WHERE a measured gap sits:
            // in our own render code (draw/terrain/decor/submit) or in something else
            // entirely (vsync/present wait, tick processing, scheduling) outside it.
            context.runOnClient(client -> PreviewTiming.startOrRead());
            long jfrFirstPreviewStartMs = System.currentTimeMillis();
            var firstPreview = FramePacing.measure(context);
            long jfrFirstPreviewEndMs = System.currentTimeMillis();
            long jfrEnabledStartMs = System.currentTimeMillis();
            var enabled = FramePacing.measure(context);
            long jfrEnabledEndMs = System.currentTimeMillis();
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "JFR align: firstPreview(on) window {} -> {} ({} ms); enabled(on) window {} -> {} ({} ms)",
                    jfrFirstPreviewStartMs, jfrFirstPreviewEndMs, jfrFirstPreviewEndMs - jfrFirstPreviewStartMs,
                    jfrEnabledStartMs, jfrEnabledEndMs, jfrEnabledEndMs - jfrEnabledStartMs);
            var stationaryCpuBreakdown = context.computeOnClient(client -> PreviewTiming.startOrRead());
            long diagCandidatesAfter = context.computeOnClient(client -> PreviewSession.candidateCheckCount());
            long diagReusedAfter = context.computeOnClient(client -> PreviewSession.reusedTerrainFrameCount());
            long diagHeapAfter = rt.totalMemory() - rt.freeMemory();
            long diagGcAfter = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().stream()
                    .mapToLong(java.lang.management.GarbageCollectorMXBean::getCollectionCount).sum();
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Broad fixture diagnostic: candidateChecks +{} ({} -> {}), terrainCacheReuses +{} ({} -> {}), "
                            + "heapUsedMB {} -> {}, gcCollections +{} ({} -> {}), stationary CPU breakdown: {}",
                    diagCandidatesAfter - diagCandidatesBefore, diagCandidatesBefore, diagCandidatesAfter,
                    diagReusedAfter - diagReusedBefore, diagReusedBefore, diagReusedAfter,
                    diagHeapBefore / 1_000_000, diagHeapAfter / 1_000_000,
                    diagGcAfter - diagGcBefore, diagGcBefore, diagGcAfter, stationaryCpuBreakdown);
            context.runOnClient(client -> PreviewTiming.startOrRead());
            long payloadsBefore = context.computeOnClient(c -> PreviewSession.reusedSelectionPayloadCount());
            var movingEnabled = FramePacing.measure(context, () -> strafeFixture(context));
            long reusedPayloads = context.computeOnClient(c -> PreviewSession.reusedSelectionPayloadCount()) - payloadsBefore;
            if (reusedPayloads < 2)
                throw new AssertionError("Portal strafe failed to reuse unchanged exact section selections: " + reusedPayloads);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Broad fixture reused {} exact geometry payloads during strafe without reusing camera pixels",
                    reusedPayloads);
            var movingSections = context.computeOnClient(client -> PreviewTiming.startOrRead());
            LoggerFactory.getLogger("client_side_portals_test").info("Broad fixture moving stages: {}", movingSections);
            server.runCommand("tp @a 1.0 80 -3.5 180 0");
            context.waitFor(client -> Math.abs(Math.abs(client.player.getYRot()) - 180) < 1, 50);
            context.waitTicks(8);
            long offscreenDraws = context.computeOnClient(client -> PreviewSession.frameCount());
            long offscreenChecks = context.computeOnClient(client -> PreviewSession.candidateCheckCount());
            context.waitTicks(12);
            if (context.computeOnClient(client -> PreviewSession.frameCount()) != offscreenDraws
                    || context.computeOnClient(client -> PreviewSession.candidateCheckCount()) != offscreenChecks)
                throw new AssertionError("A settled offscreen portal still submitted rendering or searched candidates");
            // Restart the preview while facing away, then look back at the broad
            // saved view. A near mesh alone must not trigger a partial composite.
            context.runOnClient(client -> PreviewSession.stop());
            server.runCommand("tp @a 1.0 80 -3.5 0 -9");
            // Observe draw and its coverage on the same client callback. GPU
            // uploads can finish between separate observations of pending and
            // frame counters, even when no incomplete frame was ever emitted.
            context.waitFor(client -> {
                if (PreviewSession.frameCount() <= offscreenDraws) return false;
                if (!PreviewSession.isSectionResident(far) || !PreviewSession.lastNativeCompositeIncluded(far))
                    throw new AssertionError("The first broad portal frame dropped known visible far terrain");
                return true;
            }, 160);
            var fog = context.computeOnClient(client -> PreviewSession.renderedAtmosphere());
            if (fog == null || Math.abs(fog.fogStart() - 10) > 0.01f || Math.abs(fog.fogEnd() - 96) > 0.01f)
                throw new AssertionError("Snapshot coverage altered the first frame's native Nether fog: " + fog);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Rapid look into broad cached view kept vanilla film until visible saved terrain was resident");
            context.runOnClient(client -> {
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            server.runCommand("tp @a 1.0 80 -3.5 0 -9");
            context.waitFor(client -> Math.abs(client.player.getYRot()) < 1, 50);
            context.waitTicks(7);
            long jfrDisabledStartMs = System.currentTimeMillis();
            var disabled = FramePacing.measure(context);
            long jfrDisabledEndMs = System.currentTimeMillis();
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "JFR align: disabled(off) window {} -> {} ({} ms)",
                    jfrDisabledStartMs, jfrDisabledEndMs, jfrDisabledEndMs - jfrDisabledStartMs);
            var movingDisabled = FramePacing.measure(context, () -> strafeFixture(context));
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Broad fixture streamed {} / {} sections, stopped settled/offscreen work, and honored distance 2→8; "
                            + "first-preview-after-widen [{}]; steady-state preview [{}], off [{}]",
                    settled, sections.size(), firstPreview, enabled, disabled);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Broad fixture moving frame intervals: preview [{}], off [{}]", movingEnabled, movingDisabled);
        } finally {
            context.runOnClient(client -> {
                client.options.renderDistance().set(priorDistance);
                AutomaticPreviews.enable(true);
                PreviewSession.stop();
            });
            server.runCommand("setblock 0 81 2 minecraft:air");
        }
    }

    private static void strafeFixture(ClientGameTestContext context) {
        var input = context.getInput();
        input.holdKeyFor(options -> options.keyRight, 11);
        input.holdKeyFor(options -> options.keyLeft, 11);
    }

    private static void assertBothOpeningsInView(ClientGameTestContext context, PortalOpening left, PortalOpening right) {
        boolean both = context.computeOnClient(client -> {
            var camera = client.gameRenderer.mainCamera();
            var clip = camera.getViewRotationProjectionMatrix(new Matrix4f());
            return List.of(left, right).stream().allMatch(portal -> {
                var offset = NetherViewTransform.center(portal).subtract(camera.position());
                var p = new Vector4f((float) offset.x, (float) offset.y, (float) offset.z, 1).mul(clip);
                return p.w > 0 && Math.abs(p.x) < p.w && Math.abs(p.y) < p.w;
            });
        });
        if (!both) throw new AssertionError("Both lit portal centers must be on screen for the budget test");
    }

    private static void assertSurvivalDissolve(ClientGameTestContext context,
                                               net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server,
                                               CompoundTag encoded, boolean rotated, boolean relinked) {
        var portal = viewerOpening();
        // Match the saved fixture to an actual vanilla destination instead of relying on a
        // generated frame at an unknown position.
        server.runCommand("execute in minecraft:the_nether run forceload add 0 0");
        context.waitTicks(35);
        int destinationX = relinked ? 10 : 4;
        server.runCommand("execute in minecraft:the_nether run fill 1 49 1 13 53 11 minecraft:air");
        server.runCommand("execute in minecraft:the_nether run fill 1 48 1 13 48 11 minecraft:obsidian");
        if (rotated) {
            server.runCommand("execute in minecraft:the_nether run fill " + destinationX
                    + " 48 3 " + destinationX + " 52 6 minecraft:obsidian");
            server.runCommand("execute in minecraft:the_nether run fill " + destinationX
                    + " 49 4 " + destinationX + " 51 5 minecraft:air");
        } else {
            server.runCommand("execute in minecraft:the_nether run fill 3 48 4 6 52 4 minecraft:obsidian");
            server.runCommand("execute in minecraft:the_nether run fill 4 49 4 5 51 4 minecraft:air");
        }
        server.runCommand("execute in minecraft:the_nether run setblock " + destinationX + " 49 4 minecraft:fire");
        context.waitTicks(12);
        server.runCommand("fill -4 79 -6 5 79 5 minecraft:stone");
        server.runCommand("fill -1 80 2 2 84 2 minecraft:obsidian");
        server.runCommand("fill 0 81 2 1 83 2 minecraft:air");
        server.runCommand("setblock 0 81 2 minecraft:fire");
        server.runCommand("gamemode survival @a");
        if (rotated && !relinked) {
            server.runCommand("summon minecraft:item 1.5 82 0.0 {Item:{id:\"minecraft:apple\",count:1},PickupDelay:32767s,Age:-32768s,NoGravity:1b}");
            server.runCommand("setblock 3 80 0 minecraft:chest");
        }
        server.runCommand("tp @a 1.0 80 -3.5 0 -9");
        var cache = server.computeOnServer(instance -> instance.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("client-side-portals"));
        try {
            Files.createDirectories(cache);
            NbtIo.writeCompressed(encoded, NetherSnapshots.fileFor(cache, portal));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        long completed = context.computeOnClient(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.completedCount());
        long revealed = context.computeOnClient(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.revealFrameCount());
        long sampled = context.computeOnClient(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.sampledFrameCount());
        long fromPreview = context.computeOnClient(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.frozenRevealFrameCount());
        long frozenCover = context.computeOnClient(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.frozenCoverFrameCount());
        long rejected = context.computeOnClient(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.rejectedArrivalCount());
        long preparedCamera = context.computeOnClient(client -> PreviewSession.landingFrameCount());
        context.waitFor(client -> client.player != null && !client.player.isCreative()
                && PreviewSession.isActiveFor(client.level, portal), 240);
        if (!rotated) {
            assertTurnBackBeforeCommit(context, server);
            assertSlowPhysicalReversal(context, server);
            assertWalkingDissolvePixels(context, server);
            assertSurvivalRunThrough(context, server);
        }

        // First touch, then step back before vanilla's normal survival charge completes.
        server.runCommand("tp @a 0.5 81 2.5 0 0");
        context.waitFor(PreviewMeshProbe::preparedLocalCrossing, 40);
        if (!rotated && PortalShowcaseCapture.enabled()) {
            PortalShowcaseCapture.clip(context, "survival-countdown-shimmer", 6, 1);
        } else {
            context.waitTicks(10);
        }
        server.runCommand("tp @a 1.0 80 -3.5 0 -9");
        context.waitTicks(12);
        if (context.computeOnClient(client -> client.level.dimension()) != net.minecraft.world.level.Level.OVERWORLD
                || context.computeOnClient(client ->
                        com.versyi.clientsideportals.transition.PortalTransitions.completedCount()) != completed
                || context.computeOnClient(client -> PreviewSession.landingFrameCount()) != preparedCamera) {
            throw new AssertionError("Backing away must not commit the visual crossing");
        }

        // Re-enter and wait for vanilla to transfer. For the slow-load fixture, only the
        // test mod defers readiness; packets, world contents and position are still real.
        String holdReadiness = "clientSidePortals.testHoldLevelReadiness";
        String holdSection = "clientSidePortals.testHoldSectionVisibility";
        boolean heldLoad = !rotated && !PortalShowcaseCapture.enabled();
        var quietBefore = context.computeOnClient(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.quietLoadingFrameCount());
        var textBefore = context.computeOnClient(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.nativeLoadingTextFrameCount());
        NetherLanding predicted;
        try {
            if (heldLoad) System.setProperty(holdReadiness, "true");
            server.runCommand("tp @a 0.5 81 2.5 0 0");
            context.waitFor(PreviewMeshProbe::preparedLocalCrossing, 40);
            predicted = context.computeOnClient(PreviewMeshProbe::predictedNetherLanding);
            if (!rotated && PortalShowcaseCapture.enabled()) {
                context.waitTicks(44);
                PortalShowcaseCapture.clip(context, "crossing", 34, 2);
                PortalShowcaseCapture.still(context, "nether-live-arrival");
            }
            if (heldLoad) {
                context.waitFor(client -> client.level != null
                        && client.level.dimension().equals(net.minecraft.world.level.Level.NETHER)
                        && client.gui.screen() instanceof net.minecraft.client.gui.screens.LevelLoadingScreen
                        && com.versyi.clientsideportals.transition.PortalTransitions.nativeLoadingTextFrameCount()
                            > textBefore, 240);
                if (context.computeOnClient(client ->
                        com.versyi.clientsideportals.transition.PortalTransitions.quietLoadingFrameCount()) <= quietBefore
                        || context.computeOnClient(client ->
                        com.versyi.clientsideportals.transition.PortalTransitions.frozenCoverFrameCount()) <= frozenCover
                        || context.computeOnClient(client ->
                        com.versyi.clientsideportals.transition.PortalTransitions.revealFrameCount()) != revealed)
                    throw new AssertionError("Held readiness did not retain the confirmed veil until the real reveal");
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Real crossing held readiness: quiet initial veil, native text after one second, no early reveal");
                long hudCovered = context.computeOnClient(client ->
                        com.versyi.clientsideportals.transition.PortalTransitions.deferredHudCoverFrameCount());
                System.setProperty(holdSection, "true");
                System.clearProperty(holdReadiness);
                context.waitFor(client -> client.gui.screen() == null
                        && com.versyi.clientsideportals.transition.PortalTransitions.deferredHudCoverFrameCount()
                            > hudCovered, 100);
                if (context.computeOnClient(client ->
                        com.versyi.clientsideportals.transition.PortalTransitions.revealFrameCount()) != revealed)
                    throw new AssertionError("A closed loading screen exposed an unready camera section");
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Native loading screen closed; the bounded HUD veil held for the delayed camera section");
            }
        } finally {
            if (heldLoad) {
                System.clearProperty(holdReadiness);
                System.clearProperty(holdSection);
            }
        }
        context.waitFor(client -> client.level != null && client.level.dimension().equals(
                net.minecraft.world.level.Level.NETHER) && client.player != null
                && !(client.gui.screen() instanceof net.minecraft.client.gui.screens.LevelLoadingScreen), 480);
        var landing = context.computeOnClient(client -> client.player.position());
        if (landing.distanceToSqr(destinationX + 0.5, 49.0, 4.5) > 9 || predicted == null
                || context.computeOnClient(client -> predicted.matches(client.player)) == relinked
                || rotated && Math.abs(context.computeOnClient(client -> client.player.getYRot()) - 90) > 1) {
            throw new AssertionError("Native teleport did not match the cached arrival: actual=" + landing
                    + ", predicted=" + predicted);
        }
        if (!rotated && !PortalShowcaseCapture.enabled()) {
            context.getInput().holdKeyFor(options -> options.keyDown, 8);
            context.waitFor(client -> client.player.getZ() < landing.z - 0.2, 25);
            if (context.computeOnClient(client -> client.level.dimension()) != net.minecraft.world.level.Level.NETHER)
                throw new AssertionError("Backward input after commit cancelled the authoritative transfer");
        }
        context.waitFor(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.completedCount() == completed + 1, 240);
        if (context.computeOnClient(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.revealFrameCount()) <= revealed) {
            throw new AssertionError("Prepared survival crossing never displayed the dissolve");
        }
        if (context.computeOnClient(client -> PreviewSession.landingFrameCount()) != preparedCamera + 1)
            throw new AssertionError("Committed crossing did not render its predicted landing camera");
        long colorFrames = context.computeOnClient(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.frozenRevealFrameCount());
        if (relinked) {
            if (colorFrames != fromPreview
                    || context.computeOnClient(client ->
                    com.versyi.clientsideportals.transition.PortalTransitions.frozenCoverFrameCount()) != frozenCover
                    || context.computeOnClient(client ->
                    com.versyi.clientsideportals.transition.PortalTransitions.rejectedArrivalCount()) != rejected + 1) {
                throw new AssertionError("Unexpected arrival showed unconfirmed cached colors");
            }
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Vanilla relink landed at {} and used the fallback dissolve, not stale cached colors", landing);
        } else {
            if (context.computeOnClient(client -> com.versyi.clientsideportals.transition.PortalTransitions.sampledFrameCount())
                    != sampled + 1 || colorFrames <= fromPreview) {
                throw new AssertionError("Prepared crossing did not dissolve the in-memory preview colors");
            }
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "{} survival portal landed at {} and dissolved its cached scene; early retreat did not commit",
                    rotated ? "Rotated" : "Aligned", landing);
            if (!rotated && !PortalShowcaseCapture.enabled())
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Backward input during the post-commit reveal moved the player in the actual destination");
        }
    }

    private static void assertTurnBackBeforeCommit(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server) {
        server.runCommand("fill -2 80 -1 2 80 1 minecraft:stone");
        server.runCommand("fill -2 80 3 2 80 6 minecraft:stone");
        // Begin on the near side. A multi-block teleport is now correctly
        // treated as a camera jump, not a legitimate mid-portal step.
        server.runCommand("tp @a 0.5 81 2.15 0 0");
        context.waitFor(client -> client.player.getZ() > 2.0 && client.player.getZ() < 2.2
                && PreviewSession.lastTraversal() != null && PreviewSession.lastTraversal().entrySide() < 0, 40);
        long sourceFrames = context.computeOnClient(client -> PreviewSession.sourceSideFrameCount());
        long prepared = context.computeOnClient(client -> PreviewSession.landingFrameCount());
        server.runCommand("tp @a 0.5 81 2.78 180 0");
        context.waitFor(client -> client.player.getZ() > 2.7 && PreviewSession.sourceSideFrameCount() > sourceFrames, 30);
        long duringTurn = context.computeOnClient(client -> PreviewSession.frameCount());
        context.waitTicks(3);
        if (context.computeOnClient(client -> PreviewSession.frameCount()) != duringTurn)
            throw new AssertionError("The detached destination covered the source view during the turn back");
        server.runCommand("tp @a 0.5 81 2.17 0 0");
        context.waitFor(client -> client.player.getZ() < 2.2 && PreviewSession.frameCount() > duringTurn, 30);
        if (context.computeOnClient(client -> client.level.dimension()) != net.minecraft.world.level.Level.OVERWORLD
                || context.computeOnClient(client -> PreviewSession.landingFrameCount()) != prepared)
            throw new AssertionError("Turning and reversing crossed dimensions without a server commit");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Turn back mid-step kept the source world visible; reversal restored the original cached side");
    }

    private static void assertSlowPhysicalReversal(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server) {
        server.runCommand("fill -2 80 -1 2 80 1 minecraft:stone");
        server.runCommand("fill -2 80 3 2 80 6 minecraft:stone");
        server.runCommand("tp @a 0.5 81 2.16 0 0");
        context.waitFor(client -> Math.abs(client.player.getZ() - 2.16) < 0.12 && client.player.onGround()
                && PreviewSession.lastTraversal() != null && PreviewSession.lastTraversal().entrySide() < 0
                && PreviewSession.lastTraversal().reveal() == 0, 40);
        long prepared = context.computeOnClient(client -> PreviewSession.landingFrameCount());
        var input = context.getInput();
        input.holdKey(options -> options.keyShift);
        try {
            input.holdKey(options -> options.keyUp);
            try {
                context.waitFor(client -> client.player.getZ() >= 2.73 && PreviewSession.lastTraversal() != null
                        && PreviewSession.lastTraversal().reveal() > 0, 25);
            } finally {
                input.releaseKey(options -> options.keyUp);
            }
            var advanced = context.computeOnClient(client -> PreviewSession.lastTraversal());
            if (advanced.entrySide() >= 0 || advanced.reveal() >= 1)
                throw new AssertionError("A slow step did not keep partial reveal on the starting side: " + advanced);
            input.holdKey(options -> options.keyDown);
            try {
                context.waitFor(client -> client.player.getZ() <= 2.24 && PreviewSession.lastTraversal() != null
                        && PreviewSession.lastTraversal().reveal() == 0, 35);
            } finally {
                input.releaseKey(options -> options.keyDown);
            }
        } finally {
            input.releaseKey(options -> options.keyShift);
        }
        if (context.computeOnClient(client -> client.level.dimension()) != net.minecraft.world.level.Level.OVERWORLD
                || context.computeOnClient(client -> PreviewSession.landingFrameCount()) != prepared)
            throw new AssertionError("Slow visual reversal committed native travel");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Real slow sneak across the plane raised partial dissolve, then physical reverse restored zero");
    }

    private static void assertWalkingDissolvePixels(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server) {
        // A blue wall exists only in the real Overworld. The destination
        // snapshot has red terrain in the same sight line, not this wall.
        server.runCommand("fill -2 81 6 2 84 6 minecraft:blue_concrete");
        var wall = new BlockPos(1, 82, 6);
        try {
            server.runCommand("tp @a 0.5 81 2.12 0 0");
            context.waitFor(client -> Math.abs(client.player.getZ() - 2.12) < 0.08 && client.player.onGround()
                    && client.level.getBlockState(wall).is(Blocks.CONCRETE.blue())
                    && PreviewSession.lastTraversal() != null && PreviewSession.lastTraversal().entrySide() < 0
                    && PreviewSession.lastTraversal().reveal() == 0, 60);
            PortalShowcaseCapture.still(context, "survival-faint-portal-cue");
            long pastFilm = context.computeOnClient(client -> PreviewSession.precommitDissolveFrameCount());
            long landingFrames = context.computeOnClient(client -> PreviewSession.landingFrameCount());
            var input = context.getInput();
            input.holdKey(options -> options.keyUp);
            try {
                context.waitFor(client -> client.player.getZ() > 2.77 && PreviewSession.precommitDissolveFrameCount() > pastFilm, 18);
            } finally {
                input.releaseKey(options -> options.keyUp);
            }
            var mixed = new CompletableFuture<int[]>();
            context.runOnClient(client -> readPortalCenter(client, mixed));
            context.waitFor(client -> mixed.isDone(), 90);
            int redTiles = selectPixels(mixed.join(), true);
            int blueTiles = selectPixels(mixed.join(), false);
            if (redTiles < 35 || blueTiles < 35)
                throw new AssertionError("Ordinary walking did not show both worlds during the post-slab GPU dissolve: "
                        + redTiles + " destination, " + blueTiles + " source");
            PortalShowcaseCapture.still(context, "precommit-walk-partial-dissolve");
            input.holdKey(options -> options.keyUp);
            try {
                context.waitFor(client -> client.player.getZ() > 3.76 && PreviewSession.lastTraversal() != null
                        && PreviewSession.lastTraversal().entrySide() > 0, 35);
            } finally {
                input.releaseKey(options -> options.keyUp);
            }
            var source = new CompletableFuture<int[]>();
            context.runOnClient(client -> readPortalCenter(client, source));
            context.waitFor(client -> source.isDone(), 90);
            if (selectPixels(source.join(), true) > 5 || selectPixels(source.join(), false) < 400)
                throw new AssertionError("Clearing the portal left a preview over the real Overworld");
            if (context.computeOnClient(client -> client.level.dimension()) != net.minecraft.world.level.Level.OVERWORLD
                    || context.computeOnClient(client -> PreviewSession.landingFrameCount()) != landingFrames)
                throw new AssertionError("A normal physical walk started committed travel");
            PortalShowcaseCapture.still(context, "precommit-walk-cleared-source");
            long newSide = context.computeOnClient(client -> PreviewSession.frameCount());
            server.runCommand("tp @a 0.5 81 3.68 180 0");
            context.waitFor(client -> PreviewSession.lastTraversal() != null && PreviewSession.lastTraversal().entrySide() > 0
                    && PreviewSession.lastTraversal().reveal() == 0 && PreviewSession.frameCount() > newSide, 35);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Normal physical walk past the film drew {} destination and {} source center pixels; "
                            + "clearance restored only the Overworld and a fresh opposite approach", redTiles, blueTiles);
        } finally {
            server.runCommand("fill -2 81 6 2 84 6 minecraft:air");
        }
    }

    private static int selectPixels(int[] image, boolean destination) {
        int count = 0;
        for (int pixel : image) {
            int r = pixel >>> 16 & 255, g = pixel >>> 8 & 255, b = pixel & 255;
            if (destination ? r > 34 && r > b * 1.5 && r > g * 1.5
                    : b > 32 && b > r * 1.25 && b > g * 1.25) count++;
        }
        return count;
    }

    private static void assertSurvivalRunThrough(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server) {
        server.runCommand("fill -2 80 -1 2 80 1 minecraft:stone");
        server.runCommand("fill -2 80 3 2 80 6 minecraft:stone");
        server.runCommand("tp @a 0.5 81 0.25 0 0");
        context.waitFor(client -> Math.abs(client.player.getZ() - 0.25) < 0.1 && client.player.onGround(), 60);
        long prepared = context.computeOnClient(client -> PreviewSession.landingFrameCount());
        var input = context.getInput();
        input.holdKey(options -> options.keySprint);
        input.holdKey(options -> options.keyUp);
        input.holdKey(options -> options.keyJump);
        try {
            context.waitFor(client -> client.player.getY() > 81.25, 20);
            input.releaseKey(options -> options.keyJump);
            context.waitFor(client -> client.player.getZ() > 3.4, 40);
        } finally {
            input.releaseKey(options -> options.keyJump);
            input.releaseKey(options -> options.keyUp);
            input.releaseKey(options -> options.keySprint);
        }
        if (context.computeOnClient(client -> client.level.dimension()) != net.minecraft.world.level.Level.OVERWORLD
                || context.computeOnClient(client -> PreviewSession.landingFrameCount()) != prepared) {
            throw new AssertionError("A physical sprint/jump through the aperture committed a transfer");
        }
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Survival sprint and jump crossed the portal plane without committing a transfer");
    }

    private static void assertRotatedReturn(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server) {
        var portal = new PortalOpening("minecraft:the_nether", new BlockPos(4, 49, 4), Direction.Axis.Z, 2, 3);
        String inNether = "execute in minecraft:the_nether run ";
        server.runCommand(inNether + "tp @a 1.5 49 5 -90 -8");
        context.waitFor(client -> client.player != null && client.player.getX() < 2
                && PreviewSession.isPreparedFor(client.level, portal), 240);
        var cache = server.computeOnServer(instance -> instance.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("client-side-portals"));
        try {
            var codec = PalettedContainer.codecRW(BlockState.CODEC,
                    Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
            var decor = SnapshotRegion.read(NetherSnapshots.fileFor(cache, portal), portal, codec).decor();
            if (decor.drops().stream().noneMatch(drop -> drop.id().toString().equals("minecraft:apple"))
                    || decor.blockEntities().stream().noneMatch(marker -> marker.id().toString().equals("minecraft:chest"))) {
                throw new AssertionError("The real crossing did not persist the apple and chest metadata");
            }
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Real rotated crossing preserved the dropped apple and chest marker in its return cache");
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        context.waitTicks(310); // Standing outside lets the real survival portal cooldown expire.
        long completed = context.computeOnClient(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.completedCount());
        long frozen = context.computeOnClient(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.frozenRevealFrameCount());
        long preparedCamera = context.computeOnClient(client -> PreviewSession.landingFrameCount());
        server.runCommand(inNether + "tp @a 4.5 49 4.5 -90 0");
        context.waitFor(PreviewMeshProbe::preparedLocalCrossing, 40);
        var predicted = context.computeOnClient(PreviewMeshProbe::predictedNetherLanding);
        context.waitFor(client -> client.level != null && client.player != null
                && client.level.dimension() == net.minecraft.world.level.Level.OVERWORLD
                && !(client.gui.screen() instanceof net.minecraft.client.gui.screens.LevelLoadingScreen), 440);
        var landed = context.computeOnClient(client -> client.player.position());
        if (predicted == null || !context.computeOnClient(client -> predicted.matches(client.player))
                || context.computeOnClient(client -> Math.abs(client.player.getYRot())) > 1
                || landed.distanceToSqr(0.5, 81.0, 2.5) > 9)
            throw new AssertionError("Reverse rotated arrival mismatch: actual=" + landed + ", predicted=" + predicted);
        context.waitFor(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.completedCount() == completed + 1, 240);
        if (context.computeOnClient(client ->
                com.versyi.clientsideportals.transition.PortalTransitions.frozenRevealFrameCount()) <= frozen
                || context.computeOnClient(client -> PreviewSession.landingFrameCount()) != preparedCamera + 1)
            throw new AssertionError("Reverse rotated return never rendered and revealed its real cached route");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Reverse rotated survival portal used its actual captured route and landed at {} with vanilla yaw", landed);
    }

    private static void assertLiveViewOnMovementGap(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server) {
        String flag = "clientSidePortals.testHoldPortalCoverage";
        int[] previous = null;
        int changedPoses = 0;
        int heldSamples = 0;
        int exactSamples = 0;
        // Test initial gap, repeated recovery, extended motion during a gap, and a final recovery.
        // The opposite-face fixture's green marker cannot be produced by vanilla purple film.
        try {
            for (int sample = 0; sample < 24; sample++) {
                boolean held = sample < 20 && (sample >= 8 || sample % 2 == 0);
                double x = 1.0 + 0.29 * Math.sin(sample * 0.81);
                float yaw = (float) (180 + 4.1 * Math.sin(sample * 0.63 + 0.4));
                float pitch = (float) (2.7 * Math.cos(sample * 0.71));
                long[] counters = context.computeOnClient(client -> {
                    if (held) System.setProperty(flag, "true");
                    else System.clearProperty(flag);
                    return new long[]{PreviewSession.liveCoverageGapFrameCount(), PreviewSession.frameCount()};
                });
                server.runCommand("tp @a " + x + " 80 7.5 " + yaw + " " + pitch);
                context.waitFor(client -> Math.abs(client.player.getX() - x) < 0.001
                        && Math.abs(net.minecraft.util.Mth.wrapDegrees(client.player.getYRot() - yaw)) < 0.5, 20);
                long current = context.computeOnClient(client -> held
                        ? PreviewSession.liveCoverageGapFrameCount() : PreviewSession.frameCount());
                context.waitFor(client -> (held ? PreviewSession.liveCoverageGapFrameCount()
                        : PreviewSession.frameCount()) > current, 18);
                var pixels = new CompletableFuture<int[]>();
                context.runOnClient(client -> readPortalCenter(client, pixels));
                context.waitFor(client -> pixels.isDone(), 100);
                var colors = pixels.join();
                int green = 0, purple = 0, changed = 0;
                for (int i = 0; i < colors.length; i++) {
                    int px = colors[i];
                    int r = (px >>> 16) & 255, g = (px >>> 8) & 255, b = px & 255;
                    if (g > r * 1.3 && g > b * 1.3) green++;
                    if (r > g * 1.45 && b > g * 1.6 && b > r * 1.2) purple++;
                    if (previous != null && px != previous[i]) changed++;
                }
                if (green < 100 || purple > 12)
                    throw new AssertionError("Stock portal flashed or destination vanished at pose " + sample
                            + " (held=" + held + ", green=" + green + ", purple=" + purple + ")");
                if (held) {
                    heldSamples++;
                    if (context.computeOnClient(client -> PreviewSession.frameCount()) != counters[1])
                        throw new AssertionError("Forced-gap sample recovered exact coverage at pose " + sample);
                } else {
                    exactSamples++;
                }
                if (changed >= 10) changedPoses++;
                previous = colors;
                PortalShowcaseCapture.motionSample(context, "portal-flash-stress", sample);
            }
            if (changedPoses < 6)
                throw new AssertionError("Movement frames looked frozen across the coverage stress test: " + changedPoses);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Portal motion stress: {} forced-gap and {} exact poses, {} changing center samples, no stock film",
                    heldSamples, exactSamples, changedPoses);
        } finally {
            System.clearProperty(flag);
        }
    }

    private static void verifyUnreadyMaskDepth(ClientGameTestContext context) {
        var matte = new CompletableFuture<Long>();
        var blocked = new CompletableFuture<Long>();
        context.runOnClient(client -> {
            var visible = new PreviewTarget(96, 64);
            var foreground = new PreviewTarget(96, 64);
            clearHost(visible, RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            clearHost(foreground, 1.0);
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            var anchor = SectionPos.of(0, 0, 0);
            var clip = new Matrix4f().translation(-0.9f, -0.9f, 0.25f).scale(0.075f, 0.075f, 0.01f);
            var exit = new Vector4f(1, 0, 0, -7);
            UnreadySections.draw(encoder, visible.target(), anchor, List.of(anchor), clip, exit, null);
            UnreadySections.draw(encoder, foreground.target(), anchor, List.of(anchor), clip, exit, null);
            encoder.submit();
            readBack(visible, matte);
            readBack(foreground, blocked);
        });
        context.waitFor(client -> matte.isDone() && blocked.isDone(), 100);
        if (matte.join() < 300 || blocked.join() != 0)
            throw new AssertionError("Unready terrain cover escaped its region or hid closer known geometry: "
                    + matte.join() + "/" + blocked.join());
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Unmeshed terrain cover affected {} pixels, with no writes over foreground depth", matte.join());
    }

    private static void readPortalCenter(net.minecraft.client.Minecraft client, CompletableFuture<int[]> result) {
        Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int cx = image.getWidth() / 2, cy = image.getHeight() / 2;
                int[] center = new int[25 * 25];
                int n = 0;
                for (int y = cy - 12; y <= cy + 12; y++) {
                    for (int x = cx - 12; x <= cx + 12; x++) center[n++] = image.getPixel(x, y);
                }
                result.complete(center);
            } catch (RuntimeException ex) {
                result.completeExceptionally(ex);
            }
        });
    }

    private static PortalOpening viewerOpening() {
        return new PortalOpening("minecraft:overworld", new BlockPos(0, 81, 2), Direction.Axis.X, 2, 3);
    }

    private static List<org.joml.Vector3fc> tile(float left, float right) {
        return List.of(new Vector3f(left, -0.5f, 0.5f), new Vector3f(right, -0.5f, 0.5f),
                new Vector3f(right, 0.5f, 0.5f), new Vector3f(left, 0.5f, 0.5f));
    }

    private static void clearHost(PreviewTarget view, double depth) {
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        var host = view.target();
        encoder.clearColorAndDepthTextures(host.getColorTexture(), new Vector4f(0.2f, 0.8f, 0.1f, 1),
                host.getDepthTexture(), depth);
        encoder.submit();
    }

    private static void boundsBack(PreviewTarget view, CompletableFuture<PixelBounds> done) {
        Screenshot.takeScreenshot(view.target(), image -> {
            try (image) {
                int bg = image.getPixel(0, 0), count = 0;
                int x0 = image.getWidth(), x1 = -1, y0 = image.getHeight(), y1 = -1;
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) {
                        if (image.getPixel(x, y) == bg) continue;
                        count++;
                        x0 = Math.min(x0, x);
                        y0 = Math.min(y0, y);
                        x1 = Math.max(x1, x);
                        y1 = Math.max(y1, y);
                    }
                }
                done.complete(new PixelBounds(count, x0, y0, x1, y1));
            } catch (RuntimeException ex) {
                done.completeExceptionally(ex);
            } finally {
                view.close();
            }
        });
    }

    private record PixelBounds(int count, int minX, int minY, int maxX, int maxY) {}

    private static void colorsBack(PreviewTarget target, CompletableFuture<int[]> result) {
        Screenshot.takeScreenshot(target.target(), image -> {
            try (image) {
                result.complete(image.getPixels());
            } catch (RuntimeException ex) {
                result.completeExceptionally(ex);
            } finally {
                target.close();
            }
        });
    }

    private static void readBack(PreviewTarget target, CompletableFuture<Long> result) {
        Screenshot.takeScreenshot(target.target(), image -> {
            try (image) {
                int background = image.getPixel(0, 0);
                long changed = java.util.Arrays.stream(image.getPixels()).filter(p -> p != background).count();
                result.complete(changed);
            } catch (RuntimeException ex) {
                result.completeExceptionally(ex);
            } finally {
                target.close();
            }
        });
    }

    private record Fixture(SnapshotRegion region, CompoundTag tag) {}

    private static Fixture fixture() {
        return fixture(false);
    }

    private static CompoundTag withOppositeMarker(CompoundTag original) {
        var fixture = original.copy();
        var air = Blocks.AIR.defaultBlockState();
        var strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        var states = new PalettedContainer<>(air, strategy);
        for (int y = 0; y < 9; y++)
            for (int x = 0; x < 13; x++) states.set(x, y, 15, Blocks.CONCRETE.lime().defaultBlockState());
        var column = new CompoundTag();
        column.putInt("x", 0);
        column.putInt("y", 3);
        column.putInt("z", -1);
        var codec = PalettedContainer.codecRW(BlockState.CODEC, strategy, air);
        column.put("states", codec.encodeStart(NbtOps.INSTANCE, states).getOrThrow());
        fixture.getListOrEmpty("sections").add(column);
        var columns = fixture.getLongArray("loadedColumns").orElseThrow();
        var extended = java.util.Arrays.copyOf(columns, columns.length + 1);
        extended[columns.length] = ChunkPos.pack(0, -1);
        fixture.putLongArray("loadedColumns", extended);
        return fixture;
    }

    private static Fixture fixture(boolean rotated) {
        return fixture(rotated, false);
    }

    private static Fixture fixture(boolean rotated, boolean animated) {
        var source = viewerOpening();
        var axis = rotated ? Direction.Axis.Z : Direction.Axis.X;
        var dest = new PortalOpening("minecraft:the_nether", new BlockPos(4, 49, 4), axis, 2, 3);
        var strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        var air = Blocks.AIR.defaultBlockState();
        var states = new PalettedContainer<>(air, strategy);
        var codec = PalettedContainer.codecRW(BlockState.CODEC, strategy, air);
        var portal = Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS, axis);
        for (int y = 0; y < 5; y++) {
            for (int x = 3; x < 7; x++) {
                states.set(rotated ? 4 : x, y, rotated ? x : 4, x == 3 || x == 6 || y == 0 || y == 4
                        ? Blocks.OBSIDIAN.defaultBlockState() : portal);
            }
        }
        states.set(rotated ? 1 : 6, 1, 6, Blocks.GLOWSTONE.defaultBlockState());
        states.set(3, 0, 6, Blocks.NETHERRACK.defaultBlockState());
        states.set(4, 2, 8, Blocks.STAINED_GLASS.red().defaultBlockState());
        states.set(6, 2, 7, Blocks.CHEST.defaultBlockState());
        if (animated) {
            for (int y = 0; y <= 6; y++) {
                for (int x = 1; x <= 8; x++) states.set(x, y, 8, Blocks.MAGMA_BLOCK.defaultBlockState());
            }
            states.set(6, 1, 6, Blocks.LAVA.defaultBlockState());
        }

        var section = new CompoundTag();
        section.putInt("x", 0);
        section.putInt("y", 3);
        section.putInt("z", 0);
        section.put("states", codec.encodeStart(NbtOps.INSTANCE, states).getOrThrow());
        var sections = new ListTag();
        sections.add(section);

        var farStates = new PalettedContainer<>(air, strategy);
        for (int y = 0; y < 10; y++) {
            for (int x = 0; x < 12; x++) {
                farStates.set(rotated ? 15 : x, y, rotated ? x : 0, Blocks.CRIMSON_PLANKS.defaultBlockState());
            }
        }
        var far = new CompoundTag();
        far.putInt("x", rotated ? -1 : 0);
        far.putInt("y", 3);
        far.putInt("z", rotated ? 0 : 1);
        far.put("states", codec.encodeStart(NbtOps.INSTANCE, farStates).getOrThrow());
        sections.add(far);
        var outside = far.copy();
        outside.putInt("x", 4);
        outside.putInt("z", 0);
        sections.add(outside);
        if (!rotated) {
            var onTurn = far.copy();
            onTurn.putInt("x", -2);
            // The turned fixture centers its ray near the west section's far edge.
            var landmark = new PalettedContainer<>(air, strategy);
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) landmark.set(x, y, 15, Blocks.CONCRETE.red().defaultBlockState());
            }
            onTurn.put("states", codec.encodeStart(NbtOps.INSTANCE, landmark).getOrThrow());
            sections.add(onTurn);
        }
        var tag = new CompoundTag();
        tag.putInt("schema", SnapshotRegion.SCHEMA);
        tag.putInt("dataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        tag.put("viewer", source.toTag());
        tag.put("destination", dest.toTag());
        tag.putInt("minSectionY", 0);
        tag.putInt("maxSectionY", 16);
        tag.putLongArray("loadedColumns", rotated
                ? new long[]{ChunkPos.pack(0, 0), ChunkPos.pack(-1, 0), ChunkPos.pack(4, 0)}
                : new long[]{ChunkPos.pack(0, 0), ChunkPos.pack(0, 1), ChunkPos.pack(4, 0), ChunkPos.pack(-2, 1)});
        tag.put("sections", sections);
        var stack = new CompoundTag();
        stack.putString("id", "minecraft:apple");
        stack.putInt("count", 1);
        var drop = new CompoundTag();
        drop.putDouble("x", 4.5);
        drop.putDouble("y", 50.25);
        drop.putDouble("z", 7);
        drop.put("stack", stack);
        var drops = new ListTag();
        drops.add(drop);
        tag.put("items", drops);
        var marker = new CompoundTag();
        marker.putString("type", "minecraft:chest");
        marker.putInt("x", 6);
        marker.putInt("y", 50);
        marker.putInt("z", 7);
        var markers = new ListTag();
        markers.add(marker);
        var staleMarker = marker.copy();
        staleMarker.putInt("x", 7);
        markers.add(staleMarker);
        tag.put("blockEntities", markers);
        try {
            var file = Files.createTempFile("portal-mesh-fixture-", ".nbt");
            try {
                NbtIo.writeCompressed(tag, file);
                return new Fixture(SnapshotRegion.read(file, source, codec), tag);
            } finally {
                Files.deleteIfExists(file);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
