package com.versyi.clientsideportals.snapshot;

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

/** Stock Nether outer → End entrance → End exit; every saved link is observed through actual vanilla travel. */
@SuppressWarnings("UnstableApiUsage")
public final class PipMixedTest implements FabricClientGameTest {
    private record PipObservation(java.util.List<PreviewSession.PipDepth> sizes, int framebufferWidth,
                                 int framebufferHeight, int[] colors) {}

    private static final String OW = "execute in minecraft:overworld run ";
    private static final String N = "execute in minecraft:the_nether run ";
    private static final String END = "execute in minecraft:the_end run ";
    private static final PortalOpening OUTER = new PortalOpening("minecraft:the_nether",
            new BlockPos(4, 65, 2), Direction.Axis.X, 8, 5);
    private static final PortalOpening ARRIVE = new PortalOpening("minecraft:overworld",
            new BlockPos(60, 85, 2), Direction.Axis.X, 8, 5);
    private static final BlockPos ENTRANCE = new BlockPos(64, 85, 6);
    private static final BlockPos EXIT = new BlockPos(94, 49, 0);

    @Override public void runTest(ClientGameTestContext context) {
        if (!Boolean.getBoolean("clientSidePortals.testPipMixed")) return;
        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            var cache = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            context.runOnClient(client -> {
                if (client.options.getSoundSourceVolume(SoundSource.MASTER) != 0f)
                    throw new AssertionError("The disposable graphics client is not muted");
                client.options.fovEffectScale().set(0d);
                client.options.bobView().set(false);
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            server.runCommand("gamemode creative @a");
            server.runCommand("gamerule minecraft:advance_time false");
            server.runCommand("gamerule minecraft:advance_weather false");
            server.runCommand(OW + "weather clear");
            server.runCommand(OW + "time set noon");
            server.runCommand(OW + "forceload add 48 -16 79 63");
            server.runCommand(N + "forceload add -16 -16 15 15");
            server.runCommand(END + "forceload add 80 -16 111 15");
            context.waitTicks(38);
            server.runCommand(OW + "fill 56 85 -5 72 96 12 minecraft:air");
            server.runCommand(OW + "fill 56 84 -5 72 84 12 minecraft:stone");
            server.runCommand(OW + "fill 57 87 9 71 93 9 minecraft:red_concrete");
            server.runCommand(OW + "fill 63 85 5 65 85 7 minecraft:end_portal");
            server.runCommand(OW + "fill 58 85 30 72 96 47 minecraft:air");
            server.runCommand(OW + "fill 58 84 30 72 84 47 minecraft:stone");
            server.runCommand(OW + "fill 58 85 40 72 95 40 minecraft:lime_concrete");
            server.runCommand("spawnpoint @a 64 85 34 0 0");
            frame(server, OW, ARRIVE);

            server.runCommand(N + "fill 0 65 -4 15 78 10 minecraft:air");
            server.runCommand(N + "fill 0 64 -4 15 64 10 minecraft:polished_blackstone_bricks");
            frame(server, N, OUTER);

            server.runCommand(END + "fill 90 49 -7 105 62 7 minecraft:air");
            server.runCommand(END + "fill 90 48 -7 105 48 7 minecraft:stone");
            server.runCommand(END + "fill 93 49 -1 95 49 1 minecraft:end_portal");

            long endCaptures = EndSnapshotCapture.completedCount();
            server.runCommand(OW + "tp @a 64.5 85 3.9 0 9");
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                    && client.level.getBlockState(ENTRANCE).is(Blocks.END_PORTAL), 240);
            var entrance = context.computeOnClient(client -> EndPortalPatch.at(client.level, ENTRANCE).orElseThrow());
            clearCooldown(server);
            // The initial 0/9 arrival points away from the End exit in the nested view.
            // Record a camera pose whose projected exit footprint intersects that viewport.
            server.runCommand(OW + "tp @a 64.5 85 6.5 60 -42");
            context.waitFor(client -> client.level.dimension().equals(Level.END) && client.gui.screen() == null, 320);
            // Set the cyan witness after vanilla has created the End arrival platform, before capture settles.
            server.runCommand(END + "fill 96 49 -1 98 49 1 minecraft:cyan_concrete");
            context.waitFor(client -> EndSnapshotCapture.completedCount() > endCaptures, 320);
            var exit = context.computeOnClient(client -> EndPortalPatch.at(client.level, EXIT).orElseThrow());
            clearCooldown(server);
            server.runCommand(END + "tp @a 94.5 49 0.5 90 9");
            context.waitFor(client -> client.gui.screen() instanceof WinScreen
                    || client.level.dimension().equals(Level.OVERWORLD), 300);
            context.runOnClient(client -> {
                if (client.gui.screen() instanceof WinScreen credits) credits.onClose();
            });
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD) && client.gui.screen() == null
                    && EndSnapshotCapture.completedCount() > endCaptures + 1, 340);

