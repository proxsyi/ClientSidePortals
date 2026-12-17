package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.WinScreen;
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

/** Disposable actual stock End exit and two ordinary Nether transfers, no seeded route records. */
@SuppressWarnings("UnstableApiUsage")
public final class PipEndCrossingTest implements FabricClientGameTest {
    private static final String N = "execute in minecraft:the_nether run ";
    private static final String OW = "execute in minecraft:overworld run ";
    private static final String END = "execute in minecraft:the_end run ";
    private static final BlockPos END_TILE = new BlockPos(103, 90, 2);
    private static final PortalOpening CHILD = opening("minecraft:overworld", 64, 85, 7);
    private static final PortalOpening CHILD_EXIT = opening("minecraft:the_nether", 8, 65, 0);
    private static final PortalOpening GRANDCHILD = opening("minecraft:the_nether", 8, 65, 5);
    private static final PortalOpening GRANDCHILD_EXIT = opening("minecraft:overworld", 75, 85, 41);

    private static PortalOpening opening(String dimension, int x, int y, int z) {
        return new PortalOpening(dimension, new BlockPos(x, y, z), Direction.Axis.X, 3, 3);
    }

    @Override public void runTest(ClientGameTestContext context) {
        if (!Boolean.getBoolean("clientSidePortals.testPipEndRoot")) return;
        runCrossing(context, false);
    }

    static void runCrossing(ClientGameTestContext context, boolean ordinary) {
        var watch = new Watch(ordinary ? 1 : 2);
        LevelRenderEvents.END_MAIN.register(event -> {
            watch.observe(Minecraft.getInstance());
            if (ordinary) DefaultEndNestedCrossingTest.camera(event, CHILD);
        });
        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            var cache = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            context.runOnClient(client -> {
                if (client.options.getSoundSourceVolume(SoundSource.MASTER) != 0f) throw new AssertionError("Not muted");
                client.options.fovEffectScale().set(0d);
                client.options.bobView().set(false);
                if (ordinary) client.options.framerateLimit().set(40);
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
                if (!ordinary && PreviewSession.normalPipMode(client)
                        != com.versyi.clientsideportals.pip.PortalGraphFeature.Mode.GRAPH)
                    throw new AssertionError("The focused child-retention run requires GRAPH mode, got "
                            + PreviewSession.normalPipMode(client));
            });
            server.runCommand("gamemode creative @a");
            server.runCommand("gamerule minecraft:advance_time false");
            server.runCommand(OW + "time set noon");
            server.runCommand(OW + "weather clear");
            server.runCommand(OW + "forceload add 48 -16 95 63");
            server.runCommand(N + "forceload add 0 -16 15 15");
            server.runCommand(END + "forceload add 96 -16 111 15");
            context.waitTicks(38);
            server.runCommand(OW + "fill 57 85 -9 72 94 15 minecraft:air");
            server.runCommand(OW + "fill 57 84 -9 72 84 15 minecraft:stone");
            server.runCommand(OW + "fill 68 85 36 89 95 55 minecraft:air");
            server.runCommand(OW + "fill 68 84 36 89 84 55 minecraft:stone");
            server.runCommand(OW + "fill 69 85 49 88 94 49 minecraft:lime_concrete");
            server.runCommand(OW + "spawnpoint @a 65 85 0 0 0");
            frame(server, OW, CHILD);
            frame(server, OW, GRANDCHILD_EXIT);
            server.runCommand(N + "fill 3 65 -8 16 76 12 minecraft:air");
            server.runCommand(N + "fill 3 64 -8 16 64 12 minecraft:polished_blackstone_bricks");
            frame(server, N, CHILD_EXIT);
            if (!ordinary) frame(server, N, GRANDCHILD);
            else server.runCommand(N + "fill 4 65 7 15 73 7 minecraft:emerald_block");
            server.runCommand(N + "fill 4 65 7 7 73 7 minecraft:emerald_block");
            server.runCommand(N + "fill 11 65 7 15 73 7 minecraft:emerald_block");
            server.runCommand(N + "setblock 7 67 6 minecraft:glowstone");
            server.runCommand(N + "setblock 11 67 6 minecraft:glowstone");
            server.runCommand(END + "fill 98 90 -8 110 96 7 minecraft:air");
            server.runCommand(END + "fill 98 89 -8 110 89 7 minecraft:stone");
            server.runCommand(END + "fill 102 90 1 104 90 3 minecraft:end_portal");

            var codec = PalettedContainer.codecRW(BlockState.CODEC,
                    Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
            if (!ordinary) {
                // Teach Nether grandchild -> Overworld using the actual reverse transfer.
                server.runCommand(OW + "tp @a 76.5 85 38 0 0");
                context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD) && client.gui.screen() == null
                        && PortalOpening.at(client.level, GRANDCHILD_EXIT.corner()).filter(GRANDCHILD_EXIT::equals).isPresent(), 240);
                world.getConnection().waitForChunksRender();
                context.runOnClient(client -> AutomaticPreviews.enable(true));
                cooldown(server);
                server.runCommand(OW + "tp @a 76.5 85 41.5 0 0");
                var deepFile = NetherSnapshots.fileFor(cache, GRANDCHILD);
                context.waitFor(client -> client.level.dimension().equals(Level.NETHER) && client.gui.screen() == null
                        && Files.isRegularFile(deepFile), 300);
                try {
                    var view = SnapshotRegion.read(deepFile, GRANDCHILD, codec);
                    if (!GRANDCHILD_EXIT.equals(view.destination())
                            || !view.blockState(new BlockPos(76, 89, 49)).orElseThrow().is(Blocks.CONCRETE.lime()))
                        throw new AssertionError("Actual deeper route resolved to the wrong exit or lacks its visible marker");
                } catch (IOException failure) { throw new UncheckedIOException(failure); }
            }

