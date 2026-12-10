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
import java.util.concurrent.CompletableFuture;

/** A straight four-aperture sightline over scoped, exact saved Nether links. No production activation. */
@SuppressWarnings("UnstableApiUsage")
public final class PipVerticalTest implements FabricClientGameTest {
    private static final String OW = "execute in minecraft:overworld run ";
    private static final String N = "execute in minecraft:the_nether run ";
    private static final PortalOpening OUTSIDE = ow(-8, 2, 16);
    private static final PortalOpening A0 = nether(-8, 2, 16);
    private static final PortalOpening A1 = nether(-8, 6, 16);
    private static final PortalOpening B0 = ow(-8, 22, 16);
    private static final PortalOpening B1 = ow(-10, 26, 20);
    private static final PortalOpening C0 = nether(-10, 42, 20);
    private static final PortalOpening C1 = new PortalOpening("minecraft:the_nether",
            new BlockPos(-10, 144, 46), Direction.Axis.X, 21, 17);
    private static final PortalOpening D0 = new PortalOpening("minecraft:overworld",
            new BlockPos(-10, 144, 62), Direction.Axis.X, 21, 17);

    @Override public void runTest(ClientGameTestContext context) {
        if (!Boolean.getBoolean("clientSidePortals.testPipVertical")) return;
        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            var cache = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            context.runOnClient(client -> {
                if (client.options.getSoundSourceVolume(SoundSource.MASTER) != 0f)
                    throw new AssertionError("The disposable client was not muted");
                // This phase measures unchanged input; don't introduce an easing
                // FOV animation or camera bob from entering/stopping creative flight.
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
            server.runCommand(OW + "forceload add -16 -16 15 79");
            server.runCommand(N + "forceload add -16 -16 31 63");
            context.waitTicks(42);
            // This is a static-corridor test. Remove unrelated natural fire/lava
            // even in partially visible surrounding sections included by the snapshot.
            for (int bottom = 96; bottom < 168; bottom += 8) {
                server.runCommand(N + "fill -16 " + bottom + " -16 31 " + (bottom + 7) + " 63 minecraft:air");
            }
            for (var portal : new PortalOpening[] {OUTSIDE, A0, A1, B0, B1, C0, C1, D0}) fillPortal(server, portal);
            marker(server, N, "red_concrete", -12, 8, -9);
            marker(server, N, "red_concrete", 8, 8, 11);
            marker(server, OW, "blue_concrete", -14, 28, -11);
            marker(server, OW, "blue_concrete", 10, 28, 13);
            marker(server, N, "yellow_concrete", -14, 48, -11);
            marker(server, N, "yellow_concrete", 11, 48, 14);
            marker(server, OW, "lime_concrete", -9, 68, 9);
            server.runCommand(N + "fill -13 150 7 12 150 7 minecraft:light[level=15]");
            server.runCommand(N + "fill -15 150 47 15 150 47 minecraft:light[level=15]");

            capture(context, world.getConnection()::waitForChunksRender, server, cache, OUTSIDE, A0, 4);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, A1, B0, 24);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, B1, C0, 44);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, C1, D0, 64);

