package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.attribute.EnvironmentAttributeMap;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.attribute.SpatialAttributeInterpolator;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.MoonPhase;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.io.IOException;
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
            var sun = new CompletableFuture<int[]>();
            var moon = new CompletableFuture<int[]>();
            var darkMoon = new CompletableFuture<int[]>();
            var stars = new CompletableFuture<int[]>();
            context.runOnClient(client -> {
                verifyBiomeTransition();
                SnapshotAtmosphere captured = SnapshotAtmosphere.capture(client.level, client.player.getEyePosition());
                if (captured.skybox() != Skybox.OVERWORLD || captured.celestials() == null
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
                // Aim straight upward. Native celestial transforms put the noon sun and
                // midnight moon at the center, while the deterministic star field is dispersed.
                sky(client, sun, Vec3.ZERO, 0, 180, MoonPhase.FULL_MOON, 1, 0);
                sky(client, moon, new Vec3(-166, 55, 197), 180, 0, MoonPhase.FULL_MOON, 1, 0);
                sky(client, darkMoon, Vec3.ZERO, 180, 0, MoonPhase.NEW_MOON, 1, 0);
                sky(client, stars, Vec3.ZERO, 180, 0, MoonPhase.NEW_MOON, 1, 0.5f);
                for (var pair : List.of(SnapshotAtmosphere.legacy("minecraft:the_nether"),
                        SnapshotAtmosphere.legacy("minecraft:the_end"))) {
                    var back = new PreviewTarget(96, 96);
                    var clear = RenderSystem.getDevice().createCommandEncoder();
                    back.drawUploaded(client, clear, List.of(), projection, plane, Vec3.ZERO, null, pair);
                    clear.submit();
                    read(back, pair.skybox() == Skybox.END ? end : nether);
                }
            });
            context.waitFor(client -> overworld.isDone() && viewDistance.isDone() && nether.isDone() && end.isDone()
                    && sun.isDone() && moon.isDone() && darkMoon.isDone() && stars.isDone(), 120);
            int center = 48 * 96 + 48;
            int sunCenter = sun.join()[center];
            int moonCenter = moon.join()[center];
            int darkCenter = darkMoon.join()[center];
            int[] starPixels = stars.join(), noStars = darkMoon.join();
            int starChanges = 0;
            for (int i = 0; i < starPixels.length; i++) if (starPixels[i] != noStars[i]) starChanges++;
            if (red(sunCenter) < 200 || red(moonCenter) < 70 || red(darkCenter) >= red(moonCenter) || starChanges < 4)
                throw new AssertionError("Native celestial pixels missing: sun=%x moon=%x new=%x stars=%d"
                        .formatted(sunCenter, moonCenter, darkCenter, starChanges));
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native detached skies passed: noon sun, translated full moon, new moon, {} changed star pixels", starChanges);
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
            verifyRoofLighting(context, game.getServer());
            verifyOffscreenRedstone(context, game.getServer());
        }
    }

    // This is vanilla/Sodium skylight occlusion and positional light propagation, not
    // a shader-pack shadow-map test. Identical solid floor tiles expose both errors.
    private static void verifyRoofLighting(ClientGameTestContext context, TestServerContext server) {
        ChunkPos chunk = context.computeOnClient(client -> client.player.chunkPosition());
        BlockPos middle = chunk.getMiddleBlockPosition(194);
        var westFloor = middle.offset(-3, -1, 0);
        var eastFloor = middle.offset(3, -1, 0);
        var westLamp = middle.offset(-4, 1, -2);
        var eastLamp = middle.offset(4, 1, -2);
        var sky = middle.above(5); // Above the same solid roof.
        var opening = new PortalOpening("minecraft:overworld", middle.offset(-1, 0, 7), Direction.Axis.X, 2, 3);
        server.runCommand("fill " + coords(middle.offset(-6, -1, -5)) + " "
                + coords(middle.offset(6, 4, 5)) + " minecraft:white_concrete hollow");
        var portal = opening.corner();
        server.runCommand("fill " + coords(portal.offset(-1, -1, 0)) + " "
                + coords(portal.offset(2, 3, 0)) + " minecraft:obsidian");
        server.runCommand("fill " + coords(portal) + " "
                + coords(portal.offset(1, 2, 0)) + " minecraft:nether_portal[axis=x]");
        server.runCommand("time set noon");
        server.runCommand("weather clear");
        server.runCommand("setblock " + coords(westLamp) + " minecraft:glowstone");
        int[] west = sampleLitRoom(context, chunk, opening, westFloor, eastFloor, sky, westLamp, eastLamp, 6000);
        server.runCommand("setblock " + coords(westLamp) + " minecraft:air");
        server.runCommand("setblock " + coords(eastLamp) + " minecraft:glowstone");
        int[] east = sampleLitRoom(context, chunk, opening, westFloor, eastFloor, sky, eastLamp, westLamp, 6000);
        if (west[0] <= west[1] + 12 || east[1] <= east[0] + 12)
            throw new AssertionError("Rendered floor did not change sides with the light: west="
                    + java.util.Arrays.toString(west) + ", east=" + java.util.Arrays.toString(east));
        server.runCommand("time set midnight");
        int[] night = sampleLitRoom(context, chunk, opening, westFloor, eastFloor, sky, eastLamp, westLamp, 18000);
        if (east[2] <= night[2] + 22 || Math.abs(east[1] - night[1]) > 12)
            throw new AssertionError("Clock did not dim the exposed roof while the lamp held its covered tile: noon="
                    + java.util.Arrays.toString(east) + ", midnight=" + java.util.Arrays.toString(night));
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Native skylight matched above/beneath a roof, and moving block light inverted detached floor brightness: "
                        + "west lamp [{}, {}], east lamp [{}, {}], exposed roof noon/midnight [{}, {}]",
                west[0], west[1], east[0], east[1], east[2], night[2]);
        verifyBiomeBlend(context, server, chunk, opening, middle);
    }

    private static void verifyBiomeBlend(ClientGameTestContext context, TestServerContext server, ChunkPos chunk,
                                         PortalOpening opening, BlockPos middle) {
        var west = middle.offset(-5, 0, 0);
        var east = middle.offset(5, 0, 0);
        server.runCommand("fillbiome " + coords(middle.offset(-8, -2, -8)) + " "
                + coords(middle.offset(-1, 5, 7)) + " minecraft:badlands");
        server.runCommand("fillbiome " + coords(middle.offset(0, -2, -8)) + " "
                + coords(middle.offset(7, 5, 7)) + " minecraft:jungle");
        context.waitFor(client -> client.level.getNoiseBiome(west.getX() >> 2, west.getY() >> 2, west.getZ() >> 2)
                .unwrapKey().orElseThrow().identifier().equals(Identifier.withDefaultNamespace("badlands"))
                && client.level.getNoiseBiome(east.getX() >> 2, east.getY() >> 2, east.getZ() >> 2)
                .unwrapKey().orElseThrow().identifier().equals(Identifier.withDefaultNamespace("jungle")), 150);
        var snapshot = context.computeOnClient(client -> {
            try {
                var captured = NetherSnapshots.capture(client.level, chunk, Vec3.atCenterOf(middle), 1);
                var viewer = new PortalOpening("minecraft:the_nether", opening.corner(), opening.axis(),
                        opening.width(), opening.height());
                var path = java.nio.file.Files.createTempFile("portal-biome-halo", ".nbt");
                try {
                    var tag = NetherSnapshots.encodeRegion(captured);
                    tag.put("viewer", viewer.toTag());
                    tag.put("destination", opening.toTag());
                    NbtIo.writeCompressed(tag, path);
                    var roundTrip = SnapshotRegion.read(path, viewer, captured.codec());
                    var immediate = SnapshotRegion.fromCapture(opening, captured);
                    var neighboringAir = middle.offset(8, -2, 0);
                    if (immediate.biomeAt(neighboringAir) == null
                            || !immediate.biomeAt(neighboringAir).equals(roundTrip.biomeAt(neighboringAir))
                            || roundTrip.sectionCount() != captured.sections().size()) {
                        throw new AssertionError("Biome halo was lost or treated as render geometry");
                    }
                    return roundTrip;
                } finally {
                    java.nio.file.Files.deleteIfExists(path);
                }
            } catch (IOException failure) {
                throw new AssertionError("Could not capture the mixed-biome fixture", failure);
            }
        });
        var light = SnapshotBlockLight.rebuild(snapshot);
        context.runOnClient(client -> {
            var radius = client.options.biomeBlendRadius();
            int previous = radius.get();
            try {
                var direct = new java.util.ArrayList<Integer>();
                boolean sawBlendChange = false;
                for (int distance : new int[] {0, 3}) {
                    radius.set(distance);
                    var region = new DetachedSectionRegion(client.level, snapshot, light);
                    int index = 0;
                    for (var resolver : List.of(BiomeColors.GRASS_COLOR_RESOLVER, BiomeColors.FOLIAGE_COLOR_RESOLVER,
                            BiomeColors.WATER_COLOR_RESOLVER)) {
                        for (int x = -4; x < 4; x++) {
                            var point = middle.offset(x, 0, 0);
                            int nativeColor = client.level.calculateBlockTint(point, resolver);
                            int snapshotColor = region.getBlockTint(point, resolver);
                            if (snapshotColor != nativeColor)
                                throw new AssertionError("Saved biome colors differed at a matched pose (blend radius="
                                        + distance + ", column=" + x + "): %08x vs %08x".formatted(nativeColor, snapshotColor));
                            if (distance == 0) direct.add(nativeColor);
                            else if ((nativeColor & 0xffffff) != (direct.get(index) & 0xffffff)) sawBlendChange = true;
                            index++;
                        }
                    }
                }
                if (!sawBlendChange) throw new AssertionError("Mixed-biome fixture did not actually exercise a tint gradient");
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Saved grass, foliage and water colors matched the native biome boundary at radii 0 and 3");
            } finally {
                radius.set(previous);
            }
        });
        verifyWeatherLighting(context, server, snapshot, Vec3.atCenterOf(middle));
    }

    private static void verifyWeatherLighting(ClientGameTestContext context, TestServerContext server,
                                              SnapshotRegion snapshot, Vec3 eye) {
        server.runCommand("time set noon");
        server.runCommand("weather clear");
        var destination = new LocalDimensionEnvironment(snapshot, Level.OVERWORLD);
        var clear = new CompletableFuture<SnapshotLighting>();
        context.waitFor(client -> {
            var level = client.level;
            if (level.getRainLevel(1) > 0.01f || Math.abs(Math.floorMod(level.getOverworldClockTime(), 24000) - 6000) > 100)
                return false;
            var remote = destination.observe(client, eye, System.nanoTime());
            if (remote == null || Math.abs(Math.floorMod(remote.clockTime(), 24000) - 6000) > 100) return false;
            var local = SnapshotLighting.capture(level, eye);
            if (!sameWeatherLight(remote.lighting(), local)) return false;
            clear.complete(local);
            return true;
        }, 130);
        server.runCommand("weather rain");
        context.waitFor(client -> {
            var level = client.level;
            if (level.getRainLevel(1) < 0.999f) return false;
            var remote = destination.observe(client, eye, System.nanoTime());
            if (remote == null || remote.rawAtmosphere().celestials() == null
                    || remote.rawAtmosphere().celestials().rainBrightness() > 0.001f) return false;
            var local = SnapshotLighting.capture(level, eye);
            if (!sameWeatherLight(remote.lighting(), local)) return false;
            if (local.skyFactor() >= clear.join().skyFactor() - 0.05f)
                throw new AssertionError("Rain did not reduce the lightmap at the same noon fixture");
            return true;
        }, 210);
        server.runCommand("weather clear");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Matched native and detached Overworld lightmap inputs at the same position in full sun and rain");
    }

    private static boolean sameWeatherLight(SnapshotLighting first, SnapshotLighting second) {
        return Math.abs(first.skyFactor() - second.skyFactor()) < 0.012f
                && first.skyColor().distance(second.skyColor()) < 0.012f
                && first.blockTint().distance(second.blockTint()) < 0.012f
                && first.ambientColor().distance(second.ambientColor()) < 0.012f;
    }

    private static int[] sampleLitRoom(ClientGameTestContext context, ChunkPos chunk, PortalOpening opening,
                                       BlockPos west, BlockPos east, BlockPos sky, BlockPos lamp, BlockPos unlit, long clockPhase) {
        var near = lamp.getX() < unlit.getX() ? west.above() : east.above();
        var far = near.equals(west.above()) ? east.above() : west.above();
        var whiteConcrete = BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace("white_concrete"));
        context.waitFor(client -> client.level.getBlockState(opening.corner()).is(Blocks.NETHER_PORTAL)
                && client.level.getBlockState(west).is(whiteConcrete)
                && client.level.getBlockState(east).is(whiteConcrete)
                && client.level.getBlockState(lamp).is(Blocks.GLOWSTONE)
                && client.level.getBlockState(unlit).isAir()
                && Math.abs(Math.floorMod(client.level.getOverworldClockTime(), 24000) - clockPhase) < 700
                && liveLight(client, sky, LightLayer.SKY) == 15
                && liveLight(client, near, LightLayer.SKY) == 0
                && liveLight(client, far, LightLayer.SKY) == 0
                && liveLight(client, near, LightLayer.BLOCK) >= liveLight(client, far, LightLayer.BLOCK) + 5, 150);
        var probes = List.of(west.above(), east.above(), sky);
        var nativeSample = context.computeOnClient(client -> {
            try {
                var snap = NetherSnapshots.capture(client.level, chunk, Vec3.atCenterOf(opening.corner()), 1);
                var light = probes.stream().flatMap(pos -> java.util.stream.Stream.of(
                        liveLight(client, pos, LightLayer.SKY), liveLight(client, pos, LightLayer.BLOCK))).toList();
                return new RoofSample(SnapshotRegion.fromCapture(opening, snap), light);
            } catch (IOException failure) {
                throw new AssertionError("Could not use the real saved light fixture", failure);
            }
        });
        var rebuilt = SnapshotBlockLight.rebuild(nativeSample.snapshot());
        List<Integer> detached = probes.stream().flatMap(pos -> java.util.stream.Stream.of(
                rebuilt.at(pos, LightLayer.SKY).orElseThrow(), rebuilt.at(pos, LightLayer.BLOCK).orElseThrow())).toList();
        if (!detached.equals(nativeSample.liveLight()))
            throw new AssertionError("Saved roof and positional light differ from Minecraft: live="
                    + nativeSample.liveLight() + ", detached=" + detached);
        var left = new CompletableFuture<int[]>();
        var right = new CompletableFuture<int[]>();
        var open = new CompletableFuture<int[]>();
        context.runOnClient(client -> PreviewMeshProbe.compile(client, client.level, nativeSample.snapshot(), rebuilt, mesh -> {
            var solid = mesh.renderedLayers.get(ChunkSectionLayer.SOLID);
            if (solid == null) throw new AssertionError("Solid floor was not compiled");
            for (var sample : List.of(new RoofPixel(west, left), new RoofPixel(east, right), new RoofPixel(sky.below(), open))) {
                BlockPos block = sample.position();
                var eye = new Vec3((block.getX() & 15) + 0.5, (block.getY() & 15) + 3.5, (block.getZ() & 15) + 0.5);
                var projection = new Matrix4f().perspective(0.9f, 1, 32, 0.1f, true)
                        .lookAlong(0, -1, 0, 0, 0, -1).translate((float) -eye.x, (float) -eye.y, (float) -eye.z);
                var target = new PreviewTarget(64, 64, nativeSample.snapshot().lighting());
                target.draw(client, List.of(solid), null, null, projection, new Vector4f(0, 0, 0, 1), eye);
                read(target, sample.readback());
            }
        }));
        context.waitFor(client -> left.isDone() && right.isDone() && open.isDone(), 120);
        return new int[] {red(left.join()[32 * 64 + 32]), red(right.join()[32 * 64 + 32]), red(open.join()[32 * 64 + 32])};
    }

    // Deliberately omit the neighboring chunk with the redstone source entirely,
    // stronger than just clipping it out of the aperture. The saved LIT state is authoritative.
    private static void verifyOffscreenRedstone(ClientGameTestContext context, TestServerContext server) {
        ChunkPos chunk = context.computeOnClient(client -> client.player.chunkPosition());
        BlockPos middle = chunk.getMiddleBlockPosition(227);
        var lamp = middle.offset(7, -1, 0);
        var power = lamp.east();
        var probe = lamp.west(2);
        var floor = probe.below();
        var opening = new PortalOpening("minecraft:overworld", middle.offset(-2, 0, 6), Direction.Axis.X, 2, 3);
        var portal = opening.corner();
        server.runCommand("fill " + coords(middle.offset(1, -2, -5)) + " "
                + coords(middle.offset(9, 4, 5)) + " minecraft:white_concrete hollow");
        server.runCommand("fill " + coords(portal.offset(-1, -1, 0)) + " "
                + coords(portal.offset(2, 3, 0)) + " minecraft:obsidian");
        server.runCommand("fill " + coords(portal) + " " + coords(portal.offset(1, 2, 0))
                + " minecraft:nether_portal[axis=x]");
        server.runCommand("setblock " + coords(lamp) + " minecraft:redstone_lamp");
        int[] off = sampleRedstoneLamp(context, chunk, opening, lamp, power, probe, floor, false);
        server.runCommand("setblock " + coords(power) + " minecraft:redstone_block");
        int[] on = sampleRedstoneLamp(context, chunk, opening, lamp, power, probe, floor, true);
        if (on[0] <= off[0] + 8 || on[1] <= off[1] + 30)
            throw new AssertionError("Saved redstone lamp power did not illuminate the covered floor: off="
                    + java.util.Arrays.toString(off) + ", on=" + java.util.Arrays.toString(on));
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Offscreen redstone source was absent after disk reload: saved lamp light {}→{}, GPU floor {}→{}",
                off[0], on[0], off[1], on[1]);
    }

    private static int[] sampleRedstoneLamp(ClientGameTestContext context, ChunkPos chunk, PortalOpening opening,
                                          BlockPos lamp, BlockPos power, BlockPos probe, BlockPos floor, boolean lit) {
        context.waitFor(client -> {
            var state = client.level.getBlockState(lamp);
            return client.level.getBlockState(opening.corner()).is(Blocks.NETHER_PORTAL)
                    && client.level.getBlockState(power).is(lit ? Blocks.REDSTONE_BLOCK : Blocks.AIR)
                    && state.is(Blocks.REDSTONE_LAMP) && state.getValue(BlockStateProperties.LIT) == lit
                    && (lit ? liveLight(client, probe, LightLayer.BLOCK) >= 12 : liveLight(client, probe, LightLayer.BLOCK) == 0);
        }, 150);
        var actual = context.computeOnClient(client -> {
            var capture = NetherSnapshots.capture(client.level, chunk, Vec3.atCenterOf(lamp), 0);
            return new CapturedRedstone(capture, liveLight(client, probe, LightLayer.BLOCK));
        });
        SnapshotRegion snapshot;
        try {
            var viewer = new PortalOpening("minecraft:the_nether", new BlockPos(0, 49, 2), Direction.Axis.X, 2, 3);
            var tag = NetherSnapshots.encodeRegion(actual.capture());
            tag.put("viewer", viewer.toTag());
            tag.put("destination", opening.toTag());
            var strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
            var codec = PalettedContainer.codecRW(BlockState.CODEC, strategy, Blocks.AIR.defaultBlockState());
            var file = java.nio.file.Files.createTempFile("portal-redstone-light-", ".nbt");
            try {
                NbtIo.writeCompressed(tag, file);
                snapshot = SnapshotRegion.read(file, viewer, codec);
            } finally {
                java.nio.file.Files.deleteIfExists(file);
            }
        } catch (IOException failure) {
            throw new AssertionError("Could not reload the redstone lamp snapshot", failure);
        }
        if (snapshot.blockState(power).isPresent()
                || snapshot.blockState(lamp).orElseThrow().getValue(BlockStateProperties.LIT) != lit) {
            throw new AssertionError("Invalid omission or redstone lamp LIT did not survive the snapshot codec");
        }
        var detached = SnapshotBlockLight.rebuild(snapshot);
        int rebuilt = detached.at(probe, LightLayer.BLOCK).orElseThrow();
        if (rebuilt != actual.liveBlockLight())
            throw new AssertionError("Block-light mismatch with redstone source outside snapshot: " + rebuilt + " vs " + actual.liveBlockLight());
        var pixels = new CompletableFuture<int[]>();
        context.runOnClient(client -> PreviewMeshProbe.compile(client, client.level, snapshot, detached, mesh -> {
            var solid = mesh.renderedLayers.get(ChunkSectionLayer.SOLID);
            if (solid == null) throw new AssertionError("Redstone fixture had no solid mesh");
            var eye = new Vec3((floor.getX() & 15) + 0.5, (floor.getY() & 15) + 3.5, (floor.getZ() & 15) + 0.5);
            var clip = new Matrix4f().perspective(0.9f, 1, 32, 0.1f, true)
                    .lookAlong(0, -1, 0, 0, 0, -1).translate((float) -eye.x, (float) -eye.y, (float) -eye.z);
            var target = new PreviewTarget(64, 64, snapshot.lighting());
            target.draw(client, List.of(solid), null, null, clip, new Vector4f(0, 0, 0, 1), eye);
            read(target, pixels);
        }));
        context.waitFor(client -> pixels.isDone(), 120);
        return new int[]{rebuilt, red(pixels.join()[32 * 64 + 32])};
    }

    private static int liveLight(net.minecraft.client.Minecraft client, BlockPos pos, LightLayer layer) {
        return client.level.getLightEngine().getLayerListener(layer).getLightValue(pos);
    }

    private static String coords(BlockPos pos) {
        return "%d %d %d".formatted(pos.getX(), pos.getY(), pos.getZ());
    }

    private record CapturedRedstone(NetherSnapshots.Capture capture, int liveBlockLight) {}
    private record RoofSample(SnapshotRegion snapshot, List<Integer> liveLight) {}
    private record RoofPixel(BlockPos position, CompletableFuture<int[]> readback) {}

    private static void sky(net.minecraft.client.Minecraft client, CompletableFuture<int[]> destination,
                            Vec3 eye, float sun, float moon, MoonPhase phase, float clear, float stars) {
        var target = new PreviewTarget(96, 96);
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        var projection = new Matrix4f().perspective((float) Math.toRadians(60), 1, 512, 0.1f, true)
                .lookAlong(0, 1, 0, 0, 0, -1).translate((float) -eye.x, (float) -eye.y, (float) -eye.z);
        var background = new Vector3f(0.06f, 0.06f, 0.1f);
        var sample = new SnapshotCelestials(sun, moon, 0, phase, clear, stars, new Vector4f());
        var atmosphere = new SnapshotAtmosphere(Skybox.OVERWORLD, background, background, 4096, 8192, sample);
        var before = RenderSystem.getProjectionMatrixBuffer();
        var beforeType = RenderSystem.getProjectionType();
        var beforeView = RenderSystem.getModelViewMatrixCopy();
        target.drawUploaded(client, encoder, List.of(), projection, new Vector4f(0, 0, 0, 1), eye, null, atmosphere);
        if (before != RenderSystem.getProjectionMatrixBuffer() || beforeType != RenderSystem.getProjectionType()
                || !beforeView.equals(RenderSystem.getModelViewMatrixCopy()))
            throw new AssertionError("Detached sky did not restore the world renderer state");
        encoder.submit();
        read(target, destination);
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
