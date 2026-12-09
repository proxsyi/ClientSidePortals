package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.transition.PortalTransitions;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;

/** Real Nether returns in default Creative and configured zero-delay Survival. */
@SuppressWarnings("UnstableApiUsage")
public final class CreativeReturnReadinessTest implements FabricClientGameTest {
    private static final String HOLD_SCENE = "clientSidePortals.testHoldCreativeArrivalScene";
    private static final String NETHER = "execute in minecraft:the_nether run ";
    private static final PortalOpening NETHER_OPENING =
            new PortalOpening("minecraft:the_nether", new BlockPos(4, 49, 4), Direction.Axis.X, 2, 3);

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")
                || Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        runFixture(context, true);
        runFixture(context, false);
    }

    private static void runFixture(ClientGameTestContext context, boolean creative) {
        try (var game = context.worldBuilder().create()) {
            var server = game.getServer();
            game.getConnection().waitForChunksRender();
            buildPortals(context, server);
            long firstCommit = context.computeOnClient(client -> PortalTransitions.instantCommitCount());
            long firstFallback = context.computeOnClient(client -> PortalTransitions.instantFallbackCount());
            long firstBreak = context.computeOnClient(client -> PortalTransitions.revealFrameCount());
            if (!creative) {
                server.runCommand("gamerule minecraft:players_nether_portal_default_delay 0");
                server.runCommand("gamemode survival @a");
            } else server.runCommand("gamemode creative @a");
            server.runCommand("tp @a 39.5 81 4.5 180 0");
            context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.NETHER)
                    && client.player != null && client.player.isCreative() == creative && client.gui.screen() == null
                    && client.level.getBlockState(NETHER_OPENING.corner()).is(Blocks.NETHER_PORTAL), 240);
            var cache = context.computeOnClient(client -> PortalCacheScope.current(client).directory());
            context.waitFor(client -> Files.isRegularFile(NetherSnapshots.fileFor(cache, NETHER_OPENING)), 120);
            if (context.computeOnClient(client -> PortalTransitions.instantCommitCount()) != firstCommit + 1
                    || context.computeOnClient(client -> PortalTransitions.instantFallbackCount()) != firstFallback + 1
                    || context.computeOnClient(client -> PortalTransitions.revealFrameCount()) != firstBreak) {
                throw new AssertionError("Uncached instant crossing did not use the unanimated native fallback");
            }
            game.getConnection().waitForChunksRender();
            server.runCommand(NETHER + "tp @a 4.5 49 7.5 180 0");
            context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.NETHER)
                    && PreviewSession.isPreparedFor(client.level, NETHER_OPENING)
                    && PreviewSession.activeTarget() != null, 180);
            // Let the real portal cooldown expire while facing the opening and warming its view.
            context.waitTicks(320);

            long committed = context.computeOnClient(client -> PortalTransitions.instantCommitCount());
            long gpuCopied = context.computeOnClient(client -> PortalTransitions.instantPreviewCommitCount());
            long completed = context.computeOnClient(client -> PortalTransitions.completedCount());
            long breakFrames = context.computeOnClient(client -> PortalTransitions.revealFrameCount());
            long sampled = context.computeOnClient(client -> PortalTransitions.sampledFrameCount());
            long fallback = context.computeOnClient(client -> PortalTransitions.instantFallbackCount());
            long previewFrames = context.computeOnClient(client -> PortalTransitions.instantPreviewFrameCount());
            long blendFrames = context.computeOnClient(client -> PortalTransitions.instantPreviewBlendCount());
            long hudHold = context.computeOnClient(client -> PortalTransitions.deferredHudCoverFrameCount());
            long sceneHold = context.computeOnClient(client -> PortalTransitions.instantWaitingForSceneFrameCount());
            try {
                System.setProperty(HOLD_SCENE, "true");
                server.runCommand(NETHER + "tp @a 4.5 49 4.5 180 0");
                context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.OVERWORLD)
                        && client.player != null && client.player.isCreative() == creative && client.gui.screen() == null
                        && PortalTransitions.instantCommitCount() == committed + 1, 240);
                if (context.computeOnClient(c -> PortalTransitions.instantPreviewCommitCount()) != gpuCopied + 1
                        || context.computeOnClient(c -> PortalTransitions.instantFallbackCount()) != fallback) {
                    throw new AssertionError("Prepared instant route never committed the matched GPU preview: " + creative);
                }
                context.waitFor(client -> PortalTransitions.instantWaitingForSceneFrameCount() > sceneHold
                        && PortalTransitions.deferredHudCoverFrameCount() > hudHold
                        && PortalTransitions.instantPreviewFrameCount() > previewFrames, 50);
                if (context.computeOnClient(c -> PortalTransitions.instantPreviewBlendCount()) != blendFrames)
                    throw new AssertionError("Instant preview faded while terrain was held unready");
                var arrival = context.computeOnClient(client -> client.player.position());
                context.getInput().holdKeyFor(options -> options.keyDown, 4);
                context.waitFor(client -> client.player.position().distanceToSqr(arrival) > 0.0075, 15);
                PortalShowcaseCapture.still(context, creative ? "instant-creative-held-preview" : "instant-survival-held-preview");
            } finally {
                System.clearProperty(HOLD_SCENE);
            }
            context.waitFor(client -> !(client.gui.screen() instanceof LevelLoadingScreen)
                    && PortalTransitions.completedCount() == completed + 1
                    && PortalTransitions.instantPreviewBlendCount() > blendFrames, 120);
            if (context.computeOnClient(c -> PortalTransitions.revealFrameCount()) != breakFrames
                    || context.computeOnClient(c -> PortalTransitions.sampledFrameCount()) != sampled)
                throw new AssertionError("Instant arrival used the timed animation or CPU tile readback");
            PortalShowcaseCapture.still(context, creative ? "instant-creative-live" : "instant-survival-live");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Instant {} Nether return kept one GPU preview while live terrain loaded, allowed movement, "
                            + "and blended without timed pixel breakup", creative ? "Creative" : "zero-delay Survival");
        }
    }

    private static void buildPortals(ClientGameTestContext context, TestServerContext server) {
        server.runCommand("forceload add -16 -16 48 32");
        server.runCommand(NETHER + "forceload add -16 -16 16 16");
        context.waitTicks(32);
        server.runCommand("fill 28 81 -12 50 89 12 minecraft:air");
        server.runCommand("fill 28 80 -12 50 80 12 minecraft:stone");
        server.runCommand("fill 32 81 -6 48 83 -6 minecraft:blue_concrete");
        server.runCommand("fill 32 84 -6 48 88 -6 minecraft:red_concrete");
        server.runCommand("fill 38 80 4 41 84 4 minecraft:obsidian");
        server.runCommand("fill 39 81 4 40 83 4 minecraft:air");
        server.runCommand("setblock 39 81 4 minecraft:fire");
        server.runCommand(NETHER + "fill 0 49 -3 11 56 9 minecraft:air");
        server.runCommand(NETHER + "fill 0 48 -3 11 48 9 minecraft:obsidian");
        server.runCommand(NETHER + "fill 3 48 4 6 52 4 minecraft:obsidian");
        server.runCommand(NETHER + "fill 4 49 4 5 51 4 minecraft:air");
        server.runCommand(NETHER + "setblock 4 49 4 minecraft:fire");
        server.runCommand("tp @a 39.5 81 7.5 180 0");
        context.waitFor(client -> client.level != null
                && client.level.getBlockState(new BlockPos(39, 81, 4)).is(Blocks.NETHER_PORTAL), 120);
    }
}