            position(server, OW, -1.5, 0);
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                    && client.gui.screen() == null && Math.abs(client.player.getZ() + 1.5) < .03, 240);
            var size = context.computeOnClient(client -> new int[] {
                    client.gameRenderer.mainRenderTarget().width, client.gameRenderer.mainRenderTarget().height});
            long loaded = context.computeOnClient(client -> PreviewSession.pipIndexedLinkCount());
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            try {
                context.waitFor(client -> PreviewSession.isPreparedFor(client.level, OUTSIDE), 180);
                context.waitFor(client -> PreviewSession.pipLastDraw().size() >= 4, 360);
            } catch (AssertionError timeout) {
                throw new AssertionError(context.computeOnClient(client -> "eye=" + client.player.getEyePosition()
                        + ", yaw/pitch=" + client.player.getYRot() + "/" + client.player.getXRot()
                        + ", active=" + PreviewSession.isActiveFor(client.level, OUTSIDE)
                        + ", visible=" + PreviewSession.pipStageSummary()), timeout);
            }
            var extents = context.computeOnClient(client -> PreviewSession.pipLastDraw());
            if (extents.size() != 4 || extents.get(0).width() != size[0] || extents.get(0).height() != size[1]
                    || extents.get(1).width() != size[0] || extents.get(1).height() != size[1]
                    || extents.get(2).width() >= size[0] || extents.get(2).height() >= size[1]
                    || extents.get(3).width() >= extents.get(2).width()
                    || extents.get(3).height() >= extents.get(2).height())
                throw new AssertionError("Expected native-density depths 1–2 and lower target extents at 3–4: " + extents);
            var counts = colors(context);
            if (Arrays.stream(counts).anyMatch(pixels -> pixels < 20))
                throw new AssertionError("Expected red / blue / yellow / lime terrain at all four depths: " + Arrays.toString(counts));
            if (context.computeOnClient(client -> PreviewSession.pipIndexedLinkCount()) != loaded + 3)
                throw new AssertionError("Expected the three exact child links to be indexed once each");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP accepted four native/reduced depth targets {}; red/blue/yellow/lime pixels {}; three child links indexed",
                    extents, Arrays.toString(counts));
            // Camera is held still before checking idle reuse, then turned completely away.
            context.waitTicks(15);
            long steady = context.computeOnClient(client -> PreviewSession.pipDrawCount());
            context.waitTicks(6);
            if (context.computeOnClient(client -> PreviewSession.pipDrawCount()) != steady)
                throw new AssertionError("Stationary unchanged pipeline kept repainting child textures: "
                        + context.computeOnClient(client -> PreviewSession.pipLastDirty()));
            position(server, OW, -1.5, 180);
            context.waitFor(client -> Math.abs(client.player.getYRot()) > 170, 80);
            long far = context.computeOnClient(client -> PreviewSession.pipDrawCount());
            context.waitTicks(8);
            if (context.computeOnClient(client -> PreviewSession.pipDrawCount()) != far)
                throw new AssertionError("Turning away still painted PIP children");
            position(server, OW, -1.5, 0);
            context.waitFor(client -> client.player.getYRot() == 0, 80);
            context.waitTicks(6);
            var returning = colors(context);
            if (Arrays.stream(returning).anyMatch(pixels -> pixels < 20)
                    || context.computeOnClient(client -> PreviewSession.pipIndexedLinkCount()) != loaded + 3)
                throw new AssertionError("Returning view lost pixels or reopened its links: " + Arrays.toString(returning));
            assertForeground(context, server);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP four actual aperture levels (red/blue/yellow/lime) pixels={}, target extents={}, returned pixels={}, exactly three indexed links",
                    Arrays.toString(counts), extents, Arrays.toString(returning));
        }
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

    private static void assertForeground(ClientGameTestContext context, TestServerContext server) {
        boolean alreadyHidden = context.computeOnClient(client -> client.gui.hud.isHidden());
        if (!alreadyHidden) context.runOnClient(client -> client.gui.hud.toggle());
        try {
            // Do not count the in-game crosshair as corrupt terrain pixels.
            context.waitTicks(4);
            var before = sampleCenter(context);
            if (before.lime < 75) throw new AssertionError("Expected the deepest green landmark in the control: " + before);
            server.runCommand(OW + "fill -1 151 0 1 153 0 minecraft:snow_block");
            context.waitFor(client -> client.level.getBlockState(new BlockPos(0, 152, 0))
                    .is(net.minecraft.world.level.block.Blocks.SNOW_BLOCK), 100);
            context.waitTicks(8);
            var blocked = sampleCenter(context);
            if (blocked.white < 75 || blocked.portalPalette != 0)
                throw new AssertionError("Deep PIP pixels covered opaque nearer host terrain: " + blocked);
            server.runCommand(OW + "fill -1 151 0 1 153 0 minecraft:air");
            context.waitFor(client -> client.level.getBlockState(new BlockPos(0, 152, 0)).isAir(), 90);
            context.waitTicks(5);
            var revealed = sampleCenter(context);
            if (revealed.lime < 75) throw new AssertionError("Deep PIP did not resume after removing near terrain: " + revealed);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP host depth witness: {} deepest pixels before, {} opaque host pixels with {} leaked palette pixels, {} deepest pixels restored",
                    before.lime, blocked.white, blocked.portalPalette, revealed.lime);
        } finally {
            if (!alreadyHidden) context.runOnClient(client -> client.gui.hud.toggle());
        }
    }

    private record CenterPixels(int white, int lime, int portalPalette) {}

    private static CenterPixels sampleCenter(ClientGameTestContext context) {
        var result = new CompletableFuture<CenterPixels>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int white = 0, lime = 0, colored = 0;
                int x0 = image.getWidth() / 2, y0 = image.getHeight() / 2;
                for (int y = y0 - 4; y <= y0 + 4; y++) for (int x = x0 - 4; x <= x0 + 4; x++) {
                    int rgb = image.getPixel(x, y);
                    int r = rgb >>> 16 & 255, g = rgb >>> 8 & 255, b = rgb & 255;
                    if (r > 100 && Math.abs(r - g) < 15 && Math.abs(g - b) < 15) white++;
                    if (g >= 75 && g > r * 1.4 && g > b * 1.7) lime++;
                    if (r >= 75 && r > g * 1.9 && r > b * 1.8
                            || b >= 75 && b > r * 1.7 && b > g * 1.65
                            || r >= 75 && g >= 61 && r > b * 1.8 && g > b * 1.65 && r > g * .87
                            || g >= 75 && g > r * 1.4 && g > b * 1.7) colored++;
                }
                result.complete(new CenterPixels(white, lime, colored));
            } catch (RuntimeException failure) { result.completeExceptionally(failure); }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static int[] colors(ClientGameTestContext context) {
        var result = new CompletableFuture<int[]>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int[] colors = new int[4];
                for (int y = image.getHeight() / 8; y < image.getHeight() * 7 / 8; y++)
                    for (int x = image.getWidth() / 12; x < image.getWidth() * 11 / 12; x++) {
                        int pixel = image.getPixel(x, y);
                        int r = pixel >>> 16 & 255, g = pixel >>> 8 & 255, b = pixel & 255;
                        if (r >= 75 && r > g * 1.9 && r > b * 1.8) colors[0]++;
                        else if (b >= 75 && b > r * 1.7 && b > g * 1.65) colors[1]++;
                        else if (r >= 75 && g >= 61 && r > b * 1.8 && g > b * 1.65 && r > g * .87) colors[2]++;
                        else if (g >= 75 && g > r * 1.4 && g > b * 1.7) colors[3]++;
                    }
                result.complete(colors);
            } catch (RuntimeException error) { result.completeExceptionally(error); }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }
}
