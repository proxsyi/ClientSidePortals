package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Screenshot;

import java.util.concurrent.CompletableFuture;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.LoggerFactory;

/** Ensures a shader test cannot silently pass against Iris's vanilla fallback. */
@SuppressWarnings("UnstableApiUsage")
public final class IrisShaderActivationTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.testSodiumWithoutShaders")) {
            verifyNoShaders(context);
            return;
        }
        if (!Boolean.getBoolean("clientSidePortals.requireIrisShader")) return;
        final var loader = FabricLoader.getInstance();
        final var iris = loader.getModContainer("iris").orElseThrow(
                () -> new AssertionError("The isolated Iris test profile is missing Iris"));
        final var sodium = loader.getModContainer("sodium").orElseThrow(
                () -> new AssertionError("The isolated Iris test profile is missing Sodium"));
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            String selected = context.computeOnClient(client -> verifyActivePack());
            LoggerFactory.getLogger("client_side_portals_test").info("Shader test active: {} on Iris {} with Sodium {}",
                    selected, iris.getMetadata().getVersion(), sodium.getMetadata().getVersion());
        }
    }

    /** Compare the resolved host aperture with the portal-only framebuffer. */
    static void verifyIsolatedSurface(ClientGameTestContext context, String route) {
        var hostPixels = new CompletableFuture<int[]>();
        var portalPixels = new CompletableFuture<int[]>();
        // The host target also receives the HUD. Its crosshair is not a world shader.
        boolean hideHud = context.computeOnClient(client -> {
            if (client.gui.hud.isHidden()) return false;
            client.gui.hud.toggle();
            return true;
        });
        try {
            context.waitTicks(4);
            context.runOnClient(client -> {
                verifyActivePack();
                var host = client.gameRenderer.mainRenderTarget();
                var target = PreviewSession.activeTarget().target();
                if (target.width != host.width || target.height != host.height)
                    throw new AssertionError("Iris isolation requires matching full-size framebuffers");
                captureCenter(host, hostPixels, usesSyntheticPack());
                captureCenter(target, portalPixels, false);
            });
            context.waitFor(client -> hostPixels.isDone() && portalPixels.isDone(), 100);
        } finally {
            if (hideHud) context.runOnClient(client -> client.gui.hud.toggle());
        }
        int[] host = hostPixels.join(), portal = portalPixels.join();
        int sensitive = 0, preserved = 0;
        for (int i = 0; i < portal.length; i++) {
            int value = portal[i];
            int red = (value >>> 16) & 255, green = (value >>> 8) & 255;
            // The fixture applies a 12% red and 6% green reduction. Ignore
            // near-black pixels on which the effect could not be distinguished.
            if (red < 42 && green < 84) continue;
            sensitive++;
            if (closeRgb(host[i], value)) preserved++;
        }
        if (sensitive < 100 || preserved < sensitive * 0.95)
            throw new AssertionError("Iris final tint changed the " + route
                    + " pane, or no valid isolation sample: " + preserved + "/" + sensitive);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Iris final tint isolated from {} aperture: {}/{} sensitive destination pixels preserved",
                route, preserved, sensitive);
    }

    private static boolean closeRgb(int left, int right) {
        for (int shift = 0; shift <= 16; shift += 8) {
            if (Math.abs(((left >>> shift) & 255) - ((right >>> shift) & 255)) > 2) return false;
        }
        return true;
    }

    private static void captureCenter(RenderTarget target, CompletableFuture<int[]> result, boolean verifyFinalPass) {
        Screenshot.takeScreenshot(target, image -> {
            try (image) {
                int[] colors = new int[25 * 25];
                int cx = image.getWidth() / 2, cy = image.getHeight() / 2, i = 0;
                if (verifyFinalPass) {
                    int marker = image.getPixel(2, cy);
                    int red = (marker >>> 16) & 255, green = (marker >>> 8) & 255, blue = marker & 255;
                    if (red < 175 || blue < 175 || green > 100 || Math.abs(red - blue) > 8)
                        throw new IllegalStateException("Iris final-pass marker missing: " + Integer.toHexString(marker));
                }
                for (int y = cy - 12; y <= cy + 12; y++) {
                    for (int x = cx - 12; x <= cx + 12; x++) colors[i++] = image.getPixel(x, y);
                }
                result.complete(colors);
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
    }

    static void verifyShadowPreflight(ClientGameTestContext context, TestServerContext server,
                                      PortalOpening opening) {
        if (!Boolean.getBoolean("clientSidePortals.measureIrisShadowPreflight")) return;
        var duringShadow = new java.util.concurrent.atomic.AtomicLong();
        context.runOnClient(client -> {
            try {
                var api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                var callback = Class.forName("net.irisshaders.iris.api.v0.IrisShadowRenderCallback");
                Object observer = java.lang.reflect.Proxy.newProxyInstance(callback.getClassLoader(),
                        new Class<?>[]{callback}, (proxy, method, arguments) -> {
                            if ("renderShadow".equals(method.getName()) && IrisRenderBridge.hasPendingShadowPermit())
                                duringShadow.incrementAndGet();
                            return null;
                        });
                api.getMethod("registerShadowRenderCallback", callback).invoke(
                        api.getMethod("getInstance").invoke(null), observer);
            } catch (ReflectiveOperationException | LinkageError failure) {
                throw new AssertionError("Iris shadow observation unavailable", failure);
            }
        });
        var initial = context.computeOnClient(client -> IrisRenderBridge.preflightCounts());
        context.waitFor(client -> IrisRenderBridge.preflightCounts().matched() >= initial.matched() + 8, 260);
        var steady = context.computeOnClient(client -> IrisRenderBridge.preflightCounts());
        long checked = steady.offered() - initial.offered();
        long matched = steady.matched() - initial.matched();
        if (duringShadow.get() < 8 || checked != matched || steady.missed() != initial.missed())
            throw new AssertionError("A steady preflight diverged from actual composition: "
                    + checked + " offered, " + matched + " matched, " + duringShadow.get() + " seen by Iris");
        var failures = verifyMovingPreflight(context, server, opening);
        server.runCommand("tp @a 4.0 82 -6.0 180 -6");
        context.waitFor(client -> Math.abs(client.player.getYRot()) > 175, 100);
        var away = context.computeOnClient(client -> IrisRenderBridge.preflightCounts());
        context.waitTicks(12);
        var afterAway = context.computeOnClient(client -> IrisRenderBridge.preflightCounts());
        if (afterAway.offered() != away.offered() || afterAway.denied() <= away.denied())
            throw new AssertionError("Shadow preflight did not fail open after turning away");
        context.runOnClient(client -> {
            AutomaticPreviews.enable(false);
            PreviewSession.stop();
        });
        try {
            server.runCommand("tp @a 4.0 82 -6.0 0 -6");
            context.waitFor(client -> Math.abs(client.player.getYRot()) < 1, 100);
            var noPreview = context.computeOnClient(client -> IrisRenderBridge.preflightCounts());
            context.waitTicks(12);
            var stock = context.computeOnClient(client -> IrisRenderBridge.preflightCounts());
            if (stock.offered() != noPreview.offered() || stock.denied() <= noPreview.denied())
                throw new AssertionError("Shadow preflight did not fail open without a preview");
        } finally {
            context.runOnClient(client -> AutomaticPreviews.enable(true));
        }
        context.waitFor(client -> PreviewSession.isPreparedFor(client.level, opening)
                && PreviewSession.hidePortalOutline(opening.corner()), 240);
        long attempts = checked + steady.denied() - initial.denied();
        long meanNanos = (steady.probeNanos() - initial.probeNanos()) / Math.max(1, attempts);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Iris shadow preflight (observation only): {} matched from {} stationary permits; actual shadow observed {}; "
                        + "turned-away and no-preview frames denied; stationary mean check {} ns over {} attempts",
                matched, checked, duringShadow.get(), meanNanos, attempts);
        long[] traces = context.computeOnClient(client -> IrisRenderBridge.traceCounts());
        LoggerFactory.getLogger("client_side_portals_test").info("Iris matrix trace bracket: {} entries, {} restores, {} compositions",
                traces[0], traces[1], traces[2]);
        if (traces[0] < 8 || traces[0] != traces[1] || traces[2] < 8)
            throw new AssertionError("Missing runtime Iris shadow entry/restore trace bracket");
        if (!failures.isEmpty()) throw new AssertionError(String.join("; ", failures));
    }

    private static java.util.List<String> verifyMovingPreflight(ClientGameTestContext context, TestServerContext server,
                                              PortalOpening opening) {
        var failures = new java.util.ArrayList<String>();
        var input = context.getInput();
        var beforeStrafe = context.computeOnClient(client -> IrisRenderBridge.motionCounts());
        var initialX = context.computeOnClient(client -> client.player.getX());
        var strafeFrames = context.computeOnClient(client -> PreviewSession.frameCount());
        input.holdKeyFor(options -> options.keyLeft, 12);
        if (Math.abs(context.computeOnClient(client -> client.player.getX()) - initialX) < 0.5
                || context.computeOnClient(client -> PreviewSession.frameCount()) <= strafeFrames)
            throw new AssertionError("Shadow preflight strafe did not move past a composed aperture");
        logExactMotion(context, "strafe", beforeStrafe, failures);
        server.runCommand("tp @a 4.0 82 -6.0 0 -6");
        context.waitFor(client -> client.player.onGround() && Math.abs(client.player.getX() - 4.0) < 0.05
                && PreviewSession.isPreparedFor(client.level, opening), 120);
        var beforeTurn = context.computeOnClient(client -> IrisRenderBridge.motionCounts());
        var turnFrames = context.computeOnClient(client -> PreviewSession.frameCount());
        for (int yaw : new int[]{-12, -8, -4, 0, 4, 8, 12, 8, 4, 0}) {
            context.runOnClient(client -> client.player.setYRot(yaw));
            context.waitTicks(2);
        }
        if (context.computeOnClient(client -> PreviewSession.frameCount()) <= turnFrames)
            throw new AssertionError("Shadow preflight turn did not compose an aperture");
        logExactMotion(context, "turn", beforeTurn, failures);
        return failures;
    }

    private static void logExactMotion(ClientGameTestContext context, String mode,
                                          IrisRenderBridge.PreflightCounts before, java.util.List<String> failures) {
        var after = context.computeOnClient(client -> IrisRenderBridge.motionCounts());
        long offered = after.offered() - before.offered();
        long matched = after.matched() - before.matched();
        long missed = after.missed() - before.missed();
        long denied = after.denied() - before.denied();
        if (matched < 4 || offered != matched || missed != 0)
            failures.add("Changed-pose preflight did not match composition during " + mode
                    + ": offered=" + offered + ", matched=" + matched + ", missed=" + missed + ", denied=" + denied);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Iris shadow preflight {} changed poses: offered={}, matched={}, missed={}, denied={}; mean probe {} ns",
                mode, offered, matched, missed, denied, (after.probeNanos() - before.probeNanos()) / (offered + denied));
    }

    static void verifySildurStockShadow(ClientGameTestContext context, TestServerContext server,
                                        PortalOpening opening) {
        if (!Boolean.getBoolean("clientSidePortals.irisShadowDiagnostic")) return;
        if (!expectedPack().startsWith("Sildur's Enhanced Default"))
            throw new AssertionError("This fixture toggles an option specific to the pinned Sildur pack");
        boolean hideHud = context.computeOnClient(client -> {
            if (client.gui.hud.isHidden()) return false;
            client.gui.hud.toggle();
            return true;
        });
        try {
            context.waitTicks(12);
            if (SodiumQuadTrace.enabled()) {
                context.runOnClient(client -> SodiumQuadTrace.watch(client.level,
                        PortalOpening.at(client.level, opening.corner()).orElseThrow()));
                SodiumQuadTrace.phase(SodiumQuadTrace.Phase.NO_GLASS);
                server.runCommand("setblock 12 85 7 minecraft:stone");
                verifyQuadProvenance(context, SodiumQuadTrace.Phase.NO_GLASS, false);
                SodiumQuadTrace.phase(SodiumQuadTrace.Phase.SAME_SECTION);
            }
            FloorShadow noGlass = floorShadow(context);
            // Stained glass shares the portal's source section but not its opening.
            var glass = new BlockPos(9, 81, 2);
            server.runCommand("fill 9 81 2 10 86 2 minecraft:cyan_stained_glass");
            context.waitFor(client -> client.level.getBlockState(glass).is(Blocks.STAINED_GLASS.cyan()), 100);
            context.waitTicks(24);
            if (SodiumQuadTrace.enabled()) verifyQuadProvenance(context, SodiumQuadTrace.Phase.SAME_SECTION, true);
            FloorShadow preview = floorShadow(context);
            PortalShowcaseCapture.still(context, "sildur-floor-preview");
            context.runOnClient(client -> {
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            if (SodiumQuadTrace.enabled()) {
                SodiumQuadTrace.phase(SodiumQuadTrace.Phase.STOCK_ONLY);
                server.runCommand("setblock 12 85 7 minecraft:air");
                verifyQuadProvenance(context, SodiumQuadTrace.Phase.STOCK_ONLY, true);
            }
            context.waitTicks(16);
            FloorShadow stock = floorShadow(context);
            PortalShowcaseCapture.still(context, "sildur-floor-stock");
            setSildurColoredShadows(context, false);
            FloorShadow shadowOff = floorShadow(context);
            PortalShowcaseCapture.still(context, "sildur-floor-colored-shadow-disabled");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Sildur floor shadows: no-glass {} purple/{} cyan; preview {} purple/{} cyan; "
                            + "stock {} purple/{} cyan; colored shadows off {} purple/{} cyan",
                    noGlass.purple(), noGlass.cyan(), preview.purple(), preview.cyan(), stock.purple(),
                    stock.cyan(), shadowOff.purple(), shadowOff.cyan());
            if (preview.purple() < 150 || stock.purple() < preview.purple() * 0.8
                    || shadowOff.purple() > stock.purple() * 0.2)
                throw new AssertionError("Control did not isolate stock portal from Sildur colored shadows");
            if (preview.cyan() - noGlass.cyan() < 100 || stock.cyan() < preview.cyan() * 0.8
                    || shadowOff.cyan() > stock.cyan() * 0.2)
                throw new AssertionError("Control did not isolate independent stained-glass shadows");
            if (Boolean.getBoolean("clientSidePortals.measureSodiumSplitLineage"))
                verifySplitLineage(context, server, opening);
        } finally {
            SodiumQuadTrace.phase(SodiumQuadTrace.Phase.OFF);
            server.runCommand("fill 9 81 2 10 86 2 minecraft:air");
            if (SodiumQuadTrace.enabled()) server.runCommand("setblock 12 85 7 minecraft:air");
            setSildurColoredShadows(context, true);
            context.runOnClient(client -> {
                AutomaticPreviews.enable(true);
                if (hideHud) client.gui.hud.toggle();
            });
        }
        // Reload retired the old meshes. Wait for the first complete new
        // composition before handing back to the ordinary outline fixture.
        context.waitFor(client -> PreviewSession.isPreparedFor(client.level, opening)
                && PreviewSession.hidePortalOutline(opening.corner()), 240);
    }

    private static void verifySplitLineage(ClientGameTestContext context, TestServerContext server, PortalOpening opening) {
        if (!SodiumQuadTrace.enabled()) throw new AssertionError("Pinned Sodium lineage instrumentation unavailable");
        if (!context.computeOnClient(client -> client.getResourcePackRepository().getSelectedIds()
                .contains("file/csp-split-fixture")))
            throw new AssertionError("Intersecting geometry fixture pack did not load");
        boolean candidate = SodiumShadowIndexCandidate.enabled();
        if (candidate) {
            setSildurColoredShadows(context, true);
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            context.waitFor(client -> PreviewSession.isPreparedFor(client.level, opening)
                    && PreviewSession.hidePortalOutline(opening.corner()), 240);
        }
        context.runOnClient(client -> SodiumQuadTrace.watch(client.level,
                PortalOpening.at(client.level, opening.corner()).orElseThrow()));
        SodiumQuadTrace.phase(SodiumQuadTrace.Phase.SPLIT);
        server.runCommand("setblock 2 83 1 minecraft:purple_stained_glass");
        server.runCommand("setblock 5 83 1 minecraft:purple_stained_glass");
        try {
            context.waitFor(client -> SodiumQuadTrace.indexedSample() != null, 180);
            LoggerFactory.getLogger("client_side_portals_test").info("Sodium split and local index provenance: {}",
                    SodiumQuadTrace.indexedSample());
            if (candidate) verifyShadowIndexCandidate(context, server, opening);
        } finally {
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Sodium split-stage counters: {}", SodiumQuadTrace.splitCounters());
            SodiumQuadTrace.phase(SodiumQuadTrace.Phase.OFF);
            server.runCommand("setblock 2 83 1 minecraft:air");
            server.runCommand("setblock 5 83 1 minecraft:air");
        }
    }

    private static void verifyShadowIndexCandidate(ClientGameTestContext context, TestServerContext server, PortalOpening opening) {
        try {
            context.waitFor(client -> SodiumShadowIndexCandidate.counts().matched() >= 8, 140);
            if (Boolean.getBoolean("clientSidePortals.measureSodiumShadowGlWitness"))
                context.waitFor(client -> SodiumShadowIndexCandidate.witness().exactShadowFrames() >= 4
                        && SodiumShadowIndexCandidate.witness().regularCommands() >= 4, 140);
            var preview = context.computeOnClient(client -> SodiumShadowIndexCandidate.counts());
            if (preview.offered() != preview.matched() || preview.removed() != 96 || preview.retained() != 64
                    || preview.glassKept() != 64)
                throw new AssertionError("Detached CPU candidate did not exactly match intended owners: " + preview);
            boolean live = SodiumShadowIndexCandidate.liveFixture();
            FloorShadow baseline = null, alternate = null;
            if (live) {
                baseline = floorShadow(context);
                PortalShowcaseCapture.still(context, "sildur-split-stock-baseline");
                var initial = context.computeOnClient(client -> SodiumShadowIndexCandidate.liveCounts());
                context.runOnClient(client -> SodiumShadowIndexCandidate.setFixtureSubstitution(true));
                context.waitFor(client -> SodiumShadowIndexCandidate.liveCounts().alternateDraws()
                        >= initial.alternateDraws() + 8, 100);
                alternate = floorShadow(context);
                PortalShowcaseCapture.still(context, "sildur-split-alternate-shadow");
            }
            var beforeStock = context.computeOnClient(client -> {
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
                return SodiumShadowIndexCandidate.counts();
            });
            var alternateBeforeStock = context.computeOnClient(client ->
                    SodiumShadowIndexCandidate.liveCounts().alternateDraws());
            context.waitTicks(16);
            var stock = context.computeOnClient(client -> SodiumShadowIndexCandidate.counts());
            if (stock.offered() != beforeStock.offered() || stock.denied() <= beforeStock.denied())
                throw new AssertionError("Stock-only frame offered an alternate index candidate: " + stock);
            if (live) {
                FloorShadow fallback = floorShadow(context);
                PortalShowcaseCapture.still(context, "sildur-split-preview-off-fallback");
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "OpenGL single-section shadow isolation: baseline {}; alternate {}; fallback {}; state {}",
                        baseline, alternate, fallback, context.computeOnClient(client ->
                                SodiumShadowIndexCandidate.liveCounts()).toString());
                if (baseline.purple() < 150 || alternate.purple() > baseline.purple() * 0.05
                        || baseline.cyan() < 100 || Math.abs(baseline.cyan() - alternate.cyan()) > baseline.cyan() * 0.05
                        || Math.abs(baseline.purple() - fallback.purple()) > baseline.purple() * 0.05
                        || Math.abs(baseline.cyan() - fallback.cyan()) > baseline.cyan() * 0.05
                        || context.computeOnClient(client -> SodiumShadowIndexCandidate.liveCounts().alternateDraws())
                            != alternateBeforeStock)
                    throw new AssertionError("Alternate-index floor color or stock fallback differed from its contract");
                if (Boolean.getBoolean("clientSidePortals.testSodiumShadowLifetime"))
                    verifyLiveLifetime(context, server, opening);
            }
        } finally {
            context.runOnClient(client -> SodiumShadowIndexCandidate.setFixtureSubstitution(false));
            if (Boolean.getBoolean("clientSidePortals.testSodiumShadowLifetime")) {
                context.waitFor(client -> {
                    var count = SodiumShadowIndexCandidate.liveCounts();
                    return count.fencedRetirements() > 0 && count.fencedCompletions() == count.fencedRetirements();
                }, 100);
                var finalLifetime = context.computeOnClient(client -> SodiumShadowIndexCandidate.liveCounts());
                LoggerFactory.getLogger("client_side_portals_test").info("All GL alternate buffers retired after fence: {}", finalLifetime);
            }
            LoggerFactory.getLogger("client_side_portals_test").info("Detached CPU shadow index candidate: {}",
                    context.computeOnClient(client -> SodiumShadowIndexCandidate.counts()).toString());
            LoggerFactory.getLogger("client_side_portals_test").info("Read-only final GL draw witness: {}",
                    context.computeOnClient(client -> SodiumShadowIndexCandidate.witness()).toString());
        }
    }

    private static void verifyLiveLifetime(ClientGameTestContext context, TestServerContext server, PortalOpening opening) {
        var pre = context.computeOnClient(client -> SodiumShadowIndexCandidate.liveCounts());
        context.runOnClient(client -> AutomaticPreviews.enable(true));
        context.waitFor(client -> SodiumShadowIndexCandidate.liveCounts().alternateDraws() > pre.alternateDraws(), 100);
        var beforeMove = context.computeOnClient(client -> SodiumShadowIndexCandidate.liveCounts().alternateDraws());
        context.getInput().holdKeyFor(options -> options.keyLeft, 5);
        context.waitFor(client -> SodiumShadowIndexCandidate.liveCounts().alternateDraws() > beforeMove, 70);
        server.runCommand("tp @a 4.0 82 -6.0 180 -6");
        context.waitFor(client -> Math.abs(client.player.getYRot()) > 175, 100);
        var away = context.computeOnClient(client -> SodiumShadowIndexCandidate.liveCounts());
        context.waitTicks(12);
        if (context.computeOnClient(client -> SodiumShadowIndexCandidate.liveCounts().alternateDraws()) != away.alternateDraws())
            throw new AssertionError("Looking away retained a stale shadow permit");
        server.runCommand("tp @a 4.0 82 -6.0 0 -6");
        context.waitFor(client -> Math.abs(client.player.getYRot()) < 1
                && PreviewSession.isPreparedFor(client.level, opening), 100);
        var beforeRebuild = context.computeOnClient(client -> SodiumShadowIndexCandidate.counts());
        var oldLifetime = context.computeOnClient(client -> SodiumShadowIndexCandidate.liveCounts());
        // A changed translucent source forces genuinely new BSP vertex/index
        // data; an opaque neighbor edit is allowed to reuse the old sorter.
        server.runCommand("setblock 2 83 1 minecraft:air");
        context.waitFor(client -> SodiumShadowIndexCandidate.counts().published() > beforeRebuild.published()
                && SodiumShadowIndexCandidate.liveCounts().alternateDraws() > oldLifetime.alternateDraws()
                && SodiumShadowIndexCandidate.liveCounts().fencedCompletions() > 0, 180);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "GL lifetime fixture observed walking, look-away denial, real section rebuild, and fenced resource replacement");
    }

    private static void verifyNoShaders(ClientGameTestContext context) {
        if (!SodiumShadowIndexCandidate.liveFixture() || irisShaderActive())
            throw new AssertionError("No-shader control must have live fixture armed and shader pack disabled");
        try (var game = context.worldBuilder().create()) {
            var server = game.getServer();
            server.runCommand("fill -6 81 -9 13 89 8 minecraft:air");
            server.runCommand("fill -6 80 -9 13 80 8 minecraft:stone");
            server.runCommand("fill -1 80 2 8 87 2 minecraft:obsidian");
            server.runCommand("fill 0 81 2 7 86 2 minecraft:nether_portal[axis=x]");
            server.runCommand("tp @a 4.0 82 -6.0 0 -6");
            game.getConnection().waitForChunksRender();
            context.waitFor(client -> PortalOpening.at(client.level, new BlockPos(0, 81, 2)).isPresent(), 100);
            context.runOnClient(client -> {
                SodiumQuadTrace.watch(client.level, PortalOpening.at(client.level, new BlockPos(0, 81, 2)).orElseThrow());
                SodiumShadowIndexCandidate.setFixtureSubstitution(true);
            });
            SodiumQuadTrace.phase(SodiumQuadTrace.Phase.SPLIT);
            server.runCommand("fill 9 81 2 10 86 2 minecraft:cyan_stained_glass");
            server.runCommand("setblock 2 83 1 minecraft:purple_stained_glass");
            server.runCommand("setblock 5 83 1 minecraft:purple_stained_glass");
            try {
                context.waitFor(client -> SodiumShadowIndexCandidate.witness().regularCommands() >= 8, 180);
                PortalShowcaseCapture.clip(context, "sodium-shaders-off-original", 12, 1);
                var actual = context.computeOnClient(client -> SodiumShadowIndexCandidate.witness());
                var live = context.computeOnClient(client -> SodiumShadowIndexCandidate.liveCounts());
                if (actual.shadowCommands() != 0 || live.alternateDraws() != 0 || live.fencedRetirements() != 0)
                    throw new AssertionError("No-shader fixture did not keep the original rendering");
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "No-shader direct GL stock control: {}, {}", actual, live);
            } finally {
                context.runOnClient(client -> SodiumShadowIndexCandidate.setFixtureSubstitution(false));
                SodiumQuadTrace.phase(SodiumQuadTrace.Phase.OFF);
            }
        }
    }

    private static void verifyQuadProvenance(ClientGameTestContext context, SodiumQuadTrace.Phase phase,
                                             boolean needsGlass) {
        context.waitFor(client -> {
            var sample = SodiumQuadTrace.sample(phase);
            return sample != null && (needsGlass ? sample.glass() > 0 : sample.glass() == 0);
        }, 180);
        var sample = SodiumQuadTrace.sample(phase);
        if (sample.portal() != 96 || (needsGlass && sample.glass() <= 0))
            throw new AssertionError("Incorrect attributed geometry in " + phase + ": " + sample);
        LoggerFactory.getLogger("client_side_portals_test").info("Sodium staged quad provenance {}: {}", phase, sample);
    }

    private static void setSildurColoredShadows(ClientGameTestContext context, boolean enabled) {
        context.runOnClient(client -> {
            try {
                var iris = Class.forName("net.irisshaders.iris.Iris");
                var options = new java.util.Properties();
                options.setProperty("Colored_Shadows", Boolean.toString(enabled));
                iris.getMethod("queueShaderPackOptionsFromProperties", java.util.Properties.class).invoke(null, options);
                iris.getMethod("reload").invoke(null);
                verifyActivePack();
            } catch (ReflectiveOperationException | LinkageError failure) {
                throw new AssertionError("Could not change the disposable Sildur fixture option", failure);
            }
        });
        context.waitFor(client -> client.gui.screen() == null, 240);
        context.waitTicks(24);
    }

    private record FloorShadow(int purple, int cyan) {}

    private static FloorShadow floorShadow(ClientGameTestContext context) {
        var result = new CompletableFuture<FloorShadow>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int purple = 0, cyan = 0;
                for (int y = image.getHeight() * 77 / 100; y < image.getHeight() * 81 / 100; y++) {
                    for (int x = image.getWidth() * 4 / 100; x < image.getWidth() * 60 / 100; x++) {
                        int color = image.getPixel(x, y);
                        int r = (color >>> 16) & 255, g = (color >>> 8) & 255, b = color & 255;
                        // The South-facing fixture projects increasing world X to screen left.
                        if (x >= image.getWidth() * 35 / 100) {
                            if (b > r + 10 && r > g + 7 && b > g + 22) purple++;
                        } else if (x < image.getWidth() * 16 / 100
                                && g > r + 7 && b > r + 12 && Math.abs(b - g) < 38) {
                            cyan++;
                        }
                    }
                }
                result.complete(new FloorShadow(purple, cyan));
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    static boolean usesSyntheticPack() {
        return "csp-iris-fixture".equals(expectedPack());
    }

    private static String expectedPack() {
        return System.getProperty("clientSidePortals.expectedIrisPack", "csp-iris-fixture");
    }

    private static String verifyActivePack() {
        if (!irisShaderActive())
            throw new AssertionError("Iris fell back to vanilla rendering; check shader compile logs");
        try {
            // Test-only Iris implementation inspection. The production bridge still uses API v0.
            var iris = Class.forName("net.irisshaders.iris.Iris");
            var pack = (String) iris.getMethod("getCurrentPackName").invoke(null);
            if (!expectedPack().equals(pack))
                throw new AssertionError("Expected Iris pack " + expectedPack() + " but found " + pack);
            return pack;
        } catch (ReflectiveOperationException | LinkageError failure) {
            throw new AssertionError("Could not read the tested Iris pack name", failure);
        }
    }

    private static boolean irisShaderActive() {
        // Resolve only for the optional Iris profile. Normal Sodium builds do not load Iris classes.
        try {
            var api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            var instance = api.getMethod("getInstance").invoke(null);
            return Boolean.TRUE.equals(api.getMethod("isShaderPackInUse").invoke(instance));
        } catch (ReflectiveOperationException | LinkageError failure) {
            throw new AssertionError("Could not query the public Iris API v0", failure);
        }
    }
}