            // Teach the first child from its exact physical Nether exit.
            server.runCommand(N + "tp @a 9.5 65 -3.5 0 0");
            context.waitFor(client -> client.level.dimension().equals(Level.NETHER) && client.gui.screen() == null
                    && PortalOpening.at(client.level, CHILD_EXIT.corner()).filter(CHILD_EXIT::equals).isPresent()
                    && client.player.getZ() < -3, 240);
            world.getConnection().waitForChunksRender();
            cooldown(server);
            server.runCommand(N + "tp @a 9.5 65 .5 0 0");
            var childFile = NetherSnapshots.fileFor(cache, CHILD);
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD) && client.gui.screen() == null
                    && Files.isRegularFile(childFile), 300);
            try {
                var view = SnapshotRegion.read(childFile, CHILD, codec);
                if (!CHILD_EXIT.equals(view.destination())
                        || (ordinary ? !view.blockState(new BlockPos(9, 68, 7)).orElseThrow().is(Blocks.EMERALD_BLOCK)
                        : PortalOpening.at("minecraft:the_nether", GRANDCHILD.corner(), view::blockState, true)
                                .filter(GRANDCHILD::equals).isEmpty()))
                    throw new AssertionError("Actual first-child capture lacks the exact deeper portal");
            } catch (IOException failure) { throw new UncheckedIOException(failure); }

            context.runOnClient(client -> { AutomaticPreviews.enable(false); PreviewSession.stop(); });
            server.runCommand(END + "tp @a 103.5 90 -3.25 0 8");
            context.waitFor(client -> client.level.dimension().equals(Level.END) && client.gui.screen() == null
                    && client.level.getBlockState(END_TILE).is(Blocks.END_PORTAL), 240);
            var outside = context.computeOnClient(client -> EndPortalPatch.at(client.level, END_TILE).orElseThrow());
            long captures = EndSnapshotCapture.completedCount();
            cooldown(server);
            if (ordinary) context.runOnClient(client -> DefaultEndNestedCrossingTest.arm());
            server.runCommand(END + "tp @a 103.5 90 2.5 0 8");
            context.waitFor(client -> client.gui.screen() instanceof WinScreen || client.level.dimension().equals(Level.OVERWORLD), 300);
            context.runOnClient(client -> { if (client.gui.screen() instanceof WinScreen credits) credits.onClose(); });
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD) && client.gui.screen() == null
                    && EndSnapshotCapture.completedCount() > captures, 350);
            if (ordinary) DefaultEndNestedCrossingTest.assertStockControl(context);
            var endFile = NetherSnapshots.fileFor(cache.resolve("end-routes"), outside.key());
            SnapshotRegion.EndArrival result;
            try {
                result = SnapshotRegion.readEnd(endFile, outside, codec);
                if (PortalOpening.at("minecraft:overworld", CHILD.corner(), result.region()::blockState, true)
                        .filter(CHILD::equals).isEmpty())
                    throw new AssertionError("End return lacks first child captured from stock landing");
            } catch (IOException failure) { throw new UncheckedIOException(failure); }

            if (ordinary) {
                // The old oblique pose maps above the landing and looks steeply
                // down through the new off-axis window, missing the Nether child.
                // Put the eye at the actual horizontal aperture's reference
                // point so it sees the proven landing pose with no parallax.
                var window = EndViewTransform.Aperture.of(outside);
                double x = window.minX() + window.columns() * .5;
                double z = window.minZ() + window.rows() * .5;
                double y = context.computeOnClient(client -> window.planeY()
                        + EndApertureCamera.referenceHeight(window, client.options.fov().get())
                        - client.player.getEyeHeight());
                server.runOnServer(instance -> {
                    var player = instance.getPlayerList().getPlayers().getFirst();
                    player.getAbilities().flying = true;
                    player.onUpdateAbilities();
                });
                server.runCommand(END + "tp @a " + x + " " + y + " " + z + " 0 90");
                context.waitFor(client -> client.level.dimension().equals(Level.END) && client.gui.screen() == null
                        && client.player.getAbilities().flying && Math.abs(client.player.getX() - x) < .025
                        && Math.abs(client.player.getY() - y) < .025 && Math.abs(client.player.getZ() - z) < .025
                        && client.player.getXRot() == 90, 240);
                context.waitTicks(3);
                context.runOnClient(client -> {
                    var realEye = client.gameRenderer.mainCamera().position();
                    var map = new EndViewTransform(outside, result);
                    var proof = map.preview(realEye, result, client.options.fov().get(), 512).orElseThrow();
                    if (!outside.equals(EndPortalPatch.at(client.level, END_TILE).orElseThrow())
                            || proof.eye().distanceToSqr(map.landingEye()) > .0025)
                        throw new AssertionError("Actual End source camera misses the centered landing anchor: "
                                + realEye + " maps to " + proof.eye() + " vs " + map.landingEye());
                    var target = client.gameRenderer.mainRenderTarget();
                    var framebuffer = new com.versyi.clientsideportals.pip.PortalPixelPolicy.Framebuffer(
                            window.width(target.width, target.height), window.height(target.width, target.height));
                    var childFace = PreviewSession.mask(CHILD, proof.eye(), Math.copySign(.126,
                            proof.eye().z - NetherViewTransform.center(CHILD).z));
                    var childPixels = PipScreenMask.project(proof.projectionRotation(), childFace, framebuffer, null).coverage();
                    if (!childPixels.onScreen() || childPixels.coveredPixels() < 49)
                        throw new AssertionError("Known Nether child must actually lie inside the mapped End window: " + childPixels);
                    LoggerFactory.getLogger("client_side_portals_test").info(
                            "Centered stock End source camera {} maps to exact landing eye {}, child inside aperture {}",
                            realEye, proof.eye(), childPixels);
                });
            } else {
                // Use the qualified landing anchor here too. The former oblique
                // pose mapped above the landing and missed the cached Nether child.
                var window = EndViewTransform.Aperture.of(outside);
                double x = window.minX() + window.columns() * .5;
                double z = window.minZ() + window.rows() * .5;
                double y = context.computeOnClient(client -> window.planeY()
                        + EndApertureCamera.referenceHeight(window, client.options.fov().get())
                        - client.player.getEyeHeight());
                server.runOnServer(instance -> {
                    var player = instance.getPlayerList().getPlayers().getFirst();
                    player.getAbilities().flying = true;
                    player.onUpdateAbilities();
                });
                server.runCommand(END + "tp @a " + x + " " + y + " " + z + " 0 90");
                context.waitFor(client -> client.level.dimension().equals(Level.END) && client.gui.screen() == null
                        && client.player.getAbilities().flying && Math.abs(client.player.getX() - x) < .025
                        && Math.abs(client.player.getY() - y) < .025 && Math.abs(client.player.getZ() - z) < .025
                        && client.player.getXRot() == 90, 240);
                context.waitTicks(3);
            }
            context.runOnClient(client -> {
                if (ordinary && PreviewSession.normalPipMode(client) != com.versyi.clientsideportals.pip.PortalGraphFeature.Mode.GRAPH)
                    throw new AssertionError("The ordinary test requires the qualified pinned Sodium/OpenGL graph.");
                watch.armed = true;
                AutomaticPreviews.enable(true);
            });
            try {
                context.waitFor(client -> watch.before.isDone(), 390);
            } catch (AssertionError timeout) {
                throw new AssertionError(context.computeOnClient(client -> "End-root publication missing: "
                        + PreviewSession.pipBranchProofs() + " ; " + PreviewSession.pipStageSummary()), timeout);
            }
            if (watch.before.join() < 20 || watch.beforeIdentity.size() < watch.minimumNodes)
                throw new AssertionError("Deep green was missing in source End aperture: " + watch.before.join());
            cooldown(server);
            if (ordinary) context.runOnClient(client -> DefaultEndNestedCrossingTest.arm());
            server.runCommand(END + "tp @a 103.5 90 1.26 0 8");
            try {
                context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD) && watch.held.isDone(), 360);
                context.waitFor(client -> watch.live.isDone(), 150);
            } catch (AssertionError timeout) {
                if (!ordinary) throw timeout;
                throw new AssertionError(context.computeOnClient(client -> "Source already published green; held="
                        + watch.held.isDone() + " live=" + watch.live.isDone() + " "
                        + DefaultEndNestedCrossingTest.diagnostic()), timeout);
            }
            if (watch.held.join() < 20 || watch.live.join() < 20
                    || !watch.beforeIdentity.equals(watch.heldIdentity) || !watch.beforeIdentity.equals(watch.liveIdentity))
                throw new AssertionError("Identity or deeper pixels changed: " + watch.before.join() + "/"
                        + watch.held.join() + "/" + watch.live.join() + " sizes="
                        + watch.beforeIdentity.size() + "/" + watch.heldIdentity.size() + "/" + watch.liveIdentity.size());
            if (ordinary) DefaultEndNestedCrossingTest.assertTrace(context);
            server.runCommand(OW + "tp @a 65.5 85 1.3 180 0");
            context.waitFor(client -> Math.abs(client.player.getYRot()) > 170, 100);
            long away = context.computeOnClient(client -> PreviewSession.pipLiveFrames());
            context.waitTicks(5);
            if (context.computeOnClient(client -> PreviewSession.pipLiveFrames()) != away
                    || !watch.beforeIdentity.equals(context.computeOnClient(client -> PreviewSession.pipCrossingWitness())))
                throw new AssertionError("Looking away drew or lost the exact adopted subtree");
            server.runCommand(OW + "tp @a 65.5 85 1.3 0 0");
            context.waitFor(client -> PreviewSession.pipLiveFrames() > away, 90);
            if (!watch.beforeIdentity.equals(context.computeOnClient(client -> PreviewSession.pipCrossingWitness())))
                throw new AssertionError("Returning to view rebuilt the child or deeper scene");
            if (Boolean.getBoolean("clientSidePortals.testPipSharpen")) assertSharpen(context, watch);
            server.runCommand(OW + "setblock 65 86 7 minecraft:air");
            context.waitFor(client -> client.level.getBlockState(new BlockPos(65, 86, 7)).isAir()
                    && PreviewSession.pipCrossingWitness().isEmpty(), 100);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Stock End nested hold/live deep-green pixels {}/{}/{}; {} identical scene/mesh/target sets, no offscreen paint, exact mismatch retired",
                    watch.before.join(), watch.held.join(), watch.live.join(), watch.beforeIdentity.size());
        } finally {
            context.runOnClient(client -> {
                watch.armed = false;
                if (ordinary) DefaultEndNestedCrossingTest.disarm();
            });
        }
    }

    private static void assertSharpen(ClientGameTestContext context, Watch watch) {
        var baseline = watch.beforeIdentity;
        long built = context.computeOnClient(client -> PreviewSession.pipSharpenStaged());
        long published = context.computeOnClient(client -> PreviewSession.pipSharpenSwaps());
        long retired = context.computeOnClient(client -> PreviewSession.pipSharpenOldRetired());
        int role = context.computeOnClient(client -> Math.max(client.gameRenderer.mainRenderTarget().width,
                client.gameRenderer.mainRenderTarget().height));
        for (var member : baseline) {
            var target = (com.mojang.blaze3d.pipeline.RenderTarget) member.texture();
            if (Math.max(target.width, target.height) >= role)
                throw new AssertionError("Need a genuinely smaller End source target before the host-facing upgrade");
        }
        context.runOnClient(client -> { watch.qualityEnabled = true; PreviewSession.pipSharpenReadyBudget(1); });
        context.waitFor(client -> PreviewSession.pipSharpenStaged() == built + 1, 80);
        int delayStart = context.computeOnClient(client -> watch.quality.size());
        context.waitFor(client -> watch.quality.size() >= delayStart + 4, 80);
        var delayed = context.computeOnClient(client -> List.copyOf(watch.quality.subList(delayStart, delayStart + 4)));
        for (var frame : delayed) {
            context.waitFor(client -> frame.pixels.isDone(), 80);
            if (!baseline.equals(frame.resources) || frame.pixels.join() < 20)
                throw new AssertionError("A partial replacement escaped its delay; pixels=" + frame.pixels.join());
        }
        if (context.computeOnClient(client -> PreviewSession.pipSharpenSwaps()) != published
                || context.computeOnClient(client -> PreviewSession.pipSharpenOldRetired()) != retired)
            throw new AssertionError("An uncommitted replacement retired the previous publication");
        int switchStart = context.computeOnClient(client -> watch.quality.size());
        context.runOnClient(client -> PreviewSession.pipSharpenReadyBudget(Integer.MAX_VALUE));
        context.waitFor(client -> PreviewSession.pipSharpenSwaps() == published + 1, 100);
        context.waitFor(client -> watch.quality.stream().skip(switchStart)
                .anyMatch(frame -> !baseline.equals(frame.resources)), 100);
        context.waitFor(client -> PreviewSession.pipSharpenOldRetired() == retired + 2, 100);
        var trace = context.computeOnClient(client -> {
            watch.qualityEnabled = false;
            return List.copyOf(watch.quality.subList(switchStart, watch.quality.size()));
        });
        boolean switched = false;
        for (var frame : trace) {
            context.waitFor(client -> frame.pixels.isDone(), 80);
            if (frame.pixels.join() < 20) throw new AssertionError("A submitted upgrade frame went blank");
            if (baseline.equals(frame.resources)) {
                if (switched) throw new AssertionError("The publication regressed to old targets");
                continue;
            }
            if (frame.resources.size() != baseline.size())
                throw new AssertionError("Partial subtree publication");
            switched = true;
            for (int i = 0; i < baseline.size(); i++) {
                var prior = baseline.get(i);
                var next = frame.resources.get(i);
                var target = (com.mojang.blaze3d.pipeline.RenderTarget) next.texture();
                if (prior.texture() == next.texture() || prior.scene() != next.scene() || !prior.meshes().equals(next.meshes())
                        || Math.max(target.width, target.height) != role)
                    throw new AssertionError("Resize changed mesh/scene, used a partial lease, or did not hit exact host-role density");
            }
        }
        if (!switched || context.computeOnClient(client -> PreviewSession.pipSharpenOldRetired()) != retired + 2)
            throw new AssertionError("No atomic publish or incorrect obsolete target retirement count");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "PIP sharpen held four exact previous-resource frames during delayed preparation, then published both targets at role {} on one frame with identical native scene/meshes, old fenced retires=2, transition pixels={}",
                role, trace.stream().map(item -> item.pixels.join()).toList());
    }

    private record QualityFrame(List<PreviewSession.PipIdentity> resources, CompletableFuture<Integer> pixels) {}

    private static final class Watch {
        final int minimumNodes;
        Watch(int minimumNodes) { this.minimumNodes = minimumNodes; }
        boolean armed, sawBefore, sawHeld, sawLive, qualityEnabled;
        long lastQualityFrame;
        final java.util.ArrayList<QualityFrame> quality = new java.util.ArrayList<>();
        final CompletableFuture<Integer> before = new CompletableFuture<>(),
                held = new CompletableFuture<>(), live = new CompletableFuture<>();
        List<PreviewSession.PipIdentity> beforeIdentity = List.of(), heldIdentity = List.of(), liveIdentity = List.of();

        void observe(Minecraft client) {
            if (!armed || client.level == null) return;
            if (qualityEnabled && PreviewSession.pipLiveFrames() != lastQualityFrame) {
                lastQualityFrame = PreviewSession.pipLiveFrames();
                var pixels = new CompletableFuture<Integer>();
                quality.add(new QualityFrame(PreviewSession.pipRenderedCrossingWitness(), pixels));
                capture(client.gameRenderer.mainRenderTarget(), pixels);
            }
            if (!sawBefore && client.level.dimension().equals(Level.END) && PreviewSession.activeTarget() != null) {
                var proof = PreviewSession.pipCrossingWitness();
                if (proof.size() >= minimumNodes) {
                    sawBefore = true;
                    beforeIdentity = proof;
                    capture(PreviewSession.activeTarget().target(), before);
                }
            }
            if (!sawHeld && PreviewSession.pipHeldFrames() > 0 && PreviewSession.pipLastHeldTarget() != null) {
                sawHeld = true;
                heldIdentity = PreviewSession.pipCrossingWitness();
                capture(PreviewSession.pipLastHeldTarget(), held);
            }
            if (!sawLive && PreviewSession.pipLiveFrames() > 0) {
                sawLive = true;
                liveIdentity = PreviewSession.pipCrossingWitness();
                capture(client.gameRenderer.mainRenderTarget(), live);
            }
        }

        void capture(com.mojang.blaze3d.pipeline.RenderTarget target, CompletableFuture<Integer> result) {
            Screenshot.takeScreenshot(target, image -> {
                try (image) {
                    int total = 0;
                    for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                        int color = image.getPixel(x, y), r = color >>> 16 & 255, g = color >>> 8 & 255, b = color & 255;
                        if (g > 80 && (minimumNodes == 1 ? g > r + 30 && g > b + 14 : g > r + 35 && r > b + 25)) total++;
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
