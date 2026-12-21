package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;

@SuppressWarnings("UnstableApiUsage")
public final class LoopbackServerTest implements FabricClientGameTest {
    private static final Logger LOG = LoggerFactory.getLogger("client_side_portals_test");

    @Override
    public void runTest(ClientGameTestContext context) {
        int port = Integer.getInteger("clientSidePortals.loopbackPort", 0);
        if (port == 0) return;
        if (port < 1024 || port > 65535) throw new IllegalArgumentException("Invalid loopback fixture port");
        String endpoint = "127.0.0.1:" + port;
        var overworld = new PortalOpening("minecraft:overworld", new BlockPos(0, 81, 2), Direction.Axis.X, 2, 3);
        var nether = new PortalOpening("minecraft:the_nether", new BlockPos(4, 49, 4), Direction.Axis.Z, 2, 3);
        context.runOnClient(client -> ConnectScreen.startConnecting(new TitleScreen(), client,
                ServerAddress.parseString(endpoint), new ServerData("Portal fixture", endpoint, ServerData.Type.OTHER),
                false, null));
        try {
            context.waitFor(client -> client.player != null && client.getConnection() != null
                    && "vanilla".equals(client.getConnection().serverBrand()) && client.getSingleplayerServer() == null
                    && PortalCacheScope.current(client) != null
                    && !(client.gui.screen() instanceof LevelLoadingScreen), 600);
            var scope = context.computeOnClient(PortalCacheScope::current);
            if (Boolean.getBoolean("clientSidePortals.vanillaPersistenceFixture")) {
                Path sharedServerRoot = context.computeOnClient(client -> client.gameDirectory.toPath()
                        .resolve("clientsideportals").resolve("servers").toAbsolutePath().normalize());
                if (!scope.directory().startsWith(sharedServerRoot))
                    throw new AssertionError("Vanilla persistence fixture used a nonpersistent cache scope: "
                            + scope.directory());
            }
            if (Files.exists(NetherSnapshots.fileFor(scope.directory(), overworld))
                    || Files.exists(NetherSnapshots.fileFor(scope.directory(), nether)))
                throw new AssertionError("Dedicated fixture already has portal snapshots");
            LOG.info("CSP_LOOPBACK_CONNECT_OK");
            context.waitFor(client -> client.level.getBlockState(overworld.corner()).is(Blocks.NETHER_PORTAL)
                    && client.player.getY() >= 79 && client.player.getZ() < 0, 400);
            context.waitTicks(24);
            if (context.computeOnClient(client -> PreviewSession.isActiveFor(client.level, overworld)))
                throw new AssertionError("Unlearned server portal did not retain vanilla fallback");
            LOG.info("CSP_LOOPBACK_ENTER");
            context.waitFor(client -> client.level != null && client.player != null
                    && client.level.dimension() == Level.NETHER
                    && Files.isRegularFile(NetherSnapshots.fileFor(scope.directory(), nether)), 550);
            LOG.info("CSP_LOOPBACK_SIDE");
            context.waitFor(client -> client.player != null && client.player.getX() < 2
                    && PreviewSession.isPreparedFor(client.level, nether), 450);
            long frames = context.computeOnClient(client -> PreviewSession.frameCount());
            context.waitFor(client -> PreviewSession.frameCount() > frames + 2, 150);
            context.waitTicks(310);
            LOG.info("CSP_LOOPBACK_RETURN");
            context.waitFor(client -> client.level != null && client.level.dimension() == Level.OVERWORLD
                    && scope.equals(PortalCacheScope.current(client))
                    && Files.isRegularFile(NetherSnapshots.fileFor(scope.directory(), overworld)), 550);
            LOG.info("CSP_LOOPBACK_OVERWORLD_VIEW");
            context.waitFor(client -> client.player != null && client.player.getZ() < -1
                    && PreviewSession.isPreparedFor(client.level, overworld), 450);
            long returnFrames = context.computeOnClient(client -> PreviewSession.frameCount());
            context.waitFor(client -> PreviewSession.frameCount() > returnFrames + 2, 150);
            if (Boolean.getBoolean("clientSidePortals.vanillaPersistenceFixture")) {
                Path savedNether = NetherSnapshots.fileFor(scope.directory(), nether);
                Path savedOverworld = NetherSnapshots.fileFor(scope.directory(), overworld);
                context.runOnClient(client -> client.disconnect(new TitleScreen(), false));
                context.waitFor(client -> client.getConnection() == null
                        && PortalCacheScope.current(client) == null, 200);
                context.runOnClient(client -> ConnectScreen.startConnecting(new TitleScreen(), client,
                        ServerAddress.parseString(endpoint),
                        new ServerData("Portal fixture reconnect", endpoint, ServerData.Type.OTHER), false, null));
                context.waitFor(client -> client.player != null && client.getConnection() != null
                        && "vanilla".equals(client.getConnection().serverBrand())
                        && client.getSingleplayerServer() == null && PortalCacheScope.current(client) != null
                        && !(client.gui.screen() instanceof LevelLoadingScreen), 600);
                PortalCacheScope reopened = context.computeOnClient(PortalCacheScope::current);
                if (reopened == null || scope.session() == reopened.session()
                        || !scope.directory().equals(reopened.directory())
                        || !Files.isRegularFile(savedNether) || !Files.isRegularFile(savedOverworld))
                    throw new AssertionError("Reconnecting to the same vanilla endpoint and seed must reopen "
                            + "the persistent cache in a new session");
                LOG.info("CSP_VANILLA_PERSISTENT_RECONNECT_PASS path={} newSession=true snapshots=2",
                        reopened.directory());
            }
            LOG.info("CSP_LOOPBACK_PASS: both directions displayed locally confirmed snapshots on the vanilla server");
            if (Boolean.getBoolean("clientSidePortals.vanillaPersistenceFixture"))
                LOG.info("CSP_VANILLA_PERSISTENT_CACHE_PASS path={}", scope.directory());
        } finally {
            context.runOnClient(client -> client.disconnect(new TitleScreen(), false));
        }
    }
}
