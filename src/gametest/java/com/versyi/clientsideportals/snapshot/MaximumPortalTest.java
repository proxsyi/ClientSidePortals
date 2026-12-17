package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.world.level.storage.LevelResource;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

/** Uses real fire ignition, dimension transfers, saved route validation and GPU readback. */
@SuppressWarnings("UnstableApiUsage")
public final class MaximumPortalTest implements FabricClientGameTest {
    private record EdgeRead(PortalOpening opening, boolean red, CompletableFuture<int[]> observations) {}
    private static final AtomicReference<EdgeRead> EDGE_READ = new AtomicReference<>();
    private static final PortalOpening OVERWORLD = maximum("minecraft:overworld", 81, 2);
    private static final boolean ROTATED = Boolean.getBoolean("clientSidePortals.testMaximumRotated");
    private static final PortalOpening NETHER = ROTATED ? new PortalOpening("minecraft:the_nether",
            new BlockPos(4, 59, -10), Direction.Axis.Z, PortalShape.MAX_WIDTH, PortalShape.MAX_HEIGHT)
            : maximum("minecraft:the_nether", 59, 4);

    @Override
    public void runTest(ClientGameTestContext context) {
        LevelRenderEvents.END_MAIN.register(render -> {
            var read = EDGE_READ.getAndSet(null);
            if (read == null) return;
            try {
                var camera = render.levelState().cameraRenderState;
                var transform = HostProjection.withView(camera.projectionMatrix, camera.viewRotationMatrix);
                var target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
                var origin = read.opening.corner();
                int width = read.opening.width(), height = read.opening.height();
                double[][] samples = {{0.75, 0.75}, {width - 0.75, 0.75}, {0.75, height - 0.75},
                        {width - 0.75, height - 0.75}, {width / 2.0, height / 2.0},
                        {-1.5, height / 2.0}, {width + 1.5, height / 2.0}};
                int[][] pixels = new int[samples.length][2];
                for (int i = 0; i < samples.length; i++) {
                    boolean axisX = read.opening.axis() == Direction.Axis.X;
                    double x = origin.getX() + (axisX ? samples[i][0] : 0.625);
                    double z = origin.getZ() + (axisX ? 0.375 : samples[i][0]);
                    var p = new Vector4f((float) (x - camera.pos.x),
                            (float) (origin.getY() + samples[i][1] - camera.pos.y),
                            (float) (z - camera.pos.z), 1).mul(transform);
                    if (!(p.w > 0) || Math.abs(p.x / p.w) > 0.99f || Math.abs(p.y / p.w) > 0.99f)
                        throw new AssertionError("Maximum aperture projection sample is outside the framebuffer: " + i);
                    pixels[i][0] = Math.round((p.x / p.w + 1) * (target.width - 1) / 2);
                    pixels[i][1] = Math.round((1 - p.y / p.w) * (target.height - 1) / 2);
                }
                Screenshot.takeScreenshot(target, image -> {
                    try (image) {
                        int[] counts = new int[pixels.length];
                        for (int i = 0; i < pixels.length; i++)
                            for (int dy = -2; dy <= 2; dy++)
                                for (int dx = -2; dx <= 2; dx++) {
                                    int argb = image.getPixel(pixels[i][0] + dx, pixels[i][1] + dy);
                                    int r = (argb >>> 16) & 255, g = (argb >>> 8) & 255, b = argb & 255;
                                    if (read.red ? r > Math.max(g, b) + 15 : g > Math.max(r, b) + 15) counts[i]++;
                                }
                        read.observations.complete(counts);
                    } catch (RuntimeException failure) {
                        read.observations.completeExceptionally(failure);
                    }
                });
            } catch (RuntimeException | AssertionError failure) {
                read.observations.completeExceptionally(failure);
            }
        });
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            var server = game.getServer();
            server.runCommand("forceload add -16 -16 15 31");
            server.runCommand("execute in minecraft:the_nether run forceload add -16 -16 31 31");
            context.waitTicks(30);
            server.runCommand("fill -15 81 -16 15 105 17 minecraft:air");
            server.runCommand("fill -15 80 -16 15 80 17 minecraft:stone");
            server.runCommand("execute in minecraft:the_nether run fill -15 59 -16 22 83 16 minecraft:air");
            server.runCommand("execute in minecraft:the_nether run fill -15 58 -16 22 58 16 minecraft:obsidian");
            UnequalFrameTest.setFrame(server, OVERWORLD);
            if (ROTATED) {
                server.runCommand("execute in minecraft:the_nether run fill 4 58 -11 4 80 11 minecraft:obsidian");
                server.runCommand("execute in minecraft:the_nether run fill 4 59 -10 4 79 10 minecraft:air");
                server.runCommand("execute in minecraft:the_nether run setblock 4 59 -10 minecraft:fire");
            } else UnequalFrameTest.setFrame(server, NETHER);
            server.runCommand("weather clear");
            server.runCommand("time set noon");
            // At the bottom outer tile the target ray can dip below the
            // opening before the marker wall. Keep the real frame's floor,
            // but clear the disposable marker sightline just behind it.
            server.runCommand("fill -15 77 3 15 80 4 minecraft:air");
            server.runCommand(ROTATED
                    ? "execute in minecraft:the_nether run fill 2 55 -15 3 58 15 minecraft:air"
                    : "execute in minecraft:the_nether run fill -15 55 5 15 58 6 minecraft:air");
            server.runCommand("fill -15 79 5 15 103 5 minecraft:lime_concrete");
            server.runCommand(ROTATED
                    ? "execute in minecraft:the_nether run fill 1 57 -15 1 81 15 minecraft:red_concrete"
                    : "execute in minecraft:the_nether run fill -15 57 7 15 81 7 minecraft:red_concrete");
            server.runCommand("fill -14 81 4 14 102 4 minecraft:light[level=15]");
            server.runCommand(ROTATED
                    ? "execute in minecraft:the_nether run fill 2 59 -14 2 80 14 minecraft:light[level=15]"
                    : "execute in minecraft:the_nether run fill -14 59 6 14 80 6 minecraft:light[level=15]");
            server.runCommand("fill 0 89 -15 1 89 -14 minecraft:stone");
            server.runCommand(ROTATED
                    ? "execute in minecraft:the_nether run fill 20 67 0 21 67 1 minecraft:obsidian"
                    : "execute in minecraft:the_nether run fill 0 67 -13 1 67 -12 minecraft:obsidian");
            var folder = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT)
                    .resolve("client-side-portals"));
            requireFullOpening(context, OVERWORLD);
            server.runCommand("gamemode survival @a");
            server.runCommand("tp @a 0.5 81 2.5 0 0");
            context.waitFor(client -> client.level != null && client.level.dimension() == Level.NETHER
                    && Files.isRegularFile(NetherSnapshots.fileFor(folder, NETHER)), 500);
            UnequalFrameTest.assertLink(folder, NETHER, OVERWORLD);
            requireFullOpening(context, NETHER);
            server.runCommand(ROTATED
                    ? "execute in minecraft:the_nether run tp @a 21.5 68 0.5 90 0"
                    : "execute in minecraft:the_nether run tp @a 0.5 68 -12.5 0 0");
            UnequalFrameTest.verifyAperture(context, NETHER, "maximum-nether-to-overworld", false);
            verifyOuterTiles(context, NETHER, false);
            context.waitTicks(320);
            server.runCommand(ROTATED
                    ? "execute in minecraft:the_nether run tp @a 4.5 59 0.5 90 0"
                    : "execute in minecraft:the_nether run tp @a 0.5 59 4.5 0 0");
            context.waitFor(client -> client.level != null && client.level.dimension() == Level.OVERWORLD
                    && Files.isRegularFile(NetherSnapshots.fileFor(folder, OVERWORLD)), 500);
            UnequalFrameTest.assertLink(folder, OVERWORLD, NETHER);
            server.runCommand("tp @a 0.5 90 -14.5 0 0");
            UnequalFrameTest.verifyAperture(context, OVERWORLD, "maximum-overworld-to-nether", false);
            verifyOuterTiles(context, OVERWORLD, true);
            verifyFrameBudget(context);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Maximum vanilla Nether aperture {}x{} rendered through real links both ways (axes {}/{}, JVM processors {})",
                    OVERWORLD.width(), OVERWORLD.height(), OVERWORLD.axis(), NETHER.axis(),
                    Runtime.getRuntime().availableProcessors());
        }
    }

    private static void verifyOuterTiles(ClientGameTestContext context, PortalOpening opening, boolean red) {
        var result = new CompletableFuture<int[]>();
        context.runOnClient(client -> EDGE_READ.set(new EdgeRead(opening, red, result)));
        context.waitFor(client -> result.isDone(), 100);
        var pixels = result.join();
        for (int i = 0; i < pixels.length; i++) {
            if ((i < 5 && pixels[i] < 15) || (i >= 5 && pixels[i] != 0))
                throw new AssertionError("Maximum aperture corner/center/outside color witness: "
                        + java.util.Arrays.toString(pixels) + " for " + opening.dimension());
        }
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Maximum aperture {} destination color: four corner tiles, center and two exterior controls {}",
                opening.dimension(), java.util.Arrays.toString(pixels));
    }

    private static void verifyFrameBudget(ClientGameTestContext context) {
        // Fair paired measurement: each of the three windows gets the same
        // post-transition settle (12 ticks) before sampling, so a transient
        // post-screenshot/post-prepare hitch from the preceding step cannot
        // bias one measurement relative to the others.
        context.waitTicks(12);
        String enabledBefore = FramePacing.measure(context);
        String disabled;
        context.runOnClient(client -> {
            AutomaticPreviews.enable(false);
            PreviewSession.stop();
        });
        try {
            context.waitTicks(12);
            disabled = FramePacing.measure(context);
        } finally {
            context.runOnClient(client -> AutomaticPreviews.enable(true));
        }
        context.waitFor(client -> PreviewSession.isPreparedFor(client.level, OVERWORLD), 220);
        context.waitTicks(12);
        String enabledAfter = FramePacing.measure(context);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Maximum aperture stationary wall-frame pacing (preview on / off / on, JVM processors {}): {} / {} / {}",
                Runtime.getRuntime().availableProcessors(), enabledBefore, disabled, enabledAfter);
    }

    private static PortalOpening maximum(String dimension, int y, int z) {
        return new PortalOpening(dimension, new BlockPos(-10, y, z), Direction.Axis.X,
                PortalShape.MAX_WIDTH, PortalShape.MAX_HEIGHT);
    }

    private static void requireFullOpening(ClientGameTestContext context, PortalOpening opening) {
        context.waitFor(client -> client.level != null
                && PortalOpening.at(client.level, opening.corner()).filter(opening::equals).isPresent()
                && PortalOpening.at(client.level, opening.corner()
                        .offset(opening.axis() == Direction.Axis.X ? opening.width() - 1 : 0,
                                opening.height() - 1,
                                opening.axis() == Direction.Axis.Z ? opening.width() - 1 : 0))
                        .filter(opening::equals).isPresent(), 200);
    }
}
