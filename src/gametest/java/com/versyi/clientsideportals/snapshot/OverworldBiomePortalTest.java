package com.versyi.clientsideportals.snapshot;

import com.mojang.serialization.Codec;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

/** Real local-server crossings; identical foliage must pick up its own destination biome. */
@SuppressWarnings("UnstableApiUsage")
public final class OverworldBiomePortalTest implements FabricClientGameTest {
    private record Tint(double hue, int samples) {}
    private record Result(Tint live, Tint throughPortal) {}

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")
                || Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        var badlands = runFixture(context, "badlands", 0);
        var jungle = runFixture(context, "jungle", 256);
        double liveGap = jungle.live.hue - badlands.live.hue;
        double previewGap = jungle.throughPortal.hue - badlands.throughPortal.hue;
        if (liveGap < 0.12 || previewGap < 0.12
                || !closerToOwn(badlands, jungle) || !closerToOwn(jungle, badlands)) {
            throw new AssertionError("Portal foliage does not match the corresponding live biome: "
                    + "badlands=" + badlands + ", jungle=" + jungle);
        }
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Singleplayer Nether-to-Overworld biome test matched foliage direction: badlands={}, jungle={}, "
                        + "live hue gap={}, preview hue gap={}", badlands, jungle, liveGap, previewGap);
    }

    private static boolean closerToOwn(Result own, Result other) {
        return Math.abs(own.throughPortal.hue - own.live.hue)
                < Math.abs(own.throughPortal.hue - other.live.hue);
    }

    private static Result runFixture(ClientGameTestContext context, String biome, int x) {
        var overworld = new PortalOpening("minecraft:overworld", new BlockPos(x, 81, 2), Direction.Axis.X, 2, 3);
        int netherX = x / 8;
        var nether = new PortalOpening("minecraft:the_nether", new BlockPos(netherX, 49, 0), Direction.Axis.X, 2, 3);
        try (var game = context.worldBuilder().create()) {
            var server = game.getServer();
            server.runCommand("forceload add " + (x - 16) + " -32 " + (x + 16) + " 31");
            server.runCommand("execute in minecraft:the_nether run forceload add " + (netherX - 16) + " -16 "
                    + (netherX + 16) + " 16");
            context.waitTicks(32);

            server.runCommand("time set noon");
            server.runCommand("weather clear");
            server.runCommand("fill " + (x - 5) + " 81 -5 " + (x + 6) + " 88 12 minecraft:air");
            server.runCommand("fill " + (x - 5) + " 80 -5 " + (x + 6) + " 80 12 minecraft:stone");
            if (biome.equals("jungle")) {
                server.runCommand("setblock " + (x + 1) + " 80 -18 minecraft:stone");
                server.runCommand("fill " + (x - 3) + " 105 24 " + (x + 5)
                        + " 124 25 minecraft:red_concrete");
            }
            server.runCommand("fillbiome " + (x - 15) + " 76 -15 " + (x + 16) + " 92 16 minecraft:" + biome);
            server.runCommand("fill " + (x - 3) + " 81 8 " + (x + 4) + " 86 9 minecraft:oak_leaves[persistent=true]");
            server.runCommand("execute in minecraft:the_nether run fill " + (netherX - 4) + " 49 -8 "
                    + (netherX + 5) + " 56 5 minecraft:air");
            server.runCommand("execute in minecraft:the_nether run fill " + (netherX - 4) + " 48 -8 "
                    + (netherX + 5) + " 48 5 minecraft:obsidian");
            lightFrame(server, overworld);
            lightFrame(server, nether);
            server.runCommand("tp @a " + (x + 1.0) + " 81 4.0 0 0");
            var leaves = new BlockPos(x + 1, 82, 8);
            var biomeId = Identifier.withDefaultNamespace(biome);
            context.waitFor(client -> client.player != null && client.level.dimension().equals(Level.OVERWORLD)
                    && Math.abs(client.player.getX() - (x + 1.0)) < 0.1 && Math.abs(client.player.getZ() - 4) < 0.1
                    && client.level.getBlockState(leaves).is(Blocks.OAK_LEAVES)
                    && client.level.getNoiseBiome(leaves.getX() >> 2, leaves.getY() >> 2, leaves.getZ() >> 2)
                    .unwrapKey().orElseThrow().identifier().equals(biomeId), 200);
            game.getConnection().waitForChunksRender();
            context.waitTicks(12);
            var live = sampleFoliage(context);
            PortalShowcaseCapture.still(context, "overworld-" + biome + "-live");

            server.runCommand("gamemode survival @a");
            server.runCommand("tp @a " + (x + 1.0) + " 81 2.5 0 0");
            Path folder = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT)
                    .resolve("client-side-portals"));
            Path data = NetherSnapshots.fileFor(folder, nether);
            context.waitFor(client -> client.level.dimension().equals(Level.NETHER) && Files.isRegularFile(data), 360);
            verifyCapture(data, nether, overworld, leaves, biomeId);
            long before = context.computeOnClient(client -> PreviewSession.frameCount());
            server.runCommand("execute in minecraft:the_nether run tp @a " + (netherX + 1.0) + " 49 -2.75 0 0");
            context.waitFor(client -> PreviewSession.isPreparedFor(client.level, nether)
                    && PreviewSession.lastOverworldCompositeIncluded(net.minecraft.core.SectionPos.of(leaves))
                    && PreviewSession.frameCount() > before + 3 && client.player.getZ() < -2
                    && client.gui.screen() == null, 220);
            game.getConnection().waitForChunksRender();
            context.waitTicks(25);
            PortalShowcaseCapture.still(context, "overworld-" + biome + "-through-portal");
            PortalShowcaseCapture.still(context, "overworld-" + biome + "-detached-target",
                    client -> PreviewSession.activeTarget().target());
            var preview = sampleFoliage(context);
            if (biome.equals("jungle")) {
                verifyStationaryDayNight(context, server);
                verifyHighTerrainCoverage(context, server, data, nether, overworld);
                verifyMovingOverworldAperture(context, server, nether);
                verifyIncompleteLandingFallback(context, data, nether, overworld);
            }
            return new Result(live, preview);
        }
    }

    private static void verifyHighTerrainCoverage(ClientGameTestContext context, TestServerContext server, Path data,
                                                  PortalOpening viewer, PortalOpening destination) {
        var high = new BlockPos(destination.corner().getX() + 1, 117, 24);
        var highSection = net.minecraft.core.SectionPos.of(high);
        Codec<PalettedContainer<BlockState>> codec = PalettedContainer.codecRW(BlockState.CODEC,
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
        try {
            if (SnapshotRegion.read(data, viewer, codec).blockState(high)
                    .filter(s -> s.is(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace("red_concrete")))).isEmpty()) {
                throw new AssertionError("Tall landmark did not make it into the departure snapshot");
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        // The flat view is already live. Its narrow aperture does not expose the
        // tall, distant red wall until a quick near-edge tilt.
        if (context.computeOnClient(client -> PreviewSession.isSectionResident(highSection)))
            throw new AssertionError("Cold high-section test was already warmed before the tilt");
        long pending = context.computeOnClient(client -> PreviewSession.pendingCoverageFrameCount());
        long coarseBefore = context.computeOnClient(client -> PreviewSession.coarseOverworldFrameCount());
        long[] nativeAtTilt = {-1};
        double center = viewer.corner().getX() + 1.0;
        server.runCommand("execute in minecraft:the_nether run tp @a " + (center + 0.08) + " 49 -0.32 0 -57");
        context.waitFor(client -> {
            if (client.player == null || client.level.dimension() != Level.NETHER
                    || Math.abs(client.player.getZ() + 0.32) > 0.05 || Math.abs(client.player.getXRot() + 57) > 0.5) {
                return false;
            }
            long nativeFrames = PreviewSession.fineOverworldFrameCount();
            if (nativeAtTilt[0] < 0) nativeAtTilt[0] = nativeFrames;
            if (nativeFrames > nativeAtTilt[0] && !PreviewSession.lastOverworldCompositeIncluded(highSection))
                throw new AssertionError("A tilted fine Overworld preview submitted before its visible saved hillside was resident");
            return nativeFrames > nativeAtTilt[0] && PreviewSession.lastOverworldCompositeIncluded(highSection);
        }, 120);
        if (context.computeOnClient(client -> PreviewSession.pendingCoverageFrameCount()) <= pending
                || context.computeOnClient(client -> PreviewSession.coarseOverworldFrameCount()) <= coarseBefore)
            throw new AssertionError("The cold tilt did not retain actual coarse terrain while native sections loaded");
        PortalShowcaseCapture.still(context, "overworld-tilt-high-terrain-covered");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Cold tilt kept the complete coarse Overworld visible, then showed the higher section on the first fine draw");
    }

    private static void verifyMovingOverworldAperture(ClientGameTestContext context, TestServerContext server,
                                                       PortalOpening nether) {
        // Approach the same saved Overworld wall from both lateral edges. All of
        // these rays hit known captured leaves; a sky hole here is not uncaptured terrain.
        double center = nether.corner().getX() + 1.0;
        double[][] poses = {
                {center - 0.6, -2.45, -10},
                {center + 0.6, -1.75, 14},
                {center - 0.4, -0.65, -19},
                {center + 0.4, -0.40, 23}
        };
        int samples = 0;
        for (double[] pose : poses) {
            long before = context.computeOnClient(client -> PreviewSession.frameCount());
            server.runCommand("execute in minecraft:the_nether run tp @a " + pose[0] + " 49 "
                    + pose[1] + " " + pose[2] + " 0");
            context.waitFor(client -> client.player != null && client.level.dimension() == Level.NETHER
                    && Math.abs(client.player.getX() - pose[0]) < 0.05 && Math.abs(client.player.getZ() - pose[1]) < 0.05
                    && PreviewSession.frameCount() > before + 2, 45);
            samples += sampleFoliage(context).samples;
        }
        PortalShowcaseCapture.still(context, "overworld-jungle-close-grazing-movement");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Nearby moving Nether-to-Overworld aperture retained captured foliage across {} lateral poses: {} pixels",
                poses.length, samples);
    }

    private static void verifyIncompleteLandingFallback(ClientGameTestContext context, Path data,
                                                         PortalOpening viewer, PortalOpening destination) {
        // The live preview has looked south throughout. The same arrival turned
        // north can see saved terrain behind the exit aperture that never meshed.
        Codec<PalettedContainer<BlockState>> codec = PalettedContainer.codecRW(BlockState.CODEC,
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
        var unseenGround = new BlockPos(destination.corner().getX() + 1, 80, -18);
        try {
            if (SnapshotRegion.read(data, viewer, codec).blockState(unseenGround).filter(s -> s.is(Blocks.STONE)).isEmpty()) {
                throw new AssertionError("Expected northern landing terrain was absent from the snapshot");
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        var hidden = net.minecraft.core.SectionPos.of(unseenGround);
        var arrival = new net.minecraft.world.phys.Vec3(destination.corner().getX() + 1, 81, 2.5);
        context.runOnClient(client -> {
            if (PreviewSession.isSectionResident(hidden))
                throw new AssertionError("Fixture unexpectedly meshed the north section behind the aperture");
            var landing = new NetherLanding(arrival, 180, 0);
            if (PreviewSession.preparedNetherFrame(client, landing) != null)
                throw new AssertionError("Full-screen arrival sampled a known incomplete fine Overworld view");
            if (PreviewSession.preparedNetherFrame(client, landing, true) == null)
                throw new AssertionError("Instant arrival could not hold the coherent coarse Overworld view");
        });
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Incomplete Overworld landing kept the native transition instead of freezing a missing terrain section");
    }

    private static void verifyStationaryDayNight(ClientGameTestContext context, TestServerContext server) {
        context.waitFor(client -> PreviewSession.renderedOverworld() != null, 100);
        var initial = context.computeOnClient(client -> PreviewSession.renderedOverworld());
        var position = context.computeOnClient(client -> client.player.position());
        double daylight = detachedBrightness(context);
        server.runCommand("time set midnight");
        context.waitFor(client -> {
            var reading = PreviewSession.renderedOverworld();
            return reading != null && Math.abs(Math.floorMod(reading.clockTime(), 24000) - 18000) < 800
                    && reading.lighting().skyFactor() < initial.lighting().skyFactor() - 0.25;
        }, 120);
        double moonlight = detachedBrightness(context);
        if (moonlight >= daylight * 0.8 || context.computeOnClient(client -> client.level.dimension()) != Level.NETHER
                || context.computeOnClient(client -> client.player.position()).distanceToSqr(position) > 0.001) {
            throw new AssertionError("Stationary Nether aperture did not darken with the actual Overworld clock: noon="
                    + daylight + ", midnight=" + moonlight);
        }
        PortalShowcaseCapture.still(context, "overworld-jungle-midnight-through-portal");
        server.runCommand("time set noon");
        context.waitFor(client -> {
            var reading = PreviewSession.renderedOverworld();
            return reading != null && Math.abs(Math.floorMod(reading.clockTime(), 24000) - 6000) < 800
                    && reading.lighting().skyFactor() > initial.lighting().skyFactor() - 0.05;
        }, 120);
        double restored = detachedBrightness(context);
        if (restored <= moonlight * 1.2)
            throw new AssertionError("Stationary Nether aperture did not brighten again at noon: " + restored);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Stationary Nether-to-Overworld destination followed the integrated clock noon → midnight → noon: "
                        + "detached GPU RGB sums {}, {}, {}", daylight, moonlight, restored);
    }

    private static double detachedBrightness(ClientGameTestContext context) {
        var result = new CompletableFuture<Double>();
        context.runOnClient(client -> Screenshot.takeScreenshot(PreviewSession.activeTarget().target(), image -> {
            try (image) {
                long sum = 0;
                int cx = image.getWidth() / 2, cy = image.getHeight() / 2;
                for (int y = cy - 20; y < cy + 20; y++) {
                    for (int x = cx - 20; x < cx + 20; x++) {
                        int rgb = image.getPixel(x, y);
                        sum += ((rgb >>> 16) & 255) + ((rgb >>> 8) & 255) + (rgb & 255);
                    }
                }
                result.complete((double) sum);
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void lightFrame(TestServerContext server, PortalOpening portal) {
        var p = portal.corner();
        int x = p.getX(), y = p.getY(), z = p.getZ();
        String execute = "execute in " + portal.dimension() + " run ";
        server.runCommand(execute + "fill " + (x - 1) + " " + (y - 1) + " " + z + " " + (x + 2)
                + " " + (y + 3) + " " + z + " minecraft:obsidian");
        server.runCommand(execute + "fill " + x + " " + y + " " + z + " " + (x + 1)
                + " " + (y + 2) + " " + z + " minecraft:air");
        server.runCommand(execute + "setblock " + x + " " + y + " " + z + " minecraft:fire");
    }

    private static void verifyCapture(Path path, PortalOpening viewer, PortalOpening expected,
                                      BlockPos leaves, Identifier biome) {
        Codec<PalettedContainer<BlockState>> codec = PalettedContainer.codecRW(BlockState.CODEC,
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
        try {
            var snapshot = SnapshotRegion.read(path, viewer, codec);
            if (!expected.equals(snapshot.destination()) || snapshot.atmosphere().skybox() != Skybox.OVERWORLD
                    || !biome.equals(snapshot.biomeAt(leaves))
                    || !snapshot.blockState(leaves).orElseThrow().is(Blocks.OAK_LEAVES))
                throw new AssertionError("Overworld capture did not keep the expected biome, sky, and foliage: " + biome);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static Tint sampleFoliage(ClientGameTestContext context) {
        var result = new CompletableFuture<Tint>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                double total = 0;
                int count = 0;
                int cx = image.getWidth() / 2, cy = image.getHeight() / 2;
                for (int y = cy - 32; y <= cy + 32; y++) {
                    for (int x = cx - 32; x <= cx + 32; x++) {
                        if (Math.abs(x - cx) <= 9 || Math.abs(y - cy) <= 9) continue;
                        int rgb = image.getPixel(x, y);
                        int r = (rgb >>> 16) & 255, g = (rgb >>> 8) & 255, b = rgb & 255;
                        // Omit transparent spaces, neutral terrain and purple portal particles.
                        if (Math.max(r, g) < 38 || g <= b + 7) continue;
                        total += (g - r) / (double) (r + g);
                        count++;
                    }
                }
                if (count < 400)
                    throw new AssertionError("Expected visible tinted foliage, sampled only " + count + " pixels");
                result.complete(new Tint(total / count, count));
            } catch (RuntimeException | AssertionError e) {
                result.completeExceptionally(e);
            }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }
}
