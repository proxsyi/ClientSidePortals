package com.versyi.clientsideportals.snapshot;

import com.mojang.serialization.Codec;
import com.versyi.clientsideportals.pip.PortalGraphFeature;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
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
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;

/** Real mixed branches using the normal opt-in renderer and cache writer, never a renderer-fixture selector. */
@SuppressWarnings("UnstableApiUsage")
public final class PipNaturalGraphTest implements FabricClientGameTest {
    private static final String N = "execute in minecraft:the_nether run ";
    private static final String OW = "execute in minecraft:overworld run ";
    private static final String END = "execute in minecraft:the_end run ";
    private static final BlockPos END_EXIT = new BlockPos(103, 90, 2), END_SIBLING = new BlockPos(69, 85, 9);
    private static final PortalOpening LEFT = opening("minecraft:overworld", 64, 85, 7);
    private static final PortalOpening NETHER_LANDING = opening("minecraft:the_nether", 8, 65, 0);
    private static final PortalOpening DEEP = opening("minecraft:the_nether", 8, 65, 5);
    private static final PortalOpening DEEP_LANDING = opening("minecraft:overworld", 75, 85, 41);
    private static final BlockPos LIME = new BlockPos(76, 89, 49), CYAN = new BlockPos(92, 53, 0);

    @Override public void runTest(ClientGameTestContext context) {
        if (!Boolean.getBoolean("clientSidePortals.testPipObserve")) return;
        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            var cache = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            context.runOnClient(client -> {
                if (client.options.getSoundSourceVolume(SoundSource.MASTER) != 0f)
                    throw new AssertionError("Normal PIP fixture must be muted");
                if (PreviewSession.normalPipMode(client) != PortalGraphFeature.Mode.GRAPH
                        || Boolean.getBoolean("clientSidePortals.testPipBranches")
                        || Boolean.getBoolean("clientSidePortals.testPipEndRoot")
                        || Boolean.getBoolean("clientSidePortals.testPipMixed")
                        || System.getProperty("clientSidePortals.experimentalPip") != null
                        || System.getProperty("clientSidePortals.testNestedPortalPreviews") != null)
                    throw new AssertionError("Expected ordinary default-on PIP with pinned Sodium and without Iris");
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
            server.runCommand(OW + "forceload add 48 -16 95 63");
            server.runCommand(N + "forceload add 0 -16 15 15");
            server.runCommand(END + "forceload add 80 -16 111 15");
            context.waitTicks(38);
            server.runCommand(OW + "fill 57 85 -9 73 94 15 minecraft:air");
            server.runCommand(OW + "fill 57 84 -9 73 84 15 minecraft:stone");
            server.runCommand(OW + "fill 68 85 36 89 95 55 minecraft:air");
            server.runCommand(OW + "fill 68 84 36 89 84 55 minecraft:stone");
            server.runCommand(OW + "fill 69 85 49 88 94 49 minecraft:lime_concrete");
            server.runCommand(OW + "spawnpoint @a 65 85 0 0 0");
            frame(server, OW, LEFT);
            frame(server, OW, DEEP_LANDING);
            server.runCommand(OW + "fill 68 85 8 70 85 10 minecraft:end_portal");
            server.runCommand(N + "fill 3 65 -8 16 76 12 minecraft:air");
            server.runCommand(N + "fill 3 64 -8 16 64 12 minecraft:polished_blackstone_bricks");
            frame(server, N, NETHER_LANDING);
            frame(server, N, DEEP);
            server.runCommand(N + "fill 4 65 7 7 73 7 minecraft:emerald_block");
            server.runCommand(N + "fill 11 65 7 15 73 7 minecraft:emerald_block");
            // Put the near green witness below the deeper opening instead of only
            // in the narrow clipped side fringes of the inherited aperture.
            server.runCommand(N + "fill 6 64 2 13 64 4 minecraft:emerald_block");
            server.runCommand(N + "fill 6 63 2 13 63 4 minecraft:sea_lantern");
            server.runCommand(N + "setblock 7 67 6 minecraft:glowstone");
            server.runCommand(N + "setblock 11 67 6 minecraft:glowstone");
            server.runCommand(END + "fill 90 49 -7 106 62 7 minecraft:air");
            server.runCommand(END + "fill 90 48 -7 106 48 7 minecraft:stone");
            server.runCommand(END + "fill 92 49 -6 92 58 6 minecraft:cyan_concrete");
            // Light the cyan in the real End. Native lamps at the bottom and top
            // make the wall visible without relying on emissive shaders or fake colors.
            server.runCommand(END + "fill 93 48 -6 93 48 6 minecraft:sea_lantern");
            server.runCommand(END + "fill 93 58 -6 93 58 6 minecraft:sea_lantern");
            server.runCommand(END + "fill 93 49 -6 93 57 -6 minecraft:sea_lantern");
            server.runCommand(END + "fill 93 49 6 93 57 6 minecraft:sea_lantern");
            server.runCommand(END + "fill 98 90 -8 110 96 7 minecraft:air");
            server.runCommand(END + "fill 98 89 -8 110 89 7 minecraft:stone");
            server.runCommand(END + "fill 102 90 1 104 90 3 minecraft:end_portal");

            var codec = PalettedContainer.codecRW(BlockState.CODEC,
                    Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
            var connected = world.getConnection();
            teachNether(context, connected::waitForChunksRender, server, cache, OW, "76.5 85 38", "76.5 85 41.5",
                    DEEP_LANDING, DEEP, true, codec);
            teachNether(context, connected::waitForChunksRender, server, cache, N, "9.5 65 -3.5", "9.5 65 .5",
                    NETHER_LANDING, LEFT, false, codec);
            context.runOnClient(client -> { AutomaticPreviews.enable(false); PreviewSession.stop(); });

            server.runCommand(OW + "tp @a 69.5 85 4 0 0");
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD) && client.gui.screen() == null
                    && client.level.getBlockState(END_SIBLING).is(Blocks.END_PORTAL), 240);
            var right = context.computeOnClient(client -> EndPortalPatch.at(client.level, END_SIBLING).orElseThrow());
            var captures = EndSnapshotCapture.completedCount();
            cooldown(server);
            server.runCommand(OW + "tp @a 69.5 85 9.5 0 0");
            context.waitFor(client -> client.level.dimension().equals(Level.END) && client.gui.screen() == null
                    && EndSnapshotCapture.completedCount() > captures, 320);
            try {
                var ready = SnapshotRegion.readEnd(NetherSnapshots.fileFor(cache.resolve("end-routes"), right.key()), right, codec);
                if (!ready.region().destinationDimension().equals("minecraft:the_end")
                        || !ready.region().blockState(CYAN).orElseThrow().is(Blocks.CONCRETE.cyan()))
                    throw new AssertionError("Naturally observed End sibling lacks its distinct End landmark");
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Native End sibling saved landing={}, facing={}, marker={}", ready.position(),
                        ready.facing(0, 0, false), CYAN);
            } catch (IOException failure) { throw new UncheckedIOException(failure); }

            server.runCommand(END + "tp @a 103.5 90 -3.25 0 8");
            context.waitFor(client -> client.level.dimension().equals(Level.END) && client.gui.screen() == null
                    && client.level.getBlockState(END_EXIT).is(Blocks.END_PORTAL)
                    && client.player.getY() > 89, 220);
            var exit = context.computeOnClient(client -> EndPortalPatch.at(client.level, END_EXIT).orElseThrow());
            cooldown(server);
            server.runCommand(END + "tp @a 103.5 90 2.5 0 8");
            context.waitFor(client -> client.gui.screen() instanceof WinScreen || client.level.dimension().equals(Level.OVERWORLD), 300);
            context.runOnClient(client -> { if (client.gui.screen() instanceof WinScreen credits) credits.onClose(); });
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD) && client.gui.screen() == null
                    && EndSnapshotCapture.completedCount() > captures + 1, 350);
            try {
                var ready = SnapshotRegion.readEnd(NetherSnapshots.fileFor(cache.resolve("end-routes"), exit.key()), exit, codec);
                if (PortalOpening.at("minecraft:overworld", LEFT.corner(), ready.region()::blockState, true).filter(LEFT::equals).isEmpty()
                        || EndPortalPatch.at("minecraft:overworld", END_SIBLING, ready.region()::blockState).filter(right::equals).isEmpty())
                    throw new AssertionError("Actual End exit lacks one of the two independent source openings");
            } catch (IOException failure) { throw new UncheckedIOException(failure); }

            // Stand on the actual platform just outside the portal. The shallower
            // old view compressed the right branch to a single pixel vertically.
            server.runCommand(END + "tp @a 103.5 90 .15 0 20");
            context.waitFor(client -> client.level.dimension().equals(Level.END) && client.gui.screen() == null
                    && Math.abs(client.player.getZ() - .15) < .025 && Math.abs(client.player.getXRot() - 20) < 1, 240);
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            try {
                context.waitFor(client -> proof(LEFT) != null && proof(right) != null && proof(DEEP) != null, 390);
            } catch (AssertionError timeout) {
                throw new AssertionError(context.computeOnClient(client -> "Normal mixed branch missing: "
                        + proofs() + ", " + PreviewSession.pipStageSummary()), timeout);
            }
            // Native route training earned real advancement/recipe notices. In the prior
            // witness a toast occupied x=535..853 and y=195..255 over the projected right
            // portal (x=492..614, y=229..232). Remove that unrelated UI in this disposable
            // client only; never change depth/mask, colors, game settings, or positive count.
            long clearedAt = context.computeOnClient(client -> {
                client.gui.toastManager().clear();
                return PreviewSession.worldFrameCount();
            });
            context.waitFor(client -> PreviewSession.worldFrameCount() >= clearedAt + 2
                    && proof(LEFT) != null && proof(right) != null && proof(DEEP) != null, 100);
            var left = context.computeOnClient(client -> proof(LEFT));
            var sibling = context.computeOnClient(client -> proof(right));
            var deep = context.computeOnClient(client -> proof(DEEP));
            if (left.depth() != 2 || sibling.depth() != 2 || deep.depth() != 3
                    || left.target() == sibling.target() || left.target() == deep.target())
                throw new AssertionError("Normal mixed graph does not hold three distinct attachment outputs");
            var pixels = readback(context, left, sibling, deep);
            if (Arrays.stream(pixels).anyMatch(value -> value < 20)) {
                var leftTarget = targetPalette(context, left.target());
                var rightTarget = targetPalette(context, sibling.target());
                var deepTarget = targetPalette(context, deep.target());
                PortalShowcaseCapture.still(context, "natural-root");
                PortalShowcaseCapture.still(context, "natural-left-target", client -> left.target());
                PortalShowcaseCapture.still(context, "natural-end-target", client -> sibling.target());
                PortalShowcaseCapture.still(context, "natural-deep-target", client -> deep.target());
                throw new AssertionError("Natural mixed graph missing emerald/cyan/lime in exact root polygons "
                        + Arrays.toString(pixels) + "; independent target readbacks (left, right, deep)="
                        + java.util.List.of(leftTarget, rightTarget, deepTarget) + "; root masks="
                        + java.util.List.of(left.mask().coverage(), sibling.mask().coverage(), deep.mask().coverage()));
            }
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Normal PIP on actual stock routes: two sibling openings and deeper branch, emerald/cyan/lime pixels={}",
                    Arrays.toString(pixels));
            var beforeOff = context.computeOnClient(client -> {
                com.versyi.clientsideportals.config.DisposablePipSetting.turnOffAndVerifyPersisted();
                return PreviewSession.worldFrameCount();
            });
            try {
                context.waitFor(client -> PreviewSession.worldFrameCount() > beforeOff + 4
                        && PreviewSession.normalPipMode(client) == PortalGraphFeature.Mode.OFF
                        && PreviewSession.activeTarget() != null && proofs().isEmpty(), 120);
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Normal PIP opt-out retired nested targets while keeping the root preview");
            } finally {
                context.runOnClient(client -> com.versyi.clientsideportals.config.DisposablePipSetting.restore());
            }
        }
    }

    private static void teachNether(ClientGameTestContext context, Runnable ready, TestServerContext server, Path cache,
            String run, String approach, String entry, PortalOpening source, PortalOpening observed, boolean requireLime,
            Codec<PalettedContainer<BlockState>> codec) {
        server.runCommand(run + "tp @a " + approach + " 0 0");
        context.waitFor(client -> client.level.dimension().identifier().toString().equals(source.dimension())
                && client.gui.screen() == null && PortalOpening.at(client.level, source.corner()).filter(source::equals).isPresent(), 240);
        ready.run();
        context.runOnClient(client -> AutomaticPreviews.enable(true));
        cooldown(server);
        server.runCommand(run + "tp @a " + entry + " 0 0");
        var file = NetherSnapshots.fileFor(cache, observed);
        context.waitFor(client -> client.level.dimension().identifier().toString().equals(observed.dimension())
                && client.gui.screen() == null && Files.isRegularFile(file), 320);
        try {
            var captured = SnapshotRegion.read(file, observed, codec);
            if (!source.equals(captured.destination()) || (requireLime
                    ? !captured.blockState(LIME).orElseThrow().is(Blocks.CONCRETE.lime())
                    : PortalOpening.at("minecraft:the_nether", DEEP.corner(), captured::blockState, true).filter(DEEP::equals).isEmpty()))
                throw new AssertionError("Wrong native Nether route or uncaptured marker " + observed);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    static java.util.List<PreviewSession.PipBranchProof> proofs() {
        var active = field(PreviewSession.class, null, "active");
        if (active == null) return java.util.List.of();
        var paint = field(active.getClass(), active, "lastPipPaint");
        if (paint == null || !paint.getClass().getSimpleName().equals("PipBranchSignature")) return java.util.List.of();
        var proof = new java.util.ArrayList<PreviewSession.PipBranchProof>();
        addBorrowList((java.util.List<?>) field(paint.getClass(), paint, "roots"), proof);
        for (var children : (java.util.List<?>) field(paint.getClass(), paint, "children"))
            addBorrowList((java.util.List<?>) children, proof);
        return java.util.List.copyOf(proof);
    }

    private static void addBorrowList(java.util.List<?> borrows, java.util.List<PreviewSession.PipBranchProof> proofs) {
        for (var borrow : borrows) {
            var type = borrow.getClass();
            var edge = field(type, borrow, "source");
            long published = (long) field(edge.getClass(), edge, "published");
            if (published <= 0) continue;
            var prepared = (CachedPortalRoute.PreparedNested) field(edge.getClass(), edge, "prepared");
            var scene = field(edge.getClass(), edge, "scene");
            var target = (PreviewTarget) field(scene.getClass(), scene, "target");
            if (prepared == null || target == null) continue;
            var opening = prepared.nether() == null ? prepared.end() : prepared.nether();
            var mask = (PipScreenMask) field(type, borrow, "mask");
            int depth = (int) field(type, borrow, "depth");
            proofs.add(new PreviewSession.PipBranchProof(depth, prepared.viewerDimension(), opening, mask, target.target(), published));
        }
    }

    private static Object field(Class<?> type, Object instance, String name) {
        try {
            var field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(instance);
        } catch (ReflectiveOperationException failure) { throw new AssertionError("Pinned test introspection missing " + name, failure); }
    }

    private static PreviewSession.PipBranchProof proof(Object opening) {
        return proofs().stream().filter(item -> opening.equals(item.opening())).findFirst().orElse(null);
    }

    private record Palette(int emerald, int cyan, int lime, java.util.List<String> salientRgb) {}

    private static Palette targetPalette(ClientGameTestContext context, com.mojang.blaze3d.pipeline.RenderTarget target) {
        var result = new CompletableFuture<Palette>();
        context.runOnClient(client -> Screenshot.takeScreenshot(target, image -> {
            try (image) {
                int emerald = 0, cyan = 0, lime = 0;
                var salient = new java.util.HashMap<Integer, Integer>();
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    int value = image.getPixel(x, y), r = value >>> 16 & 255, g = value >>> 8 & 255, b = value & 255;
                    if (g > 70 && g > r + 26 && g > b + 22 && r <= b + 22) emerald++;
                    if (g > 45 && b > 45 && g > r * 1.45 && b > r * 1.45) cyan++;
                    if (g > 80 && g > r + 35 && r > b + 25) lime++;
                    // Log quantized chromatic colors independently of the pass thresholds, including dark texture.
                    if (Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) >= 18)
                        salient.merge(value & 0xf8f8f8, 1, Integer::sum);
                }
                var colors = salient.entrySet().stream().sorted(java.util.Map.Entry.<Integer, Integer>comparingByValue()
                        .reversed()).limit(8).map(e -> String.format("%06x×%d", e.getKey(), e.getValue())).toList();
                result.complete(new Palette(emerald, cyan, lime, colors));
            } catch (RuntimeException failure) { result.completeExceptionally(failure); }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static int[] readback(ClientGameTestContext context, PreviewSession.PipBranchProof left,
            PreviewSession.PipBranchProof right, PreviewSession.PipBranchProof deep) {
        var result = new CompletableFuture<int[]>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                var seen = new int[3];
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    boolean a = left.mask().containsPixel(x, y), b = right.mask().containsPixel(x, y);
                    boolean c = deep.mask().containsPixel(x, y);
                    if (a == b) continue;
                    int value = image.getPixel(x, y), r = value >>> 16 & 255, g = value >>> 8 & 255, blue = value & 255;
                    if (a && c && g > 80 && g > r + 35 && r > blue + 25) seen[2]++;
                    if (a && !c && g > 70 && g > r + 26 && g > blue + 22 && r <= blue + 22) seen[0]++;
                    if (b && g > 45 && blue > 45 && g > r * 1.45 && blue > r * 1.45) seen[1]++;
                }
                result.complete(seen);
            } catch (RuntimeException failure) { result.completeExceptionally(failure); }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static PortalOpening opening(String dimension, int x, int y, int z) {
        return new PortalOpening(dimension, new BlockPos(x, y, z), Direction.Axis.X, 3, 3);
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
