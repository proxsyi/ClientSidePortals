package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.NbtIo;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.system.MemoryStack;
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
                profile(context, server, requestedExtent());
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

    private record Extent(int width, int height) {
        @Override public String toString() { return width + "x" + height; }
    }

    private record Sizes(Extent logical, Extent drawable, Extent target, float density) {
    }

    private static Extent requestedExtent() {
        var explicit = System.getProperty("clientSidePortals.testPipPerfExtent");
        if (explicit != null) {
            var parts = explicit.split("x", -1);
            return new Extent(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
        }
        int height = Integer.getInteger("clientSidePortals.testPipPerfHeight");
        // 854 is the nearest even width to the nominal 16:9 480p request (853.33).
        return new Extent(Math.round(height * 16 / 18f) * 2, height);
    }

    private static Sizes sizes(Minecraft client) {
        var window = client.getWindow();
        try (var stack = MemoryStack.stackPush()) {
            var w = stack.mallocInt(1);
            var h = stack.mallocInt(1);
            if (!SDLVideo.SDL_GetWindowSize(window.handle(), w, h))
                throw new AssertionError("SDL did not report the logical window size");
            var drawable = window.queryFramebufferSize();
            var target = client.gameRenderer.mainRenderTarget();
            return new Sizes(new Extent(w.get(0), h.get(0)), new Extent(drawable.width(), drawable.height()),
                    new Extent(target.width, target.height), window.getPixelDensity());
        }
    }

    private static Sizes configureExtent(ClientGameTestContext context, Extent requested) {
        var log = LoggerFactory.getLogger("client_side_portals_test");
        Sizes observed = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            observed = context.computeOnClient(client -> sizes(client));
            if (observed.target().equals(requested)) {
                context.waitTicks(5);
                var settled = context.computeOnClient(client -> sizes(client));
                if (settled.equals(observed)) {
                    log.info("PIP exact render target {} verified: {}", requested, settled);
                    return settled;
                }
                observed = settled;
            }
            // Minecraft's main target can track logical rather than physical drawable
            // pixels. Calibrate against the actual target consumers use, not SDL density.
            var before = observed;
            int logicalW = Math.round((float) requested.width() * before.logical().width() / before.target().width());
            int logicalH = Math.round((float) requested.height() * before.logical().height() / before.target().height());
            log.info("PIP resize {} / 3: observed {}, requesting logical {}x{} for render target {}", attempt, before,
                    logicalW, logicalH, requested);
            context.runOnClient(client -> client.getWindow().setWindowed(logicalW, logicalH));
            context.waitTicks(8);
        }
        observed = context.computeOnClient(client -> sizes(client));
        if (!observed.target().equals(requested))
            throw new AssertionError("PIP requires exact render target " + requested + "; got " + observed);
        context.waitTicks(5);
        requireExtent(context, observed);
        log.info("PIP exact render target {} verified: {}", requested, observed);
        return observed;
    }

    private static void requireExtent(ClientGameTestContext context, Sizes expected) {
        var observed = context.computeOnClient(client -> sizes(client));
        if (!observed.equals(expected))
            throw new AssertionError("PIP size drift: wanted " + expected + "; got " + observed);
    }

    private static void profile(ClientGameTestContext context, TestServerContext server, Extent requested) {
        int width = requested.width(), height = requested.height();
        var chosen = configureExtent(context, requested);
        var expectedDrawable = System.getProperty("clientSidePortals.testPipPerfDrawable");
        if (expectedDrawable != null && !expectedDrawable.equals(chosen.drawable().toString()))
            throw new AssertionError("PIP requires physical drawable " + expectedDrawable + "; got " + chosen);
        var begin = context.computeOnClient(client -> {
            PipPerfCounters.reset();
            if (PipDirtinessAudit.ON) PipDirtinessAudit.reset();
            var start = new Start(System.nanoTime(), PreviewSession.frameCount(), PreviewSession.firstVisibleFallbackFrames());
            AutomaticPreviews.enable(true);
            return start;
        });
        var times = new long[2];
        var mode = "combined-full";
        context.waitFor(client -> {
            if (times[0] == 0 && PreviewSession.frameCount() > begin.rootFrames()) times[0] = System.nanoTime();
            if (times[1] == 0 && proof(LEFT) != null && proof(RIGHT) != null && proof(DEEP) != null)
                times[1] = System.nanoTime();
            return times[0] != 0 && times[1] != 0;
        }, 390);
        requireExtent(context, chosen);
        var log = LoggerFactory.getLogger("client_side_portals_test");
        context.runOnClient(client -> {
            var lookup = PipPerfCounters.lookupReady();
            if (lookup == 0 || lookup > times[0]) throw new AssertionError("Missing cache-lookup completion marker");
            log.info("PIP warmup mode={} render={}x{} drawable={} workers={} request->root-observed={}ms "
                            + "cache-ready->root-observed={}ms request->all-branches-observed={} root-first-fallback-frames={} stats={}",
                    mode, width, height, chosen.drawable(), Runtime.getRuntime().availableProcessors(), millis(times[0] - begin.wall()),
                    millis(times[0] - lookup), millis(times[1] - begin.wall()) + "ms",
                    PreviewSession.firstVisibleFallbackFrames() - begin.fallback(), PipPerfCounters.sample());
        });
        var owner = context.computeOnClient(client -> new PreviewSession.PipBranchProof[]{proof(LEFT), proof(RIGHT), proof(DEEP)});
        expectColors(context, owner);
        context.waitTicks(30);
        requireExtent(context, chosen);
        measureStationary(context, chosen, "initial", requested, owner);
        position(server, OW, -1.5, -47);
        context.waitFor(client -> client.player.getYRot() < -45 && proof(LEFT) == null && proof(RIGHT) != null, 160);
        if (context.computeOnClient(client -> proof(RIGHT).target()) != owner[1].target())
            throw new AssertionError("Turning away from one sibling disturbed the other sibling target");
        var idle = context.computeOnClient(client -> {
            PipPerfCounters.reset();
            if (PipDirtinessAudit.ON) PipDirtinessAudit.reset();
            return PipPerfCounters.sample();
        });
        context.waitTicks(100);
        var parked = context.computeOnClient(client -> PipPerfCounters.sample());
        if (parked.allocations() != 0 || parked.liveBytes() != idle.liveBytes())
            throw new AssertionError("Stationary PIP targets churned offscreen: " + idle + " -> " + parked);
        log.info("PIP retained offscreen sibling at render={} drawable={} 100 idle ticks: before={} after={}",
                requested, chosen.drawable(), idle, parked);
        if (PipDirtinessAudit.ON) {
            var audit = context.computeOnClient(client -> PipDirtinessAudit.summary());
            log.info("PIP dirtiness while parked: {}", audit);
        }

        position(server, OW, -1.5, 0);
        context.waitFor(client -> Math.abs(client.player.getYRot()) < 1
                && proof(LEFT) != null && proof(RIGHT) != null && proof(DEEP) != null, 180);
        var returned = context.computeOnClient(client -> new PreviewSession.PipBranchProof[]{proof(LEFT), proof(RIGHT), proof(DEEP)});
        for (int i = 0; i < owner.length; i++)
            if (owner[i].target() != returned[i].target())
                throw new AssertionError("Return allocated a new attachment for branch " + i);
        expectColors(context, returned);
        context.waitTicks(30);
        measureStationary(context, chosen, "return", requested, returned);
    }

    private static void expectColors(ClientGameTestContext context, PreviewSession.PipBranchProof[] proofs) {
        if (Arrays.stream(colors(context, proofs[0], proofs[1], proofs[2])).anyMatch(n -> n < 20))
            throw new AssertionError("Missing color from one of the same three portal branches");
    }

    private static void measureStationary(ClientGameTestContext context, Sizes chosen, String phase, Extent requested,
                                          PreviewSession.PipBranchProof[] owners) {
        var log = LoggerFactory.getLogger("client_side_portals_test");
        var drawStart = context.computeOnClient(client -> {
            PipPerfCounters.reset();
            if (PipDirtinessAudit.ON) PipDirtinessAudit.reset();
            PreviewTiming.startOrRead();
            return new long[]{PreviewSession.frameCount(), PreviewSession.pipDrawCount()};
        });
        String pacing = FramePacing.measure(context);
        requireExtent(context, chosen);
        context.runOnClient(client -> {
            var samples = PipPerfCounters.sample();
            long rootDraw = PreviewSession.frameCount() - drawStart[0];
            if (rootDraw == 0) throw new AssertionError("No visible root during steady-state sampling");
            if (samples.allocations() != 0) throw new AssertionError("Stationary frame window allocated attachments: " + samples);
            if (proof(LEFT) == null || proof(LEFT).target() != owners[0].target()
                    || proof(RIGHT) == null || proof(RIGHT).target() != owners[1].target()
                    || proof(DEEP) == null || proof(DEEP).target() != owners[2].target())
                throw new AssertionError("Stationary frame window lost the same visible workload");
            log.info("PIP steady phase={} render={} drawable={} workers={} rootSubmissions={} branchRepaints={} "
                            + "wall-clock={} GPU-timer=n/a stats={} CPU-timing={}",
                    phase, requested, chosen.drawable(), Runtime.getRuntime().availableProcessors(), rootDraw,
                    PreviewSession.pipDrawCount() - drawStart[1], pacing, samples, PreviewTiming.startOrRead(true));
            if (PipDirtinessAudit.ON) log.info("PIP dirtiness {}: {}", phase, PipDirtinessAudit.summary());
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
