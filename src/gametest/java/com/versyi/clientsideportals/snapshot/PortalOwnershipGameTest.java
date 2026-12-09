package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import org.slf4j.LoggerFactory;

/** Real Sodium builds in three unrelated terrain sections; no shadow submission changes. */
public final class PortalOwnershipGameTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        if (!Boolean.getBoolean("clientSidePortals.measureSodiumQuadProvenance")) return;
        if (!SodiumQuadTrace.enabled()) throw new AssertionError("Pinned Sodium probe not active");
        try (var game = context.worldBuilder().create()) {
            var server = game.getServer();
            server.runCommand("gamemode creative @a");
            runCase(context, server, new BlockPos(34, 81, 19), Direction.Axis.X, false);
            runCase(context, server, new BlockPos(-44, 81, -29), Direction.Axis.Z, false);
            runCase(context, server, new BlockPos(78, 81, -44), Direction.Axis.X, true);
        } finally {
            SodiumQuadTrace.stopWatching();
        }
    }

    private static void runCase(ClientGameTestContext context, TestServerContext server, BlockPos corner,
                                Direction.Axis axis, boolean crossesSection) {
        int x = corner.getX(), z = corner.getZ(), w = crossesSection ? 4 : 2;
        server.runCommand("forceload add " + (x - 5) + " " + (z - 5) + " " + (x + 12) + " " + (z + 12));
        server.runCommand("tp @a " + (axis == Direction.Axis.X ? x + 1 : x - 5) + " 82 "
                + (axis == Direction.Axis.X ? z - 5 : z + 1) + (axis == Direction.Axis.X ? " 0 0" : " -90 0"));
        context.waitFor(client -> client.level.hasChunk((x - 5) >> 4, (z - 5) >> 4)
                && client.level.hasChunk((x + 12) >> 4, (z - 5) >> 4)
                && client.level.hasChunk((x - 5) >> 4, (z + 12) >> 4)
                && client.level.hasChunk((x + 12) >> 4, (z + 12) >> 4), 180);
        context.waitTicks(4);
        server.runCommand("fill " + (x - 5) + " 81 " + (z - 5) + " " + (x + 12) + " 88 " + (z + 12) + " air");
        server.runCommand("fill " + (x - 5) + " 80 " + (z - 5) + " " + (x + 12) + " 80 " + (z + 12) + " stone");
        frame(server, corner, axis, w);
        if (!crossesSection) frame(server, corner.offset(5, 0, 0), axis, w);
        context.waitFor(client -> PortalOpening.at(client.level, corner).filter(p -> p.width() == w).isPresent(), 120);
        context.runOnClient(client -> SodiumQuadTrace.watch(client.level,
                PortalOpening.at(client.level, corner).orElseThrow()));
        if (axis == Direction.Axis.X) {
            String x2 = (x - 1) + " 86 " + (z + 3);
            String x3 = (x + w) + " 86 " + (z + 3);
            server.runCommand("setblock " + x2 + " cyan_stained_glass");
            server.runCommand("setblock " + x3 + " cyan_stained_glass");
        } else server.runCommand("setblock " + (x + 2) + " 86 " + (z + 3) + " cyan_stained_glass");

        var firstSection = SectionPos.of(corner);
        var lastSection = SectionPos.of(corner.relative(axis, w - 1));
        context.waitFor(client -> good(firstSection, crossesSection) && good(lastSection, crossesSection), 180);
        var first = SodiumQuadTrace.membership(firstSection);
        var last = SodiumQuadTrace.membership(lastSection);
        if (!crossesSection && (first.targetTiles() != 6 || first.selectedQuads() != 12
                || first.otherPortalQuads() != 12 || first.unrelatedQuads() < 6))
            throw new AssertionError("Wrong selected aperture, neighboring portal, or independent glass: " + first);
        if (crossesSection && (first.targetTiles() + last.targetTiles() != 12
                || first.selectedQuads() + last.selectedQuads() != 24
                || first.scopeSerial() != last.scopeSerial() || first.otherPortalQuads() + last.otherPortalQuads() != 0))
            throw new AssertionError("Wrong partial membership in cross-section opening: " + first + "; " + last);
        LoggerFactory.getLogger("client_side_portals_test").info("Live source opening ownership {} {} partial={}: {}; {}",
                corner, axis, crossesSection, first, last);
        if (PortalShowcaseCapture.enabled()) {
            PortalShowcaseCapture.still(context, "native-portal-ownership-" + x);
            PortalShowcaseCapture.clip(context, "native-portal-ownership-clip-" + x, 8, 1);
        }
    }

    private static boolean good(SectionPos section, boolean partial) {
        var sample = SodiumQuadTrace.membership(section);
        return sample != null && sample.known() && sample.targetTiles() > 0 && sample.unrelatedQuads() >= 6
                && sample.completeOpening() != partial && (partial || sample.otherPortalQuads() == 12);
    }

    private static void frame(TestServerContext server, BlockPos corner, Direction.Axis axis, int width) {
        var from = corner.relative(axis, -1).below();
        var to = corner.relative(axis, width).above(3);
        server.runCommand("fill " + xyz(from) + " " + xyz(to) + " obsidian");
        server.runCommand("fill " + xyz(corner) + " " + xyz(corner.relative(axis, width - 1).above(2))
                + " nether_portal[axis=" + axis.getSerializedName() + "]");
    }

    private static String xyz(BlockPos pos) { return pos.getX() + " " + pos.getY() + " " + pos.getZ(); }
}
