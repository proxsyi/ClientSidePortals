package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.NbtIo;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Two disjoint child windows and a deeper child through one, in a disposable scoped topology. */
@SuppressWarnings("UnstableApiUsage")
public final class PipBranchTest implements FabricClientGameTest {
    private static final String OW = "execute in minecraft:overworld run ";
    private static final String N = "execute in minecraft:the_nether run ";

    private static final PortalOpening ROOT = ow(-8, 0, 16), LAND = nether(-8, 0, 16);
    private static final PortalOpening LEFT = nether(-7, 8, 4), RIGHT = nether(3, 8, 4);
    private static final PortalOpening LEFT_LAND = ow(-8, 16, 4), RIGHT_LAND = ow(24, 16, 4);
    private static final PortalOpening DEEP = ow(-10, 20, 5), DEEP_LAND = nether(-10, 40, 5);

    @Override public void runTest(ClientGameTestContext context) {
        var profile = System.getProperty("clientSidePortals.testPipPerf");
        if (profile == null && !Boolean.getBoolean("clientSidePortals.testPipBranches")) return;
        int height = profile == null ? 0 : Integer.getInteger("clientSidePortals.testPipPerfHeight");
        var builder = context.worldBuilder();
        if (profile != null) builder.adjustSettings(state -> state.setSeed("609846234788765"));
        try (var world = builder.create()) {
            var server = world.getServer();
            var cache = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            context.runOnClient(client -> {
                if (client.options.getSoundSourceVolume(SoundSource.MASTER) != 0f)
                    throw new AssertionError("Branch fixture audio must be muted");
                client.options.fovEffectScale().set(0d);
                client.options.bobView().set(false);
                if (profile != null) {
                    var window = client.getWindow();
                    int width = Math.round(height * 16 / 18f) * 2;
                    window.setWindowed(Math.round(width / window.getPixelDensity()),
                            Math.round(height / window.getPixelDensity()));
                    client.options.enableVsync().set(false);
                    client.options.framerateLimit().set(260);
                }
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            server.runCommand("gamemode creative @a");
            server.runCommand("gamerule minecraft:advance_time false");
            server.runCommand("gamerule minecraft:advance_weather false");
            server.runCommand(OW + "weather clear");
            server.runCommand(OW + "time set noon");
            server.runCommand(OW + "forceload add -32 -16 47 63");
            server.runCommand(N + "forceload add -32 -16 31 63");
            context.waitTicks(42);
            for (int y = 135; y <= 159; y += 6) {
                server.runCommand(N + "fill -24 " + y + " -16 23 " + (y + 5) + " 63 minecraft:air");
                server.runCommand(OW + "fill -24 " + y + " -16 47 " + (y + 5) + " 47 minecraft:air");
            }
            for (var aperture : new PortalOpening[] {ROOT, LAND, LEFT, RIGHT, LEFT_LAND, RIGHT_LAND, DEEP, DEEP_LAND})
                fillPortal(server, aperture);
            marker(server, OW, "red_concrete", -15, 24, -4);
            marker(server, OW, "cyan_concrete", 24, 24, 41);
            marker(server, N, "lime_concrete", -18, 48, -3);
            server.runCommand(N + "fill -18 150 47 -3 150 47 minecraft:light[level=15]");
            capture(context, world.getConnection()::waitForChunksRender, server, cache, ROOT, LAND, 4);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, LEFT, LEFT_LAND, 18);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, RIGHT, RIGHT_LAND, 18);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, DEEP, DEEP_LAND, 44);
            position(server, OW, -1.5, 0);
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                    && client.gui.screen() == null && Math.abs(client.player.getZ() + 1.5) < .03, 240);
            if (profile != null) {
                profile(context, profile, height);
                return;
            }
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            try {
                context.waitFor(client -> proof(LEFT) != null && proof(RIGHT) != null && proof(DEEP) != null, 390);
            } catch (AssertionError timeout) {
                throw new AssertionError(context.computeOnClient(client -> "Branch proof missing: "
                        + PreviewSession.pipBranchProofs() + ", " + PreviewSession.pipStageSummary()), timeout);
            }
            var left = context.computeOnClient(client -> proof(LEFT));
            var right = context.computeOnClient(client -> proof(RIGHT));
            var deep = context.computeOnClient(client -> proof(DEEP));
            if (left.depth() != 2 || right.depth() != 2 || deep.depth() != 3
                    || left.target() == right.target() || deep.target() == left.target())
                throw new AssertionError("Expected two independent siblings and their deeper child");
            var readback = colors(context, left, right, deep);
            if (Arrays.stream(readback).anyMatch(number -> number < 20))
                throw new AssertionError("Missing red/cyan/lime in its own root polygon: " + Arrays.toString(readback));
            position(server, OW, -1.5, -47);
            context.waitFor(client -> client.player.getYRot() < -45 && proof(LEFT) == null && proof(RIGHT) != null, 160);
            var rightOnly = context.computeOnClient(client -> proof(RIGHT));
            if (rightOnly.target() != right.target())
                throw new AssertionError("An offscreen sibling forced the visible branch to reload");
            var rightPixels = colors(context, null, rightOnly, null)[1];
            if (rightPixels < 20) throw new AssertionError("Visible remaining sibling went blank: " + rightPixels);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP branches painted left/right/deeper in disjoint host polygons {}, surviving sibling pixels={}",
                    Arrays.toString(readback), rightPixels);
        }
    }

    private record Start(long wall, long rootFrames, long fallback) {}

    private static void profile(ClientGameTestContext context, String mode, int height) {
        // 854 is the nearest even width to the nominal 16:9 480p request (853.33).
        int width = Math.round(height * 16 / 18f) * 2;
        context.waitFor(client -> {
            var actual = client.gameRenderer.mainRenderTarget();
            return actual.width == width && actual.height == height;
        }, 60);
        var begin = context.computeOnClient(client -> {
            PipPerfCounters.reset();
            var start = new Start(System.nanoTime(), PreviewSession.frameCount(), PreviewSession.firstVisibleFallbackFrames());
            AutomaticPreviews.enable(true);
            return start;
        });
        var times = new long[2];
        boolean branching = mode.equals("branch");
        context.waitFor(client -> {
            if (times[0] == 0 && PreviewSession.frameCount() > begin.rootFrames()) times[0] = System.nanoTime();
            if (branching && times[1] == 0 && proof(LEFT) != null && proof(RIGHT) != null && proof(DEEP) != null)
                times[1] = System.nanoTime();
            return times[0] != 0 && (!branching || times[1] != 0);
        }, 390);
        var log = LoggerFactory.getLogger("client_side_portals_test");
        context.runOnClient(client -> {
            var lookup = PipPerfCounters.lookupReady();
            if (lookup == 0 || lookup > times[0]) throw new AssertionError("Missing cache-lookup completion marker");
            log.info("PIP warmup mode={} size={}x{} workers={} request->root-observed={}ms "
                            + "cache-ready->root-observed={}ms request->all-branches-observed={} root-first-fallback-frames={} stats={}",
                    mode, width, height, Runtime.getRuntime().availableProcessors(), millis(times[0] - begin.wall()),
                    millis(times[0] - lookup), branching ? millis(times[1] - begin.wall()) + "ms" : "n/a",
                    PreviewSession.firstVisibleFallbackFrames() - begin.fallback(), PipPerfCounters.sample());
        });
        if (branching) {
            var left = context.computeOnClient(client -> proof(LEFT));
            var right = context.computeOnClient(client -> proof(RIGHT));
            var deep = context.computeOnClient(client -> proof(DEEP));
            // The smallest view can resolve fewer pixels; still require actual colors.
            int minimum = height <= 480 ? 5 : 20;
            if (Arrays.stream(colors(context, left, right, deep)).anyMatch(n -> n < minimum))
                throw new AssertionError("PIP recorded coverage without valid branch pixels");
        }
        context.waitTicks(30);
        var drawStart = context.computeOnClient(client -> {
            PipPerfCounters.reset();
            PreviewTiming.startOrRead();
            return new long[]{PreviewSession.frameCount(), PreviewSession.pipDrawCount()};
        });
        String pacing = FramePacing.measure(context);
        context.runOnClient(client -> {
            var samples = PipPerfCounters.sample();
            long rootDraw = PreviewSession.frameCount() - drawStart[0];
            if (rootDraw == 0) throw new AssertionError("No visible root during steady-state sampling");
            log.info("PIP steady mode={} pixels={}x{} workers={} rootSubmissions={} branchRepaints={} "
                            + "wall-clock={} GPU-timer=n/a stats={} CPU-timing={}",
                    mode, width, height, Runtime.getRuntime().availableProcessors(), rootDraw,
                    PreviewSession.pipDrawCount() - drawStart[1], pacing, samples, PreviewTiming.startOrRead());
        });
    }

    private static double millis(long nanos) { return Math.round(nanos / 1_000.0) / 1_000.0; }

    private static PreviewSession.PipBranchProof proof(PortalOpening opening) {
        return PreviewSession.pipBranchProofs().stream().filter(item -> opening.equals(item.opening())).findFirst().orElse(null);
    }

    private static int[] colors(ClientGameTestContext context, PreviewSession.PipBranchProof left,
            PreviewSession.PipBranchProof right, PreviewSession.PipBranchProof deep) {
        var result = new java.util.concurrent.CompletableFuture<int[]>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                var counts = new int[3];
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    int c = image.getPixel(x, y), r = c >>> 16 & 255, g = c >>> 8 & 255, b = c & 255;
                    boolean hot = deep != null && deep.mask().containsPixel(x, y);
                    boolean l = left != null && left.mask().containsPixel(x, y);
                    boolean rt = right != null && right.mask().containsPixel(x, y);
                    if (l && !rt && hot && g > 60 && g > b * 1.7 && g > r * 1.35) counts[2]++;
                    if (l && !rt && !hot && r > 60 && r > g * 1.8 && r > b * 1.75) counts[0]++;
                    if (rt && !l && g > 45 && b > 45 && g > r * 1.45 && b > r * 1.45) counts[1]++;
                }
                result.complete(counts);
            } catch (RuntimeException failure) { result.completeExceptionally(failure); }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void capture(ClientGameTestContext context, Runnable waitForChunks, TestServerContext server, Path cache,
                                PortalOpening viewer, PortalOpening destination, int z) {
        position(server, destination.dimension().equals("minecraft:overworld") ? OW : N, z, 0);
        context.waitFor(client -> client.level.dimension().identifier().toString().equals(destination.dimension())
                && client.gui.screen() == null && Math.abs(client.player.getZ() - z) < .03
                && PortalOpening.at(client.level, destination.corner()).filter(destination::equals).isPresent(), 240);
        waitForChunks.run();
        var root = context.computeOnClient(client -> NetherSnapshots.encodeRegion(
                NetherSnapshots.capture(client.level, client.player.chunkPosition(), client.player.getEyePosition(), 1)));
        root.put("viewer", viewer.toTag());
        root.put("destination", destination.toTag());
        var file = NetherSnapshots.fileFor(cache, viewer);
        try {
            Files.createDirectories(file.getParent());
            NbtIo.writeCompressed(root, file);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private static void position(TestServerContext server, String dimension, double z, float yaw) {
        server.runCommand(dimension + "tp @a 0.0 151 " + z + " " + yaw + " 0");
        server.runOnServer(instance -> {
            var player = instance.getPlayerList().getPlayers().getFirst();
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
        });
    }

    private static void marker(TestServerContext server, String dimension, String block, int x0, int z, int x1) {
        server.runCommand(dimension + "fill " + x0 + " 145 " + z + " " + x1 + " 158 " + z + " minecraft:" + block);
    }

    private static void fillPortal(TestServerContext server, PortalOpening portal) {
        var p = portal.corner();
        var dimension = portal.dimension().equals("minecraft:overworld") ? OW : N;
        server.runCommand(dimension + "fill " + p.getX() + " " + p.getY() + " " + p.getZ() + " "
                + (p.getX() + portal.width() - 1) + " " + (p.getY() + portal.height() - 1) + " " + p.getZ()
                + " minecraft:nether_portal[axis=x]");
    }

    private static PortalOpening ow(int x, int z, int width) { return opening("minecraft:overworld", x, z, width); }
    private static PortalOpening nether(int x, int z, int width) { return opening("minecraft:the_nether", x, z, width); }
    private static PortalOpening opening(String dimension, int x, int z, int width) {
        return new PortalOpening(dimension, new BlockPos(x, 145, z), Direction.Axis.X, width, 14);
    }

}
