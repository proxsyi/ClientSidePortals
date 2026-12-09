package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.transition.PortalTransitions;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

/** A real Creative Nether return, with only the test renderer's scene readiness temporarily held. */
@SuppressWarnings("UnstableApiUsage")
public final class CreativeReturnReadinessTest implements FabricClientGameTest {
    private static final String HOLD_SCENE = "clientSidePortals.testHoldCreativeArrivalScene";

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")
                || Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        try (var game = context.worldBuilder().create()) {
            var server = game.getServer();
            game.getConnection().waitForChunksRender();
            server.runCommand("forceload add -16 -16 48 32");
            server.runCommand("execute in minecraft:the_nether run forceload add -16 -16 16 16");
            context.waitTicks(32);
            // Only these two lit portals exist in the disposable world.
            server.runCommand("fill 34 81 -3 46 87 10 minecraft:air");
            server.runCommand("fill 34 80 -3 46 80 10 minecraft:stone");
            server.runCommand("fill 38 80 4 41 84 4 minecraft:obsidian");
            server.runCommand("fill 39 81 4 40 83 4 minecraft:air");
            server.runCommand("setblock 39 81 4 minecraft:fire");
            String nether = "execute in minecraft:the_nether run ";
            server.runCommand(nether + "fill 0 49 -3 11 56 9 minecraft:air");
            server.runCommand(nether + "fill 0 48 -3 11 48 9 minecraft:obsidian");
            server.runCommand(nether + "fill 3 48 4 6 52 4 minecraft:obsidian");
            server.runCommand(nether + "fill 4 49 4 5 51 4 minecraft:air");
            server.runCommand(nether + "setblock 4 49 4 minecraft:fire");
            server.runCommand("gamemode creative @a");
            server.runCommand(nether + "tp @a 5.0 49 7.5 0 0");
            context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.NETHER)
                    && client.player != null && client.player.isCreative() && client.gui.screen() == null
                    && client.level.getBlockState(new BlockPos(4, 49, 4)).is(Blocks.NETHER_PORTAL), 240);
            game.getConnection().waitForChunksRender();

            long committed = context.computeOnClient(client -> PortalTransitions.creativeReturnCount());
            long completed = context.computeOnClient(client -> PortalTransitions.completedCount());
            long rendered = context.computeOnClient(client -> PortalTransitions.revealFrameCount());
            long frozen = context.computeOnClient(client -> PortalTransitions.sampledFrameCount());
            long hudHold = context.computeOnClient(client -> PortalTransitions.deferredHudCoverFrameCount());
            long sceneHold = context.computeOnClient(client -> PortalTransitions.creativeWaitingForSceneFrameCount());
            long replacedNative = context.computeOnClient(client -> PortalTransitions.coverFrameCount());
            try {
                System.setProperty(HOLD_SCENE, "true");
                server.runCommand(nether + "tp @a 4.5 49 4.5 0 0");
                // The authoritative Creative arrival must already have happened while visual cover remains.
                context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.OVERWORLD)
                        && client.player != null && client.player.isCreative() && client.gui.screen() == null
                        && PortalTransitions.creativeReturnCount() == committed + 1
                        && PortalTransitions.creativeWaitingForSceneFrameCount() > sceneHold
                        && PortalTransitions.deferredHudCoverFrameCount() > hudHold, 240);
                if (context.computeOnClient(c -> PortalTransitions.revealFrameCount()) != rendered
                        || context.computeOnClient(c -> PortalTransitions.coverFrameCount()) != replacedNative) {
                    throw new AssertionError("Creative arrival revealed too early or replaced native loading");
                }
                var arrival = context.computeOnClient(client -> client.player.position());
                var input = context.getInput();
                input.holdKeyFor(options -> options.keyDown, 4);
                context.waitFor(client -> client.player.position().distanceToSqr(arrival) > 0.0075, 15);
                if (context.computeOnClient(c -> PortalTransitions.revealFrameCount()) != rendered)
                    throw new AssertionError("Creative movement could not be proven during the held view");
            } finally {
                System.clearProperty(HOLD_SCENE);
            }
            context.waitFor(client -> !(client.gui.screen() instanceof LevelLoadingScreen)
                    && PortalTransitions.completedCount() == completed + 1
                    && PortalTransitions.revealFrameCount() > rendered, 120);
            if (context.computeOnClient(c -> PortalTransitions.sampledFrameCount()) != frozen)
                throw new AssertionError("Creative arrival sampled an incomplete detached image");
            PortalShowcaseCapture.still(context, "creative-overworld-after-ready");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Real Creative Nether return kept vanilla loading and accepted movement while awaiting native terrain; "
                            + "arrival revealed without using any detached snapshot");
        }
    }
}
