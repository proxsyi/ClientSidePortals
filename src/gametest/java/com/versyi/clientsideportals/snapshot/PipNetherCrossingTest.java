package com.versyi.clientsideportals.snapshot;
import com.versyi.clientsideportals.transition.PortalTransitions;
import com.versyi.clientsideportals.pip.PortalPixelPolicy;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;


import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CompletableFuture;


/** Native Nether outer and two distinct nested links, all taught by actual stock transfers. */
@SuppressWarnings("UnstableApiUsage")
public final class PipNetherCrossingTest implements FabricClientGameTest {
    private static final String N = "execute in minecraft:the_nether run ";
    private static final String OW = "execute in minecraft:overworld run ";
    private static final boolean TIMED = Boolean.getBoolean("clientSidePortals.testPipNetherTimed");
    private static final int REAL_DELAY_TICKS = 30;
    private static final String HOLD_SCENE = "clientSidePortals.testHoldCreativeArrivalScene";
    private static final boolean RELINK = Boolean.getBoolean("clientSidePortals.testPipNetherRelink");
    private static final int OUTER_Y = RELINK ? 85 : 65;
    private static final PortalOpening OUTER = opening("minecraft:overworld", 62, OUTER_Y, 2);
    private static final PortalOpening LANDING = opening("minecraft:the_nether", 6, 65, 0);
    private static final PortalOpening CHILD = opening("minecraft:the_nether", 6, 65, 8);
    private static final PortalOpening CHILD_EXIT = opening("minecraft:overworld", 62, 65, 68);
    private static final PortalOpening DEEP = opening("minecraft:overworld", 62, 65, 85);
    private static final PortalOpening DEEP_EXIT = opening("minecraft:the_nether", 6, 92, 12);
    private static final BlockPos LIME = new BlockPos(8, 95, 16);