            var codec = PalettedContainer.codecRW(BlockState.CODEC,
                    Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
            verifyEnd(cache, entrance, codec, "minecraft:the_end", EXIT);
            verifyEndBlock(cache, entrance, codec, new BlockPos(98, 49, 0),
                    net.minecraft.core.registries.BuiltInRegistries.BLOCK.getValue(
                            net.minecraft.resources.Identifier.withDefaultNamespace("cyan_concrete")));
            verifyEnd(cache, exit, codec, "minecraft:overworld", new BlockPos(64, 89, 40));

            // Vanilla Nether crossing from the Overworld teaches the viewing portal in the Nether.
            // Near-side portals meet the usual scale/search, with no End↔Nether record.
            server.runCommand(OW + "tp @a 64.25 85 0.6 0 9");
            context.waitFor(client -> Math.abs(client.player.getZ() - .6) < .03
                    && PortalOpening.at(client.level, ARRIVE.corner()).filter(ARRIVE::equals).isPresent(), 200);
            world.getConnection().waitForChunksRender();
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            clearCooldown(server);
            server.runCommand(OW + "tp @a 64.25 85 2.5 0 9");
            var outerFile = NetherSnapshots.fileFor(cache, OUTER);
            context.waitFor(client -> client.level.dimension().equals(Level.NETHER)
                    && client.gui.screen() == null && Files.isRegularFile(outerFile), 300);
            try {
                var observed = SnapshotRegion.read(outerFile, OUTER, codec);
                if (!ARRIVE.equals(observed.destination())
                        || EndPortalPatch.at("minecraft:overworld", ENTRANCE, observed::blockState).filter(entrance::equals).isEmpty())
                    throw new AssertionError("Actual Nether snapshot did not contain the exact Overworld End entrance");
            } catch (IOException failure) { throw new UncheckedIOException(failure); }

            // The inherited one-child sampler uses five fractions per axis. The measured root
            // bounds had their center sample at NDC Y=.111; the portal center was -.044 at
            // 9 degrees, between samples. Recompute the projected lower frame edge too:
            // 25 degrees brings the projected tile and the moving sample row together.
            server.runCommand(N + "tp @a 8.25 65 0.62 0 25");
            context.waitFor(client -> Math.abs(client.player.getZ() - .62) < .04, 100);
            long needs = 3;
            try {
                context.waitFor(client -> PreviewSession.pipLastDraw().size() >= needs, 420);
            } catch (AssertionError timeout) {
                throw new AssertionError(context.computeOnClient(client -> "Mixed fixture did not reach three visible depths: "
                        + PreviewSession.pipStageSummary()), timeout);
            }
            var sample = pixels(context);
            var sizes = sample.sizes();
            long framebufferPixels = (long) sample.framebufferWidth() * sample.framebufferHeight();
            long renderPixels = sizes.stream().mapToLong(target ->
                    (long) target.width() * target.height()).sum();
            boolean mixedDepths = sizes.size() == 3 && sizes.get(0).depth() == 1
                    && sizes.get(1).depth() == 2 && sizes.get(2).depth() == 3;
            double endAspect = EndViewTransform.Aperture.of(entrance).columns()
                    / (double) EndViewTransform.Aperture.of(entrance).rows();
            int nativeDepth2Width = Math.max(1, Math.min(sample.framebufferWidth(),
                    (int) Math.round(sample.framebufferHeight() * endAspect)));
            int nativeDepth2Height = Math.max(1, Math.min(sample.framebufferHeight(),
                    (int) Math.round(sample.framebufferWidth() / endAspect)));
            boolean nativeFirstTwo = sizes.size() == 3
                    && sizes.get(0).width() == sample.framebufferWidth()
                    && sizes.get(0).height() == sample.framebufferHeight()
                    && sizes.get(1).width() == nativeDepth2Width
                    && sizes.get(1).height() == nativeDepth2Height;
            boolean squareTargets = sizes.size() == 3 && sizes.get(1).width() == sizes.get(1).height()
                    && sizes.get(2).width() == sizes.get(2).height()
                    && sizes.get(2).width() <= sizes.get(1).width();
            if (!mixedDepths || !nativeFirstTwo || !squareTargets || renderPixels > 8 * framebufferPixels
                    || Arrays.stream(sample.colors()).anyMatch(count -> count < 20)) {
                throw new AssertionError("Mixed route must retain three depths, native host/End density for "
                        + "depths 1–2, stay within the 8x render-pixel envelope, and retain red/cyan/green landmarks: targets=" + sizes
                        + ", expected depth 1=" + sample.framebufferWidth() + "x" + sample.framebufferHeight()
                        + ", expected depth 2=" + nativeDepth2Width + "x" + nativeDepth2Height
                        + ", framebuffer=" + sample.framebufferWidth() + "x" + sample.framebufferHeight()
                        + ", renderPixels=" + renderPixels + "/" + (8 * framebufferPixels)
                        + ", pixels=" + Arrays.toString(sample.colors()));
            }
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP observed mixed Nether → End entrance → End exit within render-pixel budget: targets={}, "
                            + "renderPixels={}/{}; red/cyan/green readback={}",
                    sizes, renderPixels, 8 * framebufferPixels, Arrays.toString(sample.colors()));
        }
    }

    private static void verifyEnd(Path cache, EndPortalPatch opening,
                                  com.mojang.serialization.Codec<PalettedContainer<BlockState>> codec, String destination,
                                  BlockPos witness) {
        try {
            var file = NetherSnapshots.fileFor(cache.resolve("end-routes"), opening.key());
            var observed = SnapshotRegion.readEnd(file, opening, codec);
            if (!destination.equals(observed.region().destinationDimension())
                    || observed.region().blockState(witness).filter(state -> !state.isAir()).isEmpty())
                throw new AssertionError("Stock End route " + opening + " did not contain witness " + witness);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private static void verifyEndBlock(Path cache, EndPortalPatch opening,
                                       com.mojang.serialization.Codec<PalettedContainer<BlockState>> codec,
                                       BlockPos position, Block expected) {
        try {
            var observed = SnapshotRegion.readEnd(NetherSnapshots.fileFor(cache.resolve("end-routes"), opening.key()), opening, codec);
            var actual = observed.region().blockState(position);
            var state = actual.orElse(Blocks.AIR.defaultBlockState());
            long column = net.minecraft.world.level.ChunkPos.pack(position.getX() >> 4, position.getZ() >> 4);
            if (!state.is(expected)) throw new AssertionError("End snapshot witness at " + position
                    + " expected " + expected + " but observed " + state + ", present=" + actual.isPresent()
                    + ", anchor=" + observed.region().destinationAnchor() + ", capturedColumns="
                    + observed.region().columns().size() + ", witnessColumnCaptured="
                    + observed.region().columns().contains(column) + ", minY=" + observed.region().minBlockY()
                    + ", height=" + observed.region().height());
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private static void clearCooldown(TestServerContext server) {
        server.runOnServer(instance -> instance.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
    }

    private static void frame(TestServerContext server, String run, PortalOpening opening) {
        var p = opening.corner();
        int x = p.getX(), y = p.getY(), z = p.getZ(), w = opening.width(), h = opening.height();
        server.runCommand(run + "fill " + (x - 1) + " " + (y - 1) + " " + z + " " + (x + w)
                + " " + (y + h) + " " + z + " minecraft:obsidian");
        server.runCommand(run + "fill " + x + " " + y + " " + z + " " + (x + w - 1) + " " + (y + h - 1) + " " + z + " minecraft:air");
        server.runCommand(run + "setblock " + x + " " + y + " " + z + " minecraft:fire");
    }

    private static PipObservation pixels(ClientGameTestContext context) {
        var screenshot = System.getProperty("clientSidePortals.mediaDir");
        Path output = screenshot == null ? null : Path.of(screenshot).resolve("pip-mixed-main.png");
        if (output != null) {
            try { Files.createDirectories(output.getParent()); }
            catch (IOException failure) { throw new UncheckedIOException(failure); }
        }
        var result = new CompletableFuture<PipObservation>();
        context.runOnClient(client -> {
            var masks = PreviewSession.pipLastMasks();
            if (masks.size() != 3) throw new AssertionError("Missing exact root-space masks: " + masks.size());
            var sizes = PreviewSession.pipLastDraw();
            var target = client.gameRenderer.mainRenderTarget();
            int framebufferWidth = target.width, framebufferHeight = target.height;
            Screenshot.takeScreenshot(target, image -> {
            try (image) {
                if (output != null) image.writeToFile(output);
                var counts = new int[3];
                // Use projected portal geometry, never an arbitrary centered screenshot crop.
                var outer = masks.getFirst().coverage();
                for (int y = (int) Math.floor(outer.top()); y < Math.ceil(outer.bottom()) && y < image.getHeight(); y++) {
                    for (int x = (int) Math.floor(outer.left()); x < Math.ceil(outer.right()) && x < image.getWidth(); x++) {
                        int c = image.getPixel(x, y);
                        int r = c >>> 16 & 255, g = c >>> 8 & 255, b = c & 255;
                        if (!masks.get(0).containsPixel(x, y)) continue;
                        if (!masks.get(1).containsPixel(x, y)) {
                            if (r > 60 && r > g * 1.8 && r > b * 1.75) counts[0]++;
                        } else if (!masks.get(2).containsPixel(x, y)) {
                            if (g > 45 && b > 45 && g > r * 1.45 && b > r * 1.45) counts[1]++;
                        } else if (g > 60 && g > b * 1.7 && g > r * 1.35) counts[2]++;
                    }
                }
                result.complete(new PipObservation(sizes, framebufferWidth, framebufferHeight, counts));
            } catch (IOException | RuntimeException failure) { result.completeExceptionally(failure); }
            });
        });
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }
}
