package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

/** Full-height terrain is kept near the crossing even when a larger capture is over budget. */
@SuppressWarnings("UnstableApiUsage")
public final class SnapshotCaptureCoverageTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        if (Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            var server = game.getServer();
            server.runCommand("tp @a 4.5 300 4.5");
            server.runCommand("setblock 4 -64 4 minecraft:diamond_block");
            server.runCommand("setblock 4 319 4 minecraft:emerald_block");
            server.runCommand("setblock 20 319 4 minecraft:gold_block");
            context.waitFor(client -> client.level != null
                    && client.level.getBlockState(new BlockPos(4, -64, 4)).is(Blocks.DIAMOND_BLOCK)
                    && client.level.getBlockState(new BlockPos(4, 319, 4)).is(Blocks.EMERALD_BLOCK)
                    && client.level.getBlockState(new BlockPos(20, 319, 4)).is(Blocks.GOLD_BLOCK), 160);

            context.runOnClient(client -> {
                var level = client.level;
                var center = new ChunkPos(0, 0);
                var eye = client.player.getEyePosition();
                var local = NetherSnapshots.capture(level, center, eye, 0);
                var wide = NetherSnapshots.capture(level, center, eye, 1);
                if (!contains(wide, 4, -64, 4, Blocks.DIAMOND_BLOCK)
                        || !contains(wide, 4, 319, 4, Blocks.EMERALD_BLOCK)
                        || !contains(wide, 20, 319, 4, Blocks.GOLD_BLOCK)
                        || local.columns().contains(new ChunkPos(1, 0))) {
                    throw new AssertionError("Capture did not retain full build height within the requested radius");
                }
                var bounded = NetherSnapshots.capture(level, center, eye, 1, local.sections().size());
                if (!bounded.columns().contains(center) || bounded.columns().contains(new ChunkPos(1, 0))
                        || bounded.sections().size() != local.sections().size()
                        || !contains(bounded, 4, -64, 4, Blocks.DIAMOND_BLOCK)
                        || !contains(bounded, 4, 319, 4, Blocks.EMERALD_BLOCK)) {
                    throw new AssertionError("Capture budget did not keep nearest complete full-height column");
                }
            });
            // Build a real loaded opening, then mutate the world after copying its departure state.
            var openingPos = new BlockPos(6, 300, 6);
            var marker = new BlockPos(7, 300, 9);
            server.runCommand("fill 5 299 6 8 303 6 minecraft:obsidian");
            server.runCommand("fill 6 300 6 7 302 6 minecraft:air");
            server.runCommand("setblock 6 300 6 minecraft:fire");
            server.runCommand("setblock 7 300 9 minecraft:diamond_block");
            context.waitFor(client -> PortalOpening.at(client.level, openingPos).isPresent()
                    && client.level.getBlockState(marker).is(Blocks.DIAMOND_BLOCK), 120);
            var earlier = context.computeOnClient(client -> departureRegion(client, openingPos));
            server.runCommand("setblock 7 300 9 minecraft:gold_block");
            context.waitFor(client -> client.level.getBlockState(marker).is(Blocks.GOLD_BLOCK), 120);
            var latest = context.computeOnClient(client -> departureRegion(client, openingPos));
            if (earlier.blockState(marker).filter(s -> s.is(Blocks.DIAMOND_BLOCK)).isEmpty()
                    || latest.blockState(marker).filter(s -> s.is(Blocks.GOLD_BLOCK)).isEmpty()) {
                throw new AssertionError("Confirmed departure did not retain its exact copied blocks");
            }
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Confirmed departure provides its exact block change to the reverse view without disk I/O");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Portal snapshot retained build-height extremes within radius and complete nearest columns under budget");
        }
    }

    private static SnapshotRegion departureRegion(net.minecraft.client.Minecraft client, BlockPos portal) {
        try {
            var opening = PortalOpening.at(client.level, portal).orElseThrow();
            var capture = NetherSnapshots.capture(client.level, new ChunkPos(0, 0), client.player.getEyePosition(), 0);
            return SnapshotRegion.fromCapture(opening, capture);
        } catch (java.io.IOException invalid) {
            throw new AssertionError("Could not materialize the captured departure", invalid);
        }
    }

    private static boolean contains(NetherSnapshots.Capture capture, int x, int y, int z,
                                    net.minecraft.world.level.block.Block block) {
        return capture.sections().stream().anyMatch(s -> s.x() == (x >> 4) && s.y() == (y >> 4)
                && s.z() == (z >> 4) && s.states().get(x & 15, y & 15, z & 15).is(block));
    }
}
