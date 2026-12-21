package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.client.renderer.blockentity.state.ChestRenderState.ChestMaterialType;
import net.minecraft.world.level.block.entity.LidBlockEntity;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Real matched Nether view through the complete production aperture and nearby native props. */
@SuppressWarnings("UnstableApiUsage")
public final class NetherAperturePropsTest implements FabricClientGameTest {
    private static final PortalOpening NETHER = new PortalOpening("minecraft:the_nether",
            new BlockPos(4, 65, 2), Direction.Axis.X, 8, 5);
    private static final PortalOpening OVERWORLD = new PortalOpening("minecraft:overworld",
            new BlockPos(60, 85, 2), Direction.Axis.X, 8, 5);
    private static final BlockPos CHEST = new BlockPos(9, 65, 8);
    private static final BlockPos ENDER_CHEST = new BlockPos(10, 65, 10);
    private static final BlockPos TRAPPED = new BlockPos(9, 65, 10);
    private static final BlockPos COPPER = new BlockPos(11, 65, 10);
    private static final BlockPos LEFT = new BlockPos(12, 65, 8);
    private static final BlockPos RIGHT = new BlockPos(13, 65, 8);
    private static final List<BlockPos> LIDS = List.of(CHEST, ENDER_CHEST, TRAPPED, COPPER, LEFT, RIGHT);

    // Only the test mod reads this switch; the other renderer regressions
    // still see real host particles. The test thread changes it on the client.
    private static boolean suppressHostPortalParticles;

    public static boolean suppressHostPortalParticles() { return suppressHostPortalParticles; }

