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
        connect(context, endpoint);
        try {
            context.waitFor(client -> client.player != null && client.getConnection() != null
                    && "vanilla".equals(client.getConnection().serverBrand()) && client.getSingleplayerServer() == null
                    && PortalCacheScope.current(client) != null
                    && !(client.gui.screen() instanceof LevelLoadingScreen), 600);
            var scope = context.computeOnClient(PortalCacheScope::current);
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
            var overworldSnapshot = NetherSnapshots.fileFor(scope.directory(), overworld);
            long snapshotModified;
            try {
                snapshotModified = Files.getLastModifiedTime(overworldSnapshot).toMillis();
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
            context.runOnClient(client -> client.disconnect(new TitleScreen(), false));
            context.waitFor(client -> client.level == null && client.getConnection() == null
                    && PortalCacheScope.current(client) == null, 160);
            // Drain the old socket before reconnecting. A rejoin must have a
            // new live session object but the same persistent cache directory.
            context.waitTicks(20);
            LOG.info("CSP_LOOPBACK_RECONNECT");
            connect(context, endpoint);
            context.waitFor(client -> client.level != null && client.player != null
                    && client.level.dimension() == Level.OVERWORLD
                    && PortalCacheScope.current(client) != null, 600);
            var rejoinedScope = context.computeOnClient(PortalCacheScope::current);
            if (rejoinedScope.session() == scope.session() || !rejoinedScope.directory().equals(scope.directory()))
                throw new AssertionError("Rejoin did not acquire a new session backed by the same saved portal cache");
            LOG.info("CSP_LOOPBACK_RECONNECT_READY");
            context.waitFor(client -> client.player != null && client.player.getZ() < 0
                    && PreviewSession.isPreparedFor(client.level, overworld), 450);
            long rejoinedFrames = context.computeOnClient(client -> PreviewSession.frameCount());
            context.waitFor(client -> PreviewSession.frameCount() > rejoinedFrames + 2, 150);
            try {
                if (snapshotModified != Files.getLastModifiedTime(overworldSnapshot).toMillis())
                    throw new AssertionError("Dedicated server reconnect recaptured instead of reusing the saved route");
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
            int otherPort = Integer.getInteger("clientSidePortals.loopbackOtherPort", 0);
            if (otherPort != 0) assertIsolatedCache(context, port, otherPort, scope, overworld, nether);
            LOG.info("CSP_LOOPBACK_PASS: real vanilla transfers saved both routes; rejoin reused the saved portal without peer sharing");
        } finally {
            context.runOnClient(client -> client.disconnect(new TitleScreen(), false));
        }
    }

    private static void assertIsolatedCache(ClientGameTestContext context, int port, int otherPort,
                                            PortalCacheScope first, PortalOpening overworld, PortalOpening nether) {
        if (otherPort < 1024 || otherPort > 65535 || otherPort == port)
            throw new IllegalArgumentException("Invalid second loopback port");
        context.runOnClient(client -> client.disconnect(new TitleScreen(), false));
        context.waitFor(client -> client.level == null && client.getConnection() == null, 160);
        connect(context, "127.0.0.1:" + otherPort);
        context.waitFor(client -> client.player != null && client.level != null
                && client.level.dimension() == Level.OVERWORLD && PortalCacheScope.current(client) != null, 600);
        var second = context.computeOnClient(PortalCacheScope::current);
        if (first.directory().equals(second.directory())
                || Files.exists(NetherSnapshots.fileFor(second.directory(), overworld))
                || Files.exists(NetherSnapshots.fileFor(second.directory(), nether)))
            throw new AssertionError("Another endpoint inherited a saved route");
        LOG.info("CSP_LOOPBACK_OTHER_READY");
        context.waitFor(client -> client.player.getZ() < 0 && client.player.getY() >= 79
                && client.level.getBlockState(overworld.corner()).is(Blocks.NETHER_PORTAL), 450);
        context.waitTicks(30);
        if (context.computeOnClient(client -> PreviewSession.isActiveFor(client.level, overworld)))
            throw new AssertionError("Another endpoint rendered the first server's saved portal");
        LOG.info("CSP_LOOPBACK_ISOLATION_PASS: same coordinates and seed on a distinct server kept normal portal fallback");
    }

    private static void connect(ClientGameTestContext context, String endpoint) {
        context.runOnClient(client -> ConnectScreen.startConnecting(new TitleScreen(), client,
                ServerAddress.parseString(endpoint), new ServerData("Portal fixture", endpoint, ServerData.Type.OTHER),
                false, null));
    }
}
