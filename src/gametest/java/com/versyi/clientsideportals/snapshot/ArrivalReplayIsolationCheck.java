package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.transition.PortalTransitions;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.concurrent.CompletableFuture;

/** Same-world feature-off baseline for a stale distant silhouette after a real portal return. */
@SuppressWarnings("UnstableApiUsage")
final class ArrivalReplayIsolationCheck implements AutoCloseable {
    private static final String SNAPSHOT_ARRIVAL = "clientSidePortals.testSnapshotArrival";
    // Move the matched pose into chunk row 1 so Sodium can load row 7 as a
    // required meshing neighbor for our distant row-6 silhouette.
    private static final Vec3 SCENE_POSITION = new Vec3(39.5, 81, 23.5);
    private static final Path EVIDENCE = Path.of("arrival-replay-evidence").toAbsolutePath();
    private static final String LIVE = "minecraft:cyan_concrete";
    private static final String STALE = "minecraft:red_concrete";
    // The integrated server's 8-chunk setting did not deliver row 7 in this fixture.
    // Keep the silhouette distant but make it an actual resident row-6 snapshot payload.
    private static final BlockPos HILL_CHECK = new BlockPos(47, 100, 104);
    private static final BlockPos CROWN_CHECK = new BlockPos(24, 97, 108);
    private final ClientGameTestContext context;
    private final int oldDistance;
    private final double oldFade;
    private final boolean oldBob;
    private final Frame baseline;
    private final Frame stale;

    private ArrivalReplayIsolationCheck(ClientGameTestContext context, int oldDistance, double oldFade, boolean oldBob,
                                        Frame baseline, Frame stale) {
        this.context = context;
        this.oldDistance = oldDistance;
        this.oldFade = oldFade;
        this.oldBob = oldBob;
        this.baseline = baseline;
        this.stale = stale;
    }

    static ArrivalReplayIsolationCheck prepare(ClientGameTestContext context, TestServerContext server) {
        int oldDistance = context.computeOnClient(client -> client.options.renderDistance().get());
        double oldFade = context.computeOnClient(client -> client.options.chunkSectionFadeInTime().get());
        boolean oldBob = context.computeOnClient(client -> client.options.bobView().get());
        context.runOnClient(client -> {
            client.options.bobView().set(true);
            client.options.renderDistance().set(8);
            client.options.chunkSectionFadeInTime().set(0.0);
        });
        String prior = System.getProperty(SNAPSHOT_ARRIVAL);
        try {
            System.setProperty(SNAPSHOT_ARRIVAL, "false");
            server.runCommand("gamerule minecraft:advance_time false");
            server.runCommand("gamerule minecraft:advance_weather false");
            server.runCommand("time set noon");
            server.runCommand("weather clear");
            // The distant wall mimics a stepped edge and separate crown; the
            // small stable platform keeps camera height identical on both passes.
            server.runCommand("forceload add 16 96 64 111");
            server.runCommand("fill 38 80 22 41 80 25 minecraft:smooth_stone");
            moveToControlPose(context, server);
            context.waitTicks(24);
            long snapshotBefore = context.computeOnClient(client -> PortalTransitions.snapshotFrameCount());
            fillMarker(server, LIVE);
            Frame baseline = settledFrame(context, LIVE, "01-live-feature-off.png");
            fillMarker(server, STALE);
            Frame stale = settledFrame(context, STALE, "02-stale-positive-control.png");
            if (context.computeOnClient(client -> PortalTransitions.snapshotFrameCount()) != snapshotBefore)
                throw new AssertionError("Feature-off control unexpectedly drew an arrival snapshot");
            return new ArrivalReplayIsolationCheck(context, oldDistance, oldFade, oldBob, baseline, stale);
        } catch (RuntimeException | Error failure) {
            restoreOptions(context, oldDistance, oldFade, oldBob);
            throw failure;
        } finally {
            if (prior == null) System.clearProperty(SNAPSHOT_ARRIVAL);
            else System.setProperty(SNAPSHOT_ARRIVAL, prior);
        }
    }

