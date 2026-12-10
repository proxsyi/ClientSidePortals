package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.render.PortalCrop;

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
                profile(context, server, profile, requestedExtent());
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

    private static void profile(ClientGameTestContext context, TestServerContext server, String mode, Extent requested) {
        int width = requested.width(), height = requested.height();
        var chosen = configureExtent(context, requested);
        var expectedDrawable = System.getProperty("clientSidePortals.testPipPerfDrawable");
        if (expectedDrawable != null && !expectedDrawable.equals(chosen.drawable().toString()))
            throw new AssertionError("PIP requires physical drawable " + expectedDrawable + "; got " + chosen);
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
        requireExtent(context, chosen);
        var log = LoggerFactory.getLogger("client_side_portals_test");
        context.runOnClient(client -> {
            var lookup = PipPerfCounters.lookupReady();
            if (lookup == 0 || lookup > times[0]) throw new AssertionError("Missing cache-lookup completion marker");
            log.info("PIP warmup mode={} render={}x{} drawable={} workers={} request->root-observed={}ms "
                            + "cache-ready->root-observed={}ms request->all-branches-observed={} root-first-fallback-frames={} stats={}",
                    mode, width, height, chosen.drawable(), Runtime.getRuntime().availableProcessors(), millis(times[0] - begin.wall()),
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
            if (PipDetachedCropWitness.ENABLED) {
                context.waitTicks(35);
                diagnoseDetached(context);
                return;
            }
            boolean crop = Boolean.getBoolean("clientSidePortals.testPipBranchCrop");
            if (!crop) context.runOnClient(client -> logFixtureFootprints(requested));
            var proofFile = System.getProperty("clientSidePortals.testPipCropProof");
            if (proofFile != null) {
                // Publication can precede mesh refinement. Compare the matched static pose
                // only after workers have settled; warmup timings above are still untouched.
                context.waitTicks(35);
                var open = acquireCoverage(context);
                var bytes = context.computeOnClient(client -> attachmentBytes(requested));
                if (crop && bytes >= 8_000_000) throw new AssertionError("Crop did not allocate the smaller real attachments: " + bytes);
                var blocked = proveForeground(context, server, open);
                persistOrCompare(Path.of(proofFile), crop, requested, open, blocked);
            }
        }
        context.waitTicks(30);
        requireExtent(context, chosen);
        var drawStart = context.computeOnClient(client -> {
            PipPerfCounters.reset();
            PreviewTiming.startOrRead();
            return new long[]{PreviewSession.frameCount(), PreviewSession.pipDrawCount()};
        });
        String pacing = FramePacing.measure(context);
        requireExtent(context, chosen);
        context.runOnClient(client -> {
            var samples = PipPerfCounters.sample();
            long rootDraw = PreviewSession.frameCount() - drawStart[0];
            if (rootDraw == 0) throw new AssertionError("No visible root during steady-state sampling");
            if (Boolean.getBoolean("clientSidePortals.testPipBranchCrop") && samples.allocations() != 0)
                throw new AssertionError("Stationary cropped targets churned: " + samples);
            log.info("PIP steady mode={} render={}x{} drawable={} workers={} rootSubmissions={} branchRepaints={} "
                            + "wall-clock={} GPU-timer=n/a stats={} CPU-timing={}",
                    mode, width, height, chosen.drawable(), Runtime.getRuntime().availableProcessors(), rootDraw,
                    PreviewSession.pipDrawCount() - drawStart[1], pacing, samples, PreviewTiming.startOrRead());
        });
    }

    private record Readback(int width, int height, int[] rgba) {}

    private static java.util.concurrent.CompletableFuture<Readback> readDetached(
            com.mojang.blaze3d.pipeline.RenderTarget target) {
        var result = new java.util.concurrent.CompletableFuture<Readback>();
        Screenshot.takeScreenshot(target, image -> {
            try (image) {
                int w = image.getWidth(), h = image.getHeight();
                var color = new int[w * h];
                for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) color[y * w + x] = image.getPixel(x, y);
                result.complete(new Readback(w, h, color));
            } catch (RuntimeException failure) { result.completeExceptionally(failure); }
        });
        return result;
    }

    private static void diagnoseDetached(ClientGameTestContext context) {
        context.runOnClient(client -> PipDetachedCropWitness.request());
        context.waitFor(client -> PipDetachedCropWitness.ready(), 100);
        var pair = context.computeOnClient(client -> PipDetachedCropWitness.take());
        try {
            var full = context.computeOnClient(client -> readDetached(pair.full().target()));
            var crop = context.computeOnClient(client -> readDetached(pair.cropped().target()));
            context.waitFor(client -> full.isDone() && crop.isDone(), 100);
            var expected = full.join();
            var actual = crop.join();
            var origin = pair.crop().source();
            if (expected.width != pair.crop().reference().width() || expected.height != pair.crop().reference().height()
                    || actual.width != origin.extent().width() || actual.height != origin.extent().height())
                throw new AssertionError("Detached crop witness dimensions did not match their exact source lattices");
            int mismatch = 0, differentLime = 0, limePixels = 0, maxChannel = 0;
            // Keep guard out of the diagnostic count; it only protects the touched cells.
            for (int y = 2; y < actual.height - 2; y++) for (int x = 2; x < actual.width - 2; x++) {
                int a = expected.rgba[(y + origin.y()) * expected.width + x + origin.x()];
                int b = actual.rgba[y * actual.width + x];
                if (a != b) {
                    mismatch++;
                    for (int shift = 0; shift <= 16; shift += 8)
                        maxChannel = Math.max(maxChannel, Math.abs((a >>> shift & 255) - (b >>> shift & 255)));
                }
                boolean fullLime = isLime(a), croppedLime = isLime(b);
                if (fullLime || croppedLime) limePixels++;
                if (fullLime != croppedLime) differentLime++;
            }
            if (limePixels < 100) throw new AssertionError("Detached source was blank or lacked the diagnostic marker");
            int area = (actual.width - 4) * (actual.height - 4);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP SAME-ENCODER detached terrain only (before parent): pixels={} exactRGBAChanged={} maxRGBDelta={} limeMarkerChanged={}/{}",
                    area, mismatch, maxChannel, differentLime, limePixels);
            // This result isolates stage; it does not replace the normal strict parity gate.
        } finally {
            context.runOnClient(client -> com.mojang.blaze3d.systems.RenderSystem.queueFencedTask(pair::close));
        }
    }

    private static boolean isLime(int color) {
        int r = color >>> 16 & 255, g = color >>> 8 & 255, b = color & 255;
        return g > 60 && g > b * 1.7 && g > r * 1.35;
    }

    private record Coverage(byte[] classes, int gold, int red, int cyan, int lime) {
        int colors() { return red + cyan + lime; }
    }

    private static long attachmentBytes(Extent root) {
        long bytes = new PortalCrop.Extent(root.width(), root.height()).bytes();
        for (var link : new PortalOpening[]{LEFT, RIGHT, DEEP}) {
            var item = proof(link);
            if (item == null) throw new AssertionError("Missing branch attachment");
            bytes += new PortalCrop.Extent(item.target().width, item.target().height).bytes();
        }
        return bytes;
    }

    private static Coverage acquireCoverage(ClientGameTestContext context) {
        var result = new java.util.concurrent.CompletableFuture<Coverage>();
        context.runOnClient(client -> {
            var left = proof(LEFT);
            var right = proof(RIGHT);
            var deep = proof(DEEP);
            if (left == null || right == null || deep == null)
                throw new AssertionError("Coverage needs the same three visible branches");
            Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
                try (image) {
                    var classes = new byte[image.getWidth() * image.getHeight()];
                    int gold = 0, red = 0, cyan = 0, lime = 0;
                    for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                        int c = image.getPixel(x, y), r = c >>> 16 & 255, g = c >>> 8 & 255, b = c & 255;
                        boolean l = left.mask().containsPixel(x, y), rt = right.mask().containsPixel(x, y);
                        boolean hot = deep.mask().containsPixel(x, y);
                        if (!l && !rt) continue;
                        byte value = 1; // Mask coverage even where color isn't the expected marker.
                        if (r > 85 && g > 70 && r > b * 1.6 && g > b * 1.6 && r < g * 1.7) { gold++; value = 2; }
                        if (l && !rt && hot && g > 60 && g > b * 1.7 && g > r * 1.35) { lime++; value = 5; }
                        if (l && !rt && !hot && r > 60 && r > g * 1.8 && r > b * 1.75) { red++; value = 3; }
                        if (rt && !l && g > 45 && b > 45 && g > r * 1.45 && b > r * 1.45) { cyan++; value = 4; }
                        classes[y * image.getWidth() + x] = value;
                    }
                    result.complete(new Coverage(classes, gold, red, cyan, lime));
                } catch (RuntimeException failure) { result.completeExceptionally(failure); }
            });
        });
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static Coverage proveForeground(ClientGameTestContext context, TestServerContext server, Coverage open) {
        // Player eye is at z=-1.5. The native host sees a close solid blocker at z=-1,
        // clear of snapshot terrain and not part of either detached scene.
        var spot = new BlockPos(0, 152, -1);
        server.runCommand(OW + "setblock 0 152 -1 minecraft:gold_block");
        context.waitFor(client -> client.level.getBlockState(spot).is(net.minecraft.world.level.block.Blocks.GOLD_BLOCK), 80);
        context.waitTicks(20);
        var blocked = acquireCoverage(context);
        if (blocked.gold() - open.gold() < 100 || open.colors() - blocked.colors() < 100)
            throw new AssertionError("Foreground must actually hide branch marker pixels: open="
                    + open.colors() + ", blocked=" + blocked.colors() + ", gold=" + open.gold() + "/" + blocked.gold());
        server.runCommand(OW + "setblock 0 152 -1 minecraft:air");
        context.waitFor(client -> client.level.getBlockState(spot).isAir(), 80);
        return blocked;
    }

    private static void persistOrCompare(Path path, boolean crop, Extent size, Coverage open, Coverage blocked) {
        try {
            int n = Math.multiplyExact(size.width(), size.height());
            if (open.classes().length != n || blocked.classes().length != n) throw new AssertionError("Unexpected coverage extent");
            if (!crop) {
                var combined = new byte[2 * n];
                System.arraycopy(open.classes(), 0, combined, 0, n);
                System.arraycopy(blocked.classes(), 0, combined, n, n);
                Files.write(path, combined, java.nio.file.StandardOpenOption.CREATE_NEW);
            } else {
                var data = Files.readAllBytes(path);
                if (data.length != 2 * n) throw new AssertionError("Unmatched full-view readback size");
                // Save the controlled crop witness even if validation fails. It contains
                // only synthetic fixture class codes, not screen captures or personal data.
                var combined = new byte[2 * n];
                System.arraycopy(open.classes(), 0, combined, 0, n);
                System.arraycopy(blocked.classes(), 0, combined, n, n);
                Files.write(path.resolveSibling(path.getFileName() + ".crop"), combined,
                        java.nio.file.StandardOpenOption.CREATE_NEW);
                int changedBlocker = 0, comparableBlocker = 0;
                for (int at = 0; at < n; at++) {
                    // Branch texture can itself be yellow. Only independently introduced gold marks
                    // that transition from another color provide the foreground-depth witness.
                    boolean knownBlocker = data[n + at] == 2 && data[at] != 2;
                    boolean localBlocker = combined[n + at] == 2 && combined[at] != 2;
                    if (knownBlocker || localBlocker) comparableBlocker++;
                    if (knownBlocker != localBlocker) changedBlocker++;
                }
                if (comparableBlocker < 100) throw new AssertionError("No useful foreground depth witness");
                var failures = new java.util.ArrayList<String>();
                if (changedBlocker != 0) failures.add("foreground delta " + changedBlocker + "/" + comparableBlocker);
                for (int phase = 0; phase < 2; phase++) {
                    var ours = phase == 0 ? open.classes() : blocked.classes();
                    int painted = 0, changed = 0, maskMismatch = 0;
                    var classChanges = new int[6];
                    for (int at = 0; at < n; at++) {
                        int known = data[phase * n + at], now = ours[at];
                        if ((known == 0) != (now == 0)) maskMismatch++;
                        if (known >= 3 || now >= 3) {
                            painted++;
                            if (known != now) { changed++; classChanges[known]++; }
                        }
                    }
                    if (maskMismatch != 0 || painted == 0 || changed > painted * .02)
                        failures.add("phase=" + phase + " mask=" + maskMismatch + " markers=" + changed + "/" + painted);
                    LoggerFactory.getLogger("client_side_portals_test").info(
                            "PIP crop readback phase={} aperture mask={} foreground delta={}/{} marker changes={}/{} from class={}",
                            phase, maskMismatch, changedBlocker, comparableBlocker, changed, painted, Arrays.toString(classChanges));
                }
                if (!failures.isEmpty()) throw new AssertionError("PIP crop readback mismatch " + failures);
            }
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private static void logFixtureFootprints(Extent root) {
        // This fixture is all screen-sampled parallel Nether windows. The root mask
        // can map to their full-view texture here, but is NOT a safe general End/
        // projective ancestor source extent. Match existing per-window densities.
        var log = LoggerFactory.getLogger("client_side_portals_test");
        long current = 0, candidate = 0;
        for (var link : new PortalOpening[]{LEFT, RIGHT, DEEP}) {
            var item = proof(link);
            if (item == null) throw new AssertionError("Benchmark lost a visible branch");
            var bounds = item.mask().coverage();
            var extent = new PortalCrop.Extent(item.target().width, item.target().height);
            double sx = extent.width() / (double) root.width();
            double sy = extent.height() / (double) root.height();
            var source = new PortalCrop.Bounds(bounds.left() * sx, bounds.top() * sy,
                    bounds.right() * sx, bounds.bottom() * sy);
            var preview = PortalCrop.plan(extent, source, new PortalCrop.Evidence(true, true, true), 2, 2, null);
            if (preview.plan() == null) throw new AssertionError("Visible branch has no source footprint");
            current += extent.bytes();
            candidate += preview.plan().raster().bytes();
            log.info("PIP crop estimate depth={} rootMask={} oldSource={} candidateSource={} oldBytes={} candidateBytes={}",
                    item.depth(), bounds, extent, preview.plan().source(), extent.bytes(), preview.plan().raster().bytes());
        }
        long rootBytes = new PortalCrop.Extent(root.width(), root.height()).bytes();
        log.info("PIP crop estimate same branches/pre-existing density, current attachments={} candidate={} estimated savings={} bytes (not allocated)",
                rootBytes + current, rootBytes + candidate, current - candidate);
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
