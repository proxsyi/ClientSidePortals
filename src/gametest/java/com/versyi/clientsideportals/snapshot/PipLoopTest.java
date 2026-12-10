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

/** An aligned repeated route with distinct projected portal states in a disposable world. */
@SuppressWarnings("UnstableApiUsage")
public final class PipLoopTest implements FabricClientGameTest {
    private static final String OW = "execute in minecraft:overworld run ";
    private static final String N = "execute in minecraft:the_nether run ";


    private static final PortalOpening ROOT = ow(-9, 0, 18), N_ARRIVE = nether(-9, 0, 18);
    private static final PortalOpening N_REPEAT = nether(-9, 8, 18), O_ARRIVE = ow(-9, 16, 18);
    private static final PortalOpening O_REPEAT = ow(-9, 24, 18);

    @Override public void runTest(ClientGameTestContext context) {
        if (!Boolean.getBoolean("clientSidePortals.testPipLoop")) return;
        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            var cache = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            context.runOnClient(client -> {
                if (client.options.getSoundSourceVolume(SoundSource.MASTER) != 0f)
                    throw new AssertionError("Loop fixture audio must be muted");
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
            server.runCommand(OW + "forceload add -32 -16 31 47");
            server.runCommand(N + "forceload add -32 -16 31 47");
            context.waitTicks(42);
            for (int y = 133; y <= 163; y += 6) {
                server.runCommand(N + "fill -24 " + y + " -16 23 " + (y + 5) + " 47 minecraft:air");
                server.runCommand(OW + "fill -24 " + y + " -16 23 " + (y + 5) + " 47 minecraft:air");
            }
            for (var aperture : new PortalOpening[] {ROOT, N_ARRIVE, N_REPEAT, O_ARRIVE, O_REPEAT}) fillPortal(server, aperture);
            ring(server, N, 8, "red_concrete");
            ring(server, OW, 24, "blue_concrete");
            server.runCommand(N + "fill -13 149 7 -10 154 7 minecraft:light[level=15]");
            server.runCommand(N + "fill 9 149 7 12 154 7 minecraft:light[level=15]");
            capture(context, world.getConnection()::waitForChunksRender, server, cache, ROOT, N_ARRIVE, 4);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, N_REPEAT, O_ARRIVE, 20);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, O_REPEAT, N_ARRIVE, 4);
            position(server, OW, -1.5, 0);
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                    && client.gui.screen() == null && Math.abs(client.player.getZ() + 1.5) < .03, 240);
            long initialLinks = context.computeOnClient(client -> PreviewSession.pipIndexedLinkCount());
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            try {
                context.waitFor(client -> proof(8) != null, 420);
            } catch (AssertionError timeout) {
                throw new AssertionError(context.computeOnClient(client -> "Repeated aperture did not reach depth 8: "
                        + describe(PreviewSession.pipBranchProofs()) + ", " + PreviewSession.pipStageSummary()), timeout);
            }
            var path = context.computeOnClient(client -> java.util.stream.IntStream.rangeClosed(2, 8)
                    .mapToObj(PipLoopTest::proof).toList());
            var targets = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            double priorPixels = Double.POSITIVE_INFINITY;
            for (var view : path) {
                if (view == null) throw new AssertionError("Missing intermediate repeated aperture");
                var expected = (view.depth() & 1) == 0 ? N_REPEAT : O_REPEAT;
                if (!view.opening().equals(expected) || !targets.add(view.target()))
                    throw new AssertionError("Repeated geometries borrowed the wrong output: " + describe(path));
                var area = view.mask().coverage().coveredPixels();
                if (area >= priorPixels || area < 1)
                    throw new AssertionError("Expected distinct shrinking non-terminal coverage: " + describe(path));
                priorPixels = area;
            }
            long links = context.computeOnClient(client -> PreviewSession.pipIndexedLinkCount());
            if (links != initialLinks + 2)
                throw new AssertionError("Repeating two observed routes re-opened files " + (links - initialLinks) + " times");
            var colors = ringReadback(context, path);
            if (Arrays.stream(colors).anyMatch(count -> count < 20))
                throw new AssertionError("Expected alternating red/blue pixels down exact repeated mask rings: "
                        + Arrays.toString(colors) + " " + describe(path));
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP aligned repeated route reached depth 8 without texture self-feedback, two exact links, outer-to-inner ring pixels={}, {}",
                    Arrays.toString(colors), describe(path));
        }
    }

    private static java.util.List<String> describe(java.util.List<PreviewSession.PipBranchProof> path) {
        return path.stream().map(view -> view == null ? "missing" : "depth=" + view.depth()
                + " area=" + Math.round(view.mask().coverage().coveredPixels()) + " target=" + view.target().width
                + "×" + view.target().height + " aperture=" + view.opening()).toList();
    }

    private static PreviewSession.PipBranchProof proof(int depth) {
        return PreviewSession.pipBranchProofs().stream().filter(view -> view.depth() == depth).findFirst().orElse(null);
    }

    private static int[] ringReadback(ClientGameTestContext context, java.util.List<PreviewSession.PipBranchProof> path) {
        var result = new java.util.concurrent.CompletableFuture<int[]>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                var counts = new int[path.size() - 1];
                for (int layer = 0; layer < counts.length; layer++) {
                    var current = path.get(layer).mask();
                    var next = path.get(layer + 1).mask();
                    var bounds = current.coverage();
                    for (int y = (int) Math.floor(bounds.top()); y < Math.ceil(bounds.bottom()) && y < image.getHeight(); y++)
                        for (int x = (int) Math.floor(bounds.left()); x < Math.ceil(bounds.right()) && x < image.getWidth(); x++) {
                            if (!current.containsPixel(x, y) || next.containsPixel(x, y)) continue;
                            int color = image.getPixel(x, y), r = color >>> 16 & 255, g = color >>> 8 & 255, b = color & 255;
                            boolean blue = (layer & 1) == 0;
                            if (blue ? b > 65 && b > r * 1.7 && b > g * 1.25
                                    : r > 55 && r > g * 1.6 && r > b * 1.6) counts[layer]++;
                        }
                }
                result.complete(counts);
            } catch (RuntimeException failure) { result.completeExceptionally(failure); }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void ring(TestServerContext server, String dimension, int z, String block) {
        marker(server, dimension, block, -15, z, -11);
        marker(server, dimension, block, 10, z, 14);
        server.runCommand(dimension + "fill -15 141 " + z + " 14 143 " + z + " minecraft:" + block);
        server.runCommand(dimension + "fill -15 160 " + z + " 14 162 " + z + " minecraft:" + block);
    }

    private static void capture(ClientGameTestContext context, Runnable waitForChunks, TestServerContext server, Path cache,
                                PortalOpening viewer, PortalOpening destination, int z) {
        position(server, destination.dimension().equals("minecraft:overworld") ? OW : N, z, 0);
        context.waitFor(client -> client.level.dimension().identifier().toString().equals(destination.dimension())
                && client.gui.screen() == null && Math.abs(client.player.getZ() - z) < .03
                && PortalOpening.at(client.level, destination.corner()).filter(destination::equals).isPresent(), 240);
        waitForChunks.run();
        var repeated = destination.dimension().equals("minecraft:overworld") ? O_REPEAT : N_REPEAT;
        if (!context.computeOnClient(client -> PortalOpening.at(client.level, repeated.corner()).filter(repeated::equals).isPresent()))
            throw new AssertionError("The fixture removed its own visible repeated portal before capture: " + repeated);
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
        // Valid frames still exist after putting decorative color around them;
        // neighbor updates are allowed to remove a free-standing portal.
        server.runCommand(dimension + "fill " + (p.getX() - 1) + " " + (p.getY() - 1) + " " + p.getZ() + " "
                + (p.getX() + portal.width()) + " " + (p.getY() + portal.height()) + " " + p.getZ()
                + " minecraft:obsidian");
        server.runCommand(dimension + "fill " + p.getX() + " " + p.getY() + " " + p.getZ() + " "
                + (p.getX() + portal.width() - 1) + " " + (p.getY() + portal.height() - 1) + " " + p.getZ()
                + " minecraft:air");
        server.runCommand(dimension + "setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " minecraft:fire");
    }

    private static PortalOpening ow(int x, int z, int width) { return opening("minecraft:overworld", x, z, width); }
    private static PortalOpening nether(int x, int z, int width) { return opening("minecraft:the_nether", x, z, width); }
    private static PortalOpening opening(String dimension, int x, int z, int width) {
        return new PortalOpening(dimension, new BlockPos(x, 145, z), Direction.Axis.X, width, 14);
    }

}