    void updateLiveAfterDeparting(TestServerContext server, Path cache, PortalOpening viewer) {
        var codec = context.computeOnClient(client ->
                PalettedContainerFactory.create(client.level.registryAccess()).blockStatesContainerCodec());
        try {
            var saved = SnapshotRegion.read(NetherSnapshots.fileFor(cache, viewer), viewer, codec);
            for (BlockPos marker : new BlockPos[]{HILL_CHECK, CROWN_CHECK}) {
                String identity = saved.blockState(marker)
                        .map(state -> BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString()).orElse("<not loaded>");
                if (!STALE.equals(identity))
                    throw new AssertionError("Stale marker did not enter the cached scene at " + marker + ": " + identity);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        fillMarker(server, LIVE);
    }

    void verifyAfterReturn(ClientGameTestContext context, TestServerContext server) {
        moveToControlPose(context, server);
        long lastSnapshotFrame = context.computeOnClient(client -> PortalTransitions.snapshotFrameCount());
        Frame immediate = settledFrame(context, LIVE, "03-live-just-after-handoff.png");
        context.waitTicks(80); // longer than the full 2.5 s hold and 750 ms blend cap
        Frame after = settledFrame(context, LIVE, "04-live-after-settle.png");
        if (context.computeOnClient(client -> PortalTransitions.snapshotFrameCount()) != lastSnapshotFrame)
            throw new AssertionError("Arrival terrain was redrawn after the handoff had already completed");
        compare(immediate);
        compare(after);
    }

    private void compare(Frame actual) {
        if (actual.width != baseline.width || actual.height != baseline.height
                || !actual.pose.equals(baseline.pose) || !stale.pose.equals(baseline.pose))
            throw new AssertionError("Feature-off and post-handoff frames used different camera or render distance");
        int differingControl = 0, liveLike = 0, staleLike = 0, maxControlDifference = 0;
        for (int i = 0; i < baseline.colors.length; i++) {
            int livePixel = baseline.colors[i], stalePixel = stale.colors[i], shownPixel = actual.colors[i];
            int controlDifference = distance(livePixel, stalePixel);
            maxControlDifference = Math.max(maxControlDifference, controlDifference);
            if (controlDifference < 38) continue; // exclude unrelated sky, HUD and terrain
            differingControl++;
            if (distance(shownPixel, livePixel) <= 12) liveLike++;
            if (distance(shownPixel, stalePixel) <= 12) staleLike++;
        }
        if (differingControl < 100 || liveLike * 100 < differingControl * 95 || staleLike * 100 > differingControl)
            throw new AssertionError("Far silhouette replay or insensitive control: " + liveLike + " live, "
                    + staleLike + " stale of " + differingControl + " control pixels, max control distance "
                    + maxControlDifference + "; see " + EVIDENCE);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Settled arrival vs matched feature-off frame: {} / {} changed silhouette pixels matched live; {} matched stale",
                liveLike, differingControl, staleLike);
    }

    @Override public void close() {
        restoreOptions(context, oldDistance, oldFade, oldBob);
    }

    private static void restoreOptions(ClientGameTestContext context, int distance, double fade, boolean bob) {
        context.runOnClient(client -> {
            client.options.renderDistance().set(distance);
            client.options.chunkSectionFadeInTime().set(fade);
            client.options.bobView().set(bob);
        });
    }

    private static void moveToControlPose(ClientGameTestContext context, TestServerContext server) {
        server.runCommand("execute in minecraft:overworld run tp @a " + SCENE_POSITION.x + " "
                + SCENE_POSITION.y + " " + SCENE_POSITION.z + " 0 0"); // aperture behind the camera
        context.waitFor(client -> client.player != null && client.player.position().distanceToSqr(SCENE_POSITION) < 1e-6
                && client.player.getYRot() == 0 && client.player.getXRot() == 0
                && client.options.getEffectiveRenderDistance() == 8 && client.gui.screen() == null, 100);
    }

    private static void fillMarker(TestServerContext server, String color) {
        for (String volume : new String[]{"31 81 104 57 92 104", "37 93 104 57 98 104", "44 99 104 57 104 104",
                "56 105 104 57 107 104", "22 96 108 28 101 108", "24 92 108 25 95 108"}) {
            server.runCommand("execute in minecraft:overworld run fill " + volume + " " + color);
        }
    }

    private static boolean markerArrived(net.minecraft.client.Minecraft client, BlockPos marker, String block) {
        var level = client.level;
        if (level == null) return false;
        // Sodium ChunkTracker requires the central column plus all eight
        // neighbors, even if the marker's own block packet already arrived.
        int cx = marker.getX() >> 4, cz = marker.getZ() >> 4;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (!level.hasChunk(cx + dx, cz + dz)) return false;
            }
        }
        return block.equals(BuiltInRegistries.BLOCK.getKey(level.getBlockState(marker).getBlock()).toString());
    }

    private static Frame settledFrame(ClientGameTestContext context, String expected, String filename) {
        Path output = EVIDENCE.resolve(filename);
        try {
            Files.createDirectories(EVIDENCE);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        context.waitFor(client -> markerArrived(client, HILL_CHECK, expected)
                && markerArrived(client, CROWN_CHECK, expected), 180);
        context.waitFor(client -> client.levelRenderer.hasRenderedAllSections(), 180);
        context.waitTicks(8); // let camera interpolation and visual effects stabilize
        var result = new CompletableFuture<Frame>();
        context.runOnClient(client -> {
            var camera = client.gameRenderer.mainCamera();
            var pose = new Pose(camera.position(), camera.yRot(), camera.xRot(), client.options.getEffectiveRenderDistance());
            Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
                try (image) {
                    int width = image.getWidth(), height = image.getHeight();
                    int left = width / 5, right = width * 4 / 5, top = height / 8, bottom = height * 11 / 20;
                    int[] colors = new int[(right - left) * (bottom - top)];
                    int index = 0;
                    for (int y = top; y < bottom; y++) {
                        for (int x = left; x < right; x++) colors[index++] = image.getPixel(x, y);
                    }
                    image.writeToFile(output);
                    result.complete(new Frame(width, height, pose, colors));
                } catch (IOException failure) {
                    result.completeExceptionally(failure);
                }
            });
        });
        context.waitFor(client -> result.isDone(), 100);
        var frame = result.join();
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Saved matched arrival probe {} at {}", output, frame.pose);
        return frame;
    }

    private static int distance(int a, int b) {
        return Math.abs((a >>> 16 & 255) - (b >>> 16 & 255))
                + Math.abs((a >>> 8 & 255) - (b >>> 8 & 255)) + Math.abs((a & 255) - (b & 255));
    }

    private record Pose(Vec3 eye, float yaw, float pitch, int renderDistance) {}
    private record Frame(int width, int height, Pose pose, int[] colors) {}
}