    @Override public void runTest(ClientGameTestContext context) {
        if (!Boolean.getBoolean("clientSidePortals.testPipNetherHandoff")) return;
        var watch = new Watch();
        LevelRenderEvents.END_MAIN.register(render -> watch.observe(Minecraft.getInstance(), render));
        boolean stale = Boolean.getBoolean("clientSidePortals.testPipNetherStale");
        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            var cache = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            context.runOnClient(client -> {
                if (client.options.getSoundSourceVolume(SoundSource.MASTER) != 0f) throw new AssertionError("Not muted");
                client.options.fovEffectScale().set(0d);
                client.options.bobView().set(false);
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            server.runCommand("gamemode creative @a");
            server.runCommand("gamerule minecraft:advance_time false");
            server.runCommand("gamerule minecraft:advance_weather false");
            server.runCommand(OW + "time set noon");
            server.runCommand(OW + "weather clear");
            server.runCommand(OW + "forceload add 48 -16 79 111");
            server.runCommand(N + "forceload add 0 -16 15 31");
            context.waitTicks(38);
            server.runCommand(OW + "fill 55 " + OUTER_Y + " -9 74 " + (OUTER_Y + 12) + " 16 minecraft:air");
            server.runCommand(OW + "fill 55 " + (OUTER_Y - 1) + " -9 74 " + (OUTER_Y - 1) + " 16 minecraft:stone");
            server.runCommand(OW + "fill 55 65 56 74 77 108 minecraft:air");
            server.runCommand(OW + "fill 55 64 56 74 64 108 minecraft:stone");
            server.runCommand(N + "fill 1 65 -8 14 77 25 minecraft:air");
            server.runCommand(N + "fill 1 64 -8 14 64 25 minecraft:polished_blackstone_bricks");
            // The deep destination is vertically separate; its lime wall is
            // outside the direct source or actual landing camera frustums.
            server.runCommand(N + "fill 1 92 6 14 105 25 minecraft:air");
            server.runCommand(N + "fill 1 91 6 14 91 25 minecraft:polished_blackstone_bricks");
            // Put the same lime marker nearer the virtual camera so ordinary
            // Nether fog does not erase its stricter hue witness. Its altitude
            // still keeps it outside the native landing sightline.
            server.runCommand(N + "fill 2 92 16 14 102 16 minecraft:lime_concrete");
            server.runCommand(N + "fill 3 94 15 13 96 15 minecraft:light[level=15]");
            frame(server, OW, OUTER);
            frame(server, OW, CHILD_EXIT);
            frame(server, OW, DEEP);
            frame(server, N, LANDING);
            frame(server, N, CHILD);
            frame(server, N, DEEP_EXIT);
            var codec = PalettedContainer.codecRW(BlockState.CODEC, Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY),
                    Blocks.AIR.defaultBlockState());
            var ready = world.getConnection();
            var finalRecord = teach(context, ready::waitForChunksRender, server, cache, N, "8.5 92 15", "8.5 92 12.5",
                    DEEP_EXIT, DEEP, codec);
            if (!finalRecord.blockState(LIME).orElseThrow().is(Blocks.CONCRETE.lime()))
                throw new AssertionError("Actual deepest destination failed to capture its lime marker");
            // Vanilla's candidate search considers Y as well as scaled X/Z.
            // Match this close first pair in altitude, while keeping the visible
            // deeper Nether marker high enough to be absent from the direct view.
            var firstChild = teach(context, ready::waitForChunksRender, server, cache, OW, "64.5 65 65", "64.5 65 68.5",
                    CHILD_EXIT, CHILD, codec);
            if (PortalOpening.at("minecraft:overworld", DEEP.corner(), firstChild::blockState, true).filter(DEEP::equals).isEmpty())
                throw new AssertionError("Actual child's cache lacks the exact deep opening");
            var root = teach(context, ready::waitForChunksRender, server, cache, N, "8.5 65 -3", "8.5 65 .5",
                    LANDING, OUTER, codec);
            if (PortalOpening.at("minecraft:the_nether", CHILD.corner(), root::blockState, true).filter(CHILD::equals).isEmpty())
                throw new AssertionError("Actual root's cache lacks the exact first child");

            context.runOnClient(client -> { AutomaticPreviews.enable(false); PreviewSession.stop(); });
            cooldown(server);
            server.runCommand(OW + "tp @a 64.5 " + OUTER_Y + " -.5 0 0");
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD) && client.gui.screen() == null
                    && Math.abs(client.player.getZ() + .5) < .025, 220);
            context.runOnClient(client -> { watch.armed = true; AutomaticPreviews.enable(true); });
            try {
                context.waitFor(client -> watch.before.isDone(), 390);
            } catch (AssertionError missing) {
                throw new AssertionError(context.computeOnClient(client -> "Nether PIP source never published: "
                        + PreviewSession.pipBranchProofs() + "; " + PreviewSession.pipStageSummary()), missing);
            }
            boolean exactViews = context.computeOnClient(client -> {
                var proof = PreviewSession.pipBranchProofs();
                return proof.stream().anyMatch(view -> view.depth() == 2 && CHILD.equals(view.opening()))
                        && proof.stream().anyMatch(view -> view.depth() == 3 && DEEP.equals(view.opening()));
            });
            if (watch.before.join() < 20 || watch.source.size() != 2 || !exactViews) {
                var report = diagnoseScreens(context);
                throw new AssertionError("Source Nether pane lacks its deepest lime pixels: " + watch.before.join() + "; " + report);
            }
            if (stale) replaceDeeper(NetherSnapshots.fileFor(cache, DEEP));
            long beforeChecks = context.computeOnClient(client -> PreviewSession.pipRetainFileAttempts());
            var prior = context.computeOnClient(client -> transitionCounters());
            long priorInstant = context.computeOnClient(client -> PortalTransitions.instantCommitCount());
            long priorTimedFallback = context.computeOnClient(client -> PortalTransitions.survivalNativeFallbackCount());
            long priorPeel = context.computeOnClient(client -> PortalTransitions.survivalPixelFadeFrameCount());
            long beforeHeld = context.computeOnClient(client -> PreviewSession.pipHeldFrames());
            long beforeLive = context.computeOnClient(client -> PreviewSession.pipLiveFrames());
            long beforeFallback = context.computeOnClient(client -> PortalTransitions.instantFallbackCount());
            cooldown(server);
            if (TIMED) {
                server.runCommand("gamemode survival @a");
                server.runCommand("gamerule minecraft:players_nether_portal_default_delay " + REAL_DELAY_TICKS);
                context.waitFor(client -> client.player != null && !client.player.isCreative(), 60);
                if (!stale) context.runOnClient(client -> {
                    watch.timed = new PipTimedNetherTrace(watch.source);
                    watch.timed.install();
                    // Control *visual readiness only* so the actual timed film
                    // and held publication survive at least three sampled frames.
                    System.setProperty(HOLD_SCENE, "true");
                });
            }
            int beforeMotion = server.computeOnServer(MinecraftServer -> MinecraftServer.getTickCount());
            // True input allows both stock route selection and the body-relative
            // native placement calculation to follow the physical entrance.
            var input = context.getInput();
            input.holdKey(options -> options.keyUp);
            try {
                if (TIMED) {
                    context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                            && client.player.getZ() >= 2.26 && client.player.getZ() <= 2.60, 100);
                } else context.waitFor(client -> client.level.dimension().equals(Level.NETHER), 320);
            } finally {
                input.releaseKey(options -> options.keyUp);
            }
            if (TIMED) {
                context.waitFor(client -> client.level.dimension().equals(Level.NETHER)
                        && !client.player.isCreative(), 320);
                int afterMotion = server.computeOnServer(MinecraftServer -> MinecraftServer.getTickCount());
                if (afterMotion - beforeMotion < REAL_DELAY_TICKS
                        || context.computeOnClient(client -> PortalTransitions.instantCommitCount()) != priorInstant
                        || context.computeOnClient(client -> PortalTransitions.survivalNativeFallbackCount()) != priorTimedFallback)
                    throw new AssertionError("Expected an actual delayed stock Survival snapshot and no instant/fallback path");
                if (!stale) {
                    context.waitFor(client -> watch.timed.holds() >= 3
                            && PortalTransitions.survivalPixelFadeFrameCount() > priorPeel, 160);
                    context.runOnClient(client -> System.clearProperty(HOLD_SCENE));
                }
            }
            if (RELINK || stale) {
                context.waitFor(client -> client.gui.screen() == null, 220);
                context.waitTicks(15);
                if (context.computeOnClient(client -> PreviewSession.pipHeldFrames()) != beforeHeld
                        || context.computeOnClient(client -> PreviewSession.pipLiveFrames()) != beforeLive
                        || !context.computeOnClient(client -> PreviewSession.pipCrossingWitness()).isEmpty())
                    throw new AssertionError("A rejected child crossed the actual Nether outer");
                if (RELINK) {
                    if (context.computeOnClient(client -> client.player.getY()) < 91
                            || context.computeOnClient(client -> PortalTransitions.instantFallbackCount()) != beforeFallback + 1
                            || context.computeOnClient(client -> PreviewSession.pipRetainFileAttempts()) != beforeChecks)
                        throw new AssertionError("Wrong actual Nether link failed to use native fallback before any pins");
                    LoggerFactory.getLogger("client_side_portals_test").info(
                            "Stock Nether linked to actual high exit; native fallback and 0/0/0 stale held/live/pinned");
                    return;
                }
                verifyChecks(context, beforeChecks, false);
                context.runOnClient(client -> watch.measureNegative = true);
                context.waitFor(client -> watch.negative.isDone(), 100);
                var exposure = watch.negative.join();
                if (exposure.inside != 0 || exposure.area < 512)
                    throw new AssertionError("Actual native child footprint carried stale lime or was not clearly visible: " + exposure);
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Stock Nether stale grandchild held/live/pinned=0/0/0, exact affected aperture {} (non-portal matching pixels excluded)",
                        exposure);
                return;
            }
            try {
                context.waitFor(client -> watch.held.isDone() && watch.live.isDone(), 250);
            } catch (AssertionError timeout) {
                throw new AssertionError(context.computeOnClient(client -> "Nether source green=" + watch.before.join()
                        + ", held=" + watch.held.isDone() + ", live=" + watch.live.isDone()
                        + ", before=" + prior + ", after=" + transitionCounters()
                        + ", deepest retained=" + PreviewSession.pipCrossingWitness().size()
                        + ", last file check=" + PreviewSession.pipLastRetainFiles()), timeout);
            }
            if (watch.held.join() < 20 || watch.live.join() < 20 || !watch.source.equals(watch.during)
                    || !watch.source.equals(watch.adopted))
                throw new AssertionError("Native Nether handoff changed deep visible lease: " + watch.before.join() + "/"
                        + watch.held.join() + "/" + watch.live.join() + " equals="
                        + watch.source.equals(watch.during) + "/" + watch.source.equals(watch.adopted));
            verifyChecks(context, beforeChecks, true);
            if (TIMED) {
                watch.timed.verify(context);
                context.runOnClient(client -> watch.timed.close());
            }
            server.runCommand(N + "tp @a 8.5 65 1.2 180 0");
            context.waitFor(client -> Math.abs(client.player.getYRot()) > 170, 100);
            long away = context.computeOnClient(client -> PreviewSession.pipLiveFrames());
            context.waitTicks(5);
            if (context.computeOnClient(client -> PreviewSession.pipLiveFrames()) != away
                    || !watch.source.equals(context.computeOnClient(client -> PreviewSession.pipCrossingWitness())))
                throw new AssertionError("Nether offscreen subtree drew or lost identity");
            server.runCommand(N + "tp @a 8.5 65 1.2 0 0");
            context.waitFor(client -> PreviewSession.pipLiveFrames() > away, 90);
            if (!watch.source.equals(context.computeOnClient(client -> PreviewSession.pipCrossingWitness())))
                throw new AssertionError("Nether return-to-view rebuilt exact adopted resources");
            server.runCommand(N + "setblock 8 66 8 minecraft:air");
            context.waitFor(client -> client.level.getBlockState(new BlockPos(8, 66, 8)).isAir()
                    && PreviewSession.pipCrossingWitness().isEmpty(), 100);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Stock Nether outer deep green source/held/live={}/{}/{}; positive exact live aperture {}; same two scene/mesh/texture leases; offscreen and live mismatch passed",
                    watch.before.join(), watch.held.join(), watch.live.join(), watch.positiveArea);
        } finally {
            context.runOnClient(client -> {
                if (watch.timed != null) watch.timed.close();
                if (TIMED) System.clearProperty(HOLD_SCENE);
                watch.armed = false;
            });
        }
    }

    private static String transitionCounters() {
        return "commit=" + PortalTransitions.instantCommitCount()
                + ", snapshotCommit=" + PortalTransitions.instantPreviewCommitCount()
                + ", instantFallback=" + PortalTransitions.instantFallbackCount()
                + ", rejects=" + PortalTransitions.rejectedArrivalCount()
                + ", snapshotFrames=" + PortalTransitions.snapshotFrameCount()
                + ", nativeLanding=" + PreviewSession.landingFrameCount()
                + ", checked=" + PreviewSession.pipRetainFileAttempts()
                + ", held=" + PreviewSession.pipHeldFrames() + ", live=" + PreviewSession.pipLiveFrames();
    }

    private static List<String> diagnoseScreens(ClientGameTestContext context) {
        var requests = context.computeOnClient(client -> {
            var captures = new java.util.ArrayList<CompletableFuture<String>>();
            for (var proof : PreviewSession.pipBranchProofs())
                captures.add(diagnose("depth" + proof.depth(), proof.target(), proof.opening() + " " + proof.mask().coverage()));
            var root = PreviewSession.activeTarget();
            if (root != null) captures.add(diagnose("root-offscreen", root.target(), ""));
            captures.add(diagnose("host", client.gameRenderer.mainRenderTarget(), ""));
            return List.copyOf(captures);
        });
        for (var request : requests) context.waitFor(client -> request.isDone(), 100);
        return requests.stream().map(CompletableFuture::join).toList();
    }

    private static CompletableFuture<String> diagnose(String label, com.mojang.blaze3d.pipeline.RenderTarget target,
                                                       String coverage) {
        var report = new CompletableFuture<String>();
        Screenshot.takeScreenshot(target, image -> {
            try (image) {
                var directory = java.nio.file.Path.of("pip-nether-witness");
                Files.createDirectories(directory);
                image.writeToFile(directory.resolve(label + ".png"));
                var palette = new java.util.HashMap<Integer, Integer>();
                int broadGreen = 0, strictGreen = 0;
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    int argb = image.getPixel(x, y), r = argb >>> 16 & 255, g = argb >>> 8 & 255, b = argb & 255;
                    if (g > r + 12 && g > b + 15) broadGreen++;
                    if (g > 80 && g > r + 35 && r > b + 25) strictGreen++;
                    palette.merge(argb & 0xf0f0f0, 1, Integer::sum);
                }
                var common = palette.entrySet().stream().sorted(java.util.Map.Entry.<Integer, Integer>comparingByValue().reversed())
                        .limit(8).map(entry -> String.format("%06x=%d", entry.getKey(), entry.getValue())).toList();
                report.complete(label + " " + coverage + " lime strict=" + strictGreen + ", broad=" + broadGreen + ", rgb=" + common);
            } catch (IOException | RuntimeException failure) { report.completeExceptionally(failure); }
        });
        return report;
    }

    private static void verifyChecks(ClientGameTestContext context, long prior, boolean expected) {
        var result = context.computeOnClient(client -> PreviewSession.pipLastRetainFiles());
        if (result == null || result.accepted() != expected
                || context.computeOnClient(client -> PreviewSession.pipRetainFileAttempts()) != prior + 1
                || (expected ? result.checks() != 2 : result.checks() < 1 || result.checks() > 2))
            throw new AssertionError("Authoritative Nether branch generation check did not match " + result);
        LoggerFactory.getLogger("client_side_portals_test").info("One native Nether retain validation {} {} stats in {} µs",
                expected, result.checks(), result.elapsedNanos() / 1_000);
    }

    private static SnapshotRegion teach(ClientGameTestContext context, Runnable ready, TestServerContext server,
            java.nio.file.Path cache, String run, String start, String entry, PortalOpening leaving, PortalOpening arriving,
            com.mojang.serialization.Codec<PalettedContainer<BlockState>> codec) {
        server.runCommand(run + "tp @a " + start + " 0 0");
        context.waitFor(client -> client.level.dimension().identifier().toString().equals(leaving.dimension())
                && client.gui.screen() == null && PortalOpening.at(client.level, leaving.corner()).filter(leaving::equals).isPresent(), 240);
        ready.run();
        context.runOnClient(client -> AutomaticPreviews.enable(true));
        cooldown(server);
        server.runCommand(run + "tp @a " + entry + " 0 0");
        var file = NetherSnapshots.fileFor(cache, arriving);
        context.waitFor(client -> client.level.dimension().identifier().toString().equals(arriving.dimension())
                && client.gui.screen() == null && Files.isRegularFile(file), 320);
        try {
            var observed = SnapshotRegion.read(file, arriving, codec);
            if (!leaving.equals(observed.destination()))
                throw new AssertionError("Vanilla selected another endpoint: wanted " + leaving + " from " + arriving
                        + ", observed " + observed.destination());
            return observed;
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private static void replaceDeeper(java.nio.file.Path path) {
        try {
            var before = CachedPortalRoute.CacheStamp.read(path);
            byte[] payload = Files.readAllBytes(path);
            payload[0] ^= (byte) 0xff;
            var swap = Files.createTempFile(path.getParent(), "csp-disposable-nether-negative-", ".nbt");
            Files.write(swap, payload);
            Files.setLastModifiedTime(swap, before.modified());
            Files.move(swap, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            var afterward = CachedPortalRoute.CacheStamp.read(path);
            if (before.identity() == null || afterward.identity() == null || before.identity().equals(afterward.identity())
                    || before.size() != afterward.size() || !before.modified().equals(afterward.modified()))
                throw new AssertionError("Fixture failed to replace only the descendant generation");
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private static PortalOpening opening(String dimension, int x, int y, int z) {
        return new PortalOpening(dimension, new BlockPos(x, y, z), Direction.Axis.X, 5, 4);
    }

    private record Exposure(int inside, int outside, double area, PortalPixelPolicy.Mask footprint) {}

    private static final class Watch {
        boolean armed, b, h, l, measureNegative, capturedNegative;
        double positiveArea;
        PipTimedNetherTrace timed;
        final CompletableFuture<Integer> before = new CompletableFuture<>(), held = new CompletableFuture<>(),
                live = new CompletableFuture<>();
        final CompletableFuture<Exposure> negative = new CompletableFuture<>();
        List<PreviewSession.PipIdentity> source = List.of(), during = List.of(), adopted = List.of();
        void observe(Minecraft client, LevelRenderContext render) {
            if (!armed || client.level == null) return;
            if (timed != null && client.level.dimension().equals(Level.NETHER)) {
                var camera = render.levelState().cameraRenderState;
                if (camera != null) timed.camera(affectedAperture(render), client.gameRenderer.mainRenderTarget(),
                        PreviewSession.worldFrameCount(), camera.pos + " yRot=" + camera.yRot + " xRot=" + camera.xRot);
            }
            if (measureNegative && !capturedNegative && client.level.dimension().equals(Level.NETHER)) {
                var footprint = affectedAperture(render);
                if (footprint != null && footprint.coverage().coveredPixels() >= 512) {
                    capturedNegative = true;
                    captureFootprint(client.gameRenderer.mainRenderTarget(), footprint, negative);
                }
            }
            if (!b && client.level.dimension().equals(Level.OVERWORLD) && PreviewSession.activeTarget() != null) {
                var proof = PreviewSession.pipCrossingWitness();
                if (proof.size() == 2) {
                    b = true;
                    source = proof;
                    capture(PreviewSession.activeTarget().target(), before);
                }
            }
            if (!h && PreviewSession.pipHeldFrames() > 0 && PreviewSession.pipLastHeldTarget() != null) {
                h = true;
                during = PreviewSession.pipCrossingWitness();
                capture(PreviewSession.pipLastHeldTarget(), held);
            }
            if (!l && PreviewSession.pipLiveFrames() > 0) {
                var footprint = affectedAperture(render);
                if (footprint == null) return;
                l = true;
                positiveArea = footprint.coverage().coveredPixels();
                adopted = PreviewSession.pipCrossingWitness();
                var exposure = new CompletableFuture<Exposure>();
                exposure.whenComplete((value, failure) -> {
                    if (failure != null) live.completeExceptionally(failure);
                    else live.complete(value.inside);
                });
                captureFootprint(client.gameRenderer.mainRenderTarget(), footprint, exposure);
            }
        }

        private static PipScreenMask affectedAperture(LevelRenderContext render) {
            var camera = render.levelState().cameraRenderState;
            var host = render.gameRenderer().mainRenderTarget();
            if (camera == null || !camera.initialized || host == null) return null;
            var source = HostProjection.withView(camera.projectionMatrix, camera.viewRotationMatrix);
            double signed = camera.pos.z - NetherViewTransform.center(CHILD).z;
            var quad = PreviewSession.mask(CHILD, camera.pos, Math.copySign(.126, signed));
            return PipScreenMask.project(source, quad, new PortalPixelPolicy.Framebuffer(host.width, host.height), null);
        }

        private static void captureFootprint(com.mojang.blaze3d.pipeline.RenderTarget target, PipScreenMask footprint,
                CompletableFuture<Exposure> result) {
            Screenshot.takeScreenshot(target, image -> {
                try (image) {
                    int inside = 0, outside = 0;
                    for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                        if (!lime(image.getPixel(x, y))) continue;
                        if (footprint.containsPixel(x, y)) inside++;
                        else outside++;
                    }
                    result.complete(new Exposure(inside, outside, footprint.coverage().coveredPixels(), footprint.coverage()));
                } catch (RuntimeException failure) { result.completeExceptionally(failure); }
            });
        }

        private static boolean lime(int color) {
            int r = color >>> 16 & 255, g = color >>> 8 & 255, b = color & 255;
            return g > 80 && g > r + 35 && r > b + 25;
        }

        static void capture(com.mojang.blaze3d.pipeline.RenderTarget target, CompletableFuture<Integer> result) {
            Screenshot.takeScreenshot(target, image -> {
                try (image) {
                    int total = 0;
                    for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                        if (lime(image.getPixel(x, y))) total++;
                    }
                    result.complete(total);
                } catch (RuntimeException failure) { result.completeExceptionally(failure); }
            });
        }
    }
    private static void cooldown(TestServerContext server) {
        server.runOnServer(instance -> instance.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
    }

    private static void frame(TestServerContext server, String run, PortalOpening opening) {
        var p = opening.corner();
        int x = p.getX(), y = p.getY(), z = p.getZ(), w = opening.width(), h = opening.height();
        server.runCommand(run + "fill " + (x - 1) + " " + (y - 1) + " " + z + " " + (x + w)
                + " " + (y + h) + " " + z + " minecraft:obsidian");
        server.runCommand(run + "fill " + x + " " + y + " " + z + " " + (x + w - 1)
                + " " + (y + h - 1) + " " + z + " minecraft:air");
        server.runCommand(run + "setblock " + x + " " + y + " " + z + " minecraft:fire");
    }
}