    private static final List<Probe> PROBES = List.of(
            new Probe("boat/tops", 6.4f, 65.27f, 7.45f),
            new Probe("boat/side", 6.4f, 65.20f, 6.70f),
            new Probe("chest/lid", 9.45f, 65.88f, 8.48f),
            new Probe("chest/front", 9.30f, 65.53f, 8.05f),
            new Probe("floor/control", 8.25f, 65, 6.15f));

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")
                || Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        var previous = context.computeOnClient(client -> suppressHostPortalParticles);
        context.runOnClient(client -> suppressHostPortalParticles = true);
        try {
            runParityFixture(context);
        } finally {
            context.runOnClient(client -> suppressHostPortalParticles = previous);
        }
    }

    private static void runParityFixture(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            if (context.computeOnClient(client -> client.options.getSoundSourceVolume(net.minecraft.sounds.SoundSource.MASTER)) != 0f)
                throw new AssertionError("Fixture must launch muted");
            var server = world.getServer();
            var cache = context.computeOnClient(client -> {
                var scope = PortalCacheScope.current(client);
                if (scope == null) throw new AssertionError("Test world has no portal cache scope");
                return scope.directory();
            });
            var nether = execute(NETHER);
            var overworld = execute(OVERWORLD);
            server.runCommand(overworld + "forceload add 48 -16 80 31");
            server.runCommand(nether + "forceload add -16 -16 31 31");
            context.waitTicks(45);
            server.runCommand(overworld + "fill 58 85 -1 70 94 9 minecraft:air");
            server.runCommand(overworld + "fill 58 84 -1 70 84 9 minecraft:stone");
            build(server, OVERWORLD, true);
            server.runCommand(nether + "fill 0 65 -1 15 76 15 minecraft:air");
            server.runCommand(nether + "fill 0 64 -1 15 64 15 minecraft:polished_blackstone_bricks");
            server.runCommand(nether + "fill 2 65 11 13 72 12 minecraft:netherrack");
            build(server, NETHER, false);
            server.runCommand("gamemode creative @a");
            server.runCommand(nether + "tp @a 8.25 65 0.62 0 7");
            context.waitFor(client -> client.level.dimension().equals(Level.NETHER)
                    && client.gui.screen() == null && Math.abs(client.player.getZ() - 0.62) < 0.02
                    && client.level.getBlockState(new BlockPos(8, 64, 6)).is(Blocks.POLISHED_BLACKSTONE_BRICKS), 240);
            world.getConnection().waitForChunksRender();
            server.runCommand(nether + "setblock 9 65 8 minecraft:chest[facing=north]");
            server.runCommand(nether + "setblock 10 65 10 minecraft:ender_chest[facing=north]");
            server.runCommand(nether + "setblock 9 65 10 minecraft:trapped_chest[facing=north]");
            server.runCommand(nether + "setblock 11 65 10 minecraft:oxidized_copper_chest[facing=north]");
            server.runOnServer(instance -> {
                var destination = instance.getLevel(Level.NETHER);
                var state = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
                destination.setBlock(LEFT, state.setValue(ChestBlock.TYPE, ChestType.LEFT), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                destination.setBlock(RIGHT, state.setValue(ChestBlock.TYPE, ChestType.RIGHT), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            });
            server.runCommand(nether + "summon minecraft:oak_boat 6.4 65.01 7.45 {NoGravity:1b,Rotation:[90f,0f]}");
            server.runCommand(nether + "setblock 7 66 10 minecraft:glowstone");
            context.waitFor(client -> LIDS.stream().allMatch(pos -> client.level.getBlockEntity(pos) instanceof LidBlockEntity)
                    && client.level.getLightEngine().getLayerListener(LightLayer.BLOCK).getLightValue(new BlockPos(7, 66, 9)) == 14
                    && java.util.stream.StreamSupport.stream(client.level.entitiesForRendering().spliterator(), false)
                    .anyMatch(entity -> entity instanceof net.minecraft.world.entity.vehicle.boat.AbstractBoat), 180);
            world.getConnection().waitForChunksRender();
            var hidden = context.computeOnClient(client -> client.gui.hud.isHidden());
            if (!hidden) context.runOnClient(client -> client.gui.hud.toggle());
            try {
                context.runOnClient(client -> {
                    for (var pos : LIDS) {
                        if (!client.level.getBlockEntity(pos).triggerEvent(1, 1))
                            throw new AssertionError("Native chest rejected its lid event: " + pos);
                    }
                });
                context.waitFor(client -> LIDS.stream().allMatch(pos ->
                        ((LidBlockEntity) client.level.getBlockEntity(pos)).getOpenNess(1) > 0.9f), 45);
                var dropCoordinates = new Probe("new drop", 8.15f, 65.84f, 6.2f);
                var coordinates = context.computeOnClient(client -> {
                    var camera = client.gameRenderer.mainCamera();
                    var eye = camera.position();
                    var clip = camera.getViewRotationProjectionMatrix(new Matrix4f())
                            .translate((float) -eye.x, (float) -eye.y, (float) -eye.z);
                    var target = client.gameRenderer.mainRenderTarget();
                    return java.util.stream.Stream.concat(PROBES.stream(), java.util.stream.Stream.of(dropCoordinates)).map(probe -> {
                        var projected = clip.transform(new Vector4f(probe.x, probe.y, probe.z, 1));
                        return new int[] {(int) ((projected.x / projected.w + 1) * target.width / 2),
                                (int) ((1 - projected.y / projected.w) * target.height / 2)};
                    }).toList();
                });
                var live = read(context, coordinates);
                PortalShowcaseCapture.still(context, "nether-props-matched-native");
                light(server, NETHER);
                server.runCommand("gamemode survival @a");
                server.runCommand(nether + "tp @a 8.25 65 2.5 0 7");
                context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD) && client.gui.screen() == null, 400);
                server.runCommand("gamemode creative @a");
                server.runCommand(overworld + "tp @a 64.25 85 0.62 0 7");
                long start = context.computeOnClient(client -> PreviewSession.frameCount());
                context.waitFor(client -> client.gui.screen() == null && Math.abs(client.player.getZ() - 0.62) < 0.02
                        && PreviewSession.isPreparedFor(client.level, OVERWORLD) && PreviewSession.frameCount() > start + 8, 220);
                world.getConnection().waitForChunksRender();
                context.waitTicks(20);
                PortalShowcaseCapture.still(context, "nether-props-matched-aperture");
                PortalShowcaseCapture.still(context, "nether-props-matched-detached",
                        client -> PreviewSession.activeTarget().target());
                compare(live, read(context, coordinates));
                context.waitFor(client -> java.nio.file.Files.isRegularFile(NetherSnapshots.fileFor(cache, OVERWORLD)), 120);
                assertNativeChestCache(cache);
                assertFirstDrop(context, server, coordinates.getLast());
            } finally {
                if (!hidden) context.runOnClient(client -> client.gui.hud.toggle());
            }
        }
    }

    private static void assertFirstDrop(ClientGameTestContext context, TestServerContext server, int[] point) {
        var before = turquoise(context, point);
        server.runCommand(execute(NETHER) + "summon minecraft:item 8.15 65.62 6.2 "
                + "{NoGravity:1b,PickupDelay:32767s,Item:{id:\"minecraft:diamond_block\",count:1},Tags:[\"csp_first_drop\"]}");
        int increase = 0;
        for (int attempt = 0; attempt < 10 && increase < 12; attempt++) {
            increase = turquoise(context, point) - before;
            if (increase < 12) context.waitTicks(2);
        }
        if (increase < 12 || context.computeOnClient(client -> client.level.dimension()) != Level.OVERWORLD)
            throw new AssertionError("First destination drop did not produce its own native aperture pixels: " + increase);
        server.runCommand(execute(NETHER) + "kill @e[tag=csp_first_drop]");
        int leftover = Integer.MAX_VALUE;
        for (int attempt = 0; attempt < 10 && leftover > 2; attempt++) {
            leftover = turquoise(context, point) - before;
            if (leftover > 2) context.waitTicks(2);
        }
        if (leftover > 2) throw new AssertionError("Removed first drop left stale portal pixels: " + leftover);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "First destination drop drew {} distinct item pixels through an already open aperture and cleared after removal", increase);
    }

    private static int turquoise(ClientGameTestContext context, int[] point) {
        var result = new CompletableFuture<Integer>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int found = 0;
                for (int y = -14; y <= 14; y++) for (int x = -14; x <= 14; x++) {
                    int color = image.getPixel(point[0] + x, point[1] + y);
                    int red = color >>> 16 & 255, green = color >>> 8 & 255, blue = color & 255;
                    if (green > 55 && blue > 55 && green > red + 18 && blue > red + 18) found++;
                }
                result.complete(found);
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void assertNativeChestCache(java.nio.file.Path cache) {
        var codec = PalettedContainer.codecRW(BlockState.CODEC,
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
        try {
            var region = SnapshotRegion.read(NetherSnapshots.fileFor(cache, OVERWORLD), OVERWORLD, codec);
            var visuals = PreviewChests.capture(region);
            var copper = visuals.stream().filter(chest -> chest.position().equals(COPPER)).findFirst().orElseThrow();
            var trapped = visuals.stream().filter(chest -> chest.position().equals(TRAPPED)).findFirst().orElseThrow();
            var ender = visuals.stream().filter(chest -> chest.position().equals(ENDER_CHEST)).findFirst().orElseThrow();
            if (copper.visual().material() != ChestMaterialType.COPPER_OXIDIZED
                    || ender.visual().material() != ChestMaterialType.ENDER_CHEST
                    || trapped.visual().material() != ChestMaterialType.TRAPPED
                            && trapped.visual().material() != ChestMaterialType.CHRISTMAS
                    || visuals.stream().filter(chest -> LIDS.contains(chest.position()) && chest.visual().lid() > 0.9f).count() != LIDS.size()
                    || visuals.stream().filter(chest -> LEFT.equals(chest.neighbor()) || RIGHT.equals(chest.neighbor())).count() != 2)
                throw new AssertionError("Actual crossing did not preserve native chest families, open lids and paired halves: " + visuals);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Actual crossed save reloaded six open native chest poses, including double, Ender, trapped and oxidized copper chests");
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private static void build(TestServerContext server, PortalOpening portal, boolean lit) {
        var p = portal.corner();
        int x = p.getX(), y = p.getY(), z = p.getZ(), w = portal.width(), h = portal.height();
        var command = execute(portal);
        server.runCommand(command + "fill " + (x - 1) + " " + (y - 1) + " " + z + " " + (x + w)
                + " " + (y + h) + " " + z + " minecraft:obsidian");
        server.runCommand(command + "fill " + x + " " + y + " " + z + " " + (x + w - 1)
                + " " + (y + h - 1) + " " + z + " minecraft:air");
        if (lit) light(server, portal);
    }

    private static void light(TestServerContext server, PortalOpening portal) {
        var p = portal.corner();
        server.runCommand(execute(portal) + "setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " minecraft:fire");
    }

    private static String execute(PortalOpening portal) {
        return "execute in " + portal.dimension() + " run ";
    }

    private static int[][] read(ClientGameTestContext context, List<int[]> points) {
        var result = new CompletableFuture<int[][]>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                var values = new int[points.size()][3];
                for (int i = 0; i < points.size(); i++) {
                    var p = points.get(i);
                    for (int y = -2; y <= 2; y++) for (int x = -2; x <= 2; x++) {
                        var color = image.getPixel(p[0] + x, p[1] + y);
                        values[i][0] += color >> 16 & 255;
                        values[i][1] += color >> 8 & 255;
                        values[i][2] += color & 255;
                    }
                    for (int c = 0; c < 3; c++) values[i][c] /= 25;
                }
                result.complete(values);
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void compare(int[][] nativeFrame, int[][] portalFrame) {
        int worst = 0;
        var log = LoggerFactory.getLogger("client_side_portals_test");
        for (int i = 0; i < PROBES.size(); i++) {
            int diff = 0;
            for (int c = 0; c < 3; c++) diff = Math.max(diff, Math.abs(nativeFrame[i][c] - portalFrame[i][c]));
            worst = Math.max(worst, diff);
            log.info("Matched aperture props {}: native={}, aperture={}, delta={}", PROBES.get(i).name,
                    java.util.Arrays.toString(nativeFrame[i]), java.util.Arrays.toString(portalFrame[i]), diff);
        }
        if (worst > 9) throw new AssertionError("Native prop through aperture changed a channel by " + worst + " levels");
    }

    private record Probe(String name, float x, float y, float z) {}
}
