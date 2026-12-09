package com.versyi.clientsideportals.snapshot;

import com.mojang.serialization.Codec;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

@SuppressWarnings("UnstableApiUsage")
public final class UnequalFrameTest implements FabricClientGameTest {
    private static final PortalOpening LARGE = new PortalOpening("minecraft:overworld",
            new BlockPos(0, 81, 2), Direction.Axis.X, 8, 6);
    private static final PortalOpening SMALL = new PortalOpening("minecraft:the_nether",
            new BlockPos(4, 49, 4), Direction.Axis.X, 2, 3);

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0 && !PortalShowcaseCapture.enabled()) return;
        assertRigidMask(LARGE, SMALL);
        assertRigidMask(SMALL, LARGE);
        try (var game = context.worldBuilder().create()) {
            var server = game.getServer();
            game.getConnection().waitForChunksRender();
            server.runCommand("execute in minecraft:the_nether run forceload add 0 0");
            context.waitTicks(32);
            server.runCommand("fill -6 81 -9 13 89 8 minecraft:air");
            server.runCommand("fill -6 80 -9 13 80 8 minecraft:stone");
            server.runCommand("execute in minecraft:the_nether run fill -4 49 -11 13 57 10 minecraft:air");
            server.runCommand("execute in minecraft:the_nether run fill -4 48 -11 13 48 10 minecraft:obsidian");
            setFrame(server, LARGE);
            setFrame(server, SMALL);
            // Mark real terrain beyond the narrow frame; a broad opening should still see its surroundings.
            server.runCommand("execute in minecraft:the_nether run fill -1 49 8 10 55 8 minecraft:red_concrete");
            server.runCommand("fill -2 81 7 10 88 7 minecraft:lime_concrete");
            server.runCommand("gamemode survival @a");
            server.runCommand("tp @a 4.0 81 2.5 0 0");
            context.waitFor(client -> PortalOpening.at(client.level, LARGE.corner()).filter(LARGE::equals).isPresent(), 75);
            var folder = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT)
                    .resolve("client-side-portals"));
            context.waitFor(client -> client.level != null && client.level.dimension() == Level.NETHER
                    && Files.isRegularFile(NetherSnapshots.fileFor(folder, SMALL)), 360);
            assertLink(folder, SMALL, LARGE);
            server.runCommand("execute in minecraft:the_nether run tp @a 5.0 49 -2.5 0 -2");
            verifyAperture(context, SMALL, "beta-small-to-large");

            context.waitTicks(310);
            server.runCommand("execute in minecraft:the_nether run tp @a 5.0 49 4.5 0 0");
            context.waitFor(client -> client.level != null && client.level.dimension() == Level.OVERWORLD
                    && Files.isRegularFile(NetherSnapshots.fileFor(folder, LARGE)), 360);
            assertLink(folder, LARGE, SMALL);
            server.runCommand("tp @a 4.0 82 -6.0 0 -6");
            verifyAperture(context, LARGE, "beta-large-to-small");
        }
    }

    private static void assertRigidMask(PortalOpening here, PortalOpening there) {
        var transform = new NetherViewTransform(here, there);
        var origin = Vec3.atLowerCornerOf(here.corner());
        var farEdge = origin.add(here.width(), here.height(), 0);
        double sourceLength = farEdge.distanceTo(origin);
        double mappedLength = transform.mapPoint(farEdge).distanceTo(transform.mapPoint(origin));
        var aperture = PreviewSession.mask(here, Vec3.ZERO, 0);
        if (Math.abs(sourceLength - mappedLength) > 1e-8
                || aperture.get(1).x() - aperture.get(0).x() != here.width()
                || aperture.get(2).y() - aperture.get(1).y() != here.height())
            throw new AssertionError("Mismatched frames scaled geometry or used the destination mask");
    }

    private static void setFrame(TestServerContext server, PortalOpening opening) {
        var corner = opening.corner();
        int x = corner.getX(), y = corner.getY(), z = corner.getZ();
        String prefix = "execute in " + opening.dimension() + " run ";
        server.runCommand(prefix + "fill " + (x - 1) + " " + (y - 1) + " " + z + " "
                + (x + opening.width()) + " " + (y + opening.height()) + " " + z + " minecraft:obsidian");
        server.runCommand(prefix + "fill " + x + " " + y + " " + z + " "
                + (x + opening.width() - 1) + " " + (y + opening.height() - 1) + " " + z + " minecraft:air");
        server.runCommand(prefix + "setblock " + x + " " + y + " " + z + " minecraft:fire");
    }

    private static void assertLink(Path folder, PortalOpening viewer, PortalOpening target) {
        Codec<PalettedContainer<BlockState>> codec = PalettedContainer.codecRW(BlockState.CODEC,
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
        try {
            var decoded = SnapshotRegion.read(NetherSnapshots.fileFor(folder, viewer), viewer, codec);
            if (!target.equals(decoded.destination()))
                throw new AssertionError("Actual unequal route linked to an unexpected exit: " + decoded.destination());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static void verifyAperture(ClientGameTestContext context, PortalOpening viewer, String name) {
        var baseline = new CompletableFuture<int[]>();
        var active = new CompletableFuture<int[]>();
        context.runOnClient(client -> {
            AutomaticPreviews.enable(false);
            PreviewSession.stop();
        });
        try {
            context.waitTicks(9);
            context.runOnClient(client -> readCenter(client, baseline));
            context.waitFor(client -> baseline.isDone(), 100);
        } finally {
            context.runOnClient(client -> AutomaticPreviews.enable(true));
        }
        context.waitFor(client -> PreviewSession.isPreparedFor(client.level, viewer), 220);
        context.waitTicks(10);
        context.runOnClient(client -> readCenter(client, active));
        context.waitFor(client -> active.isDone(), 100);
        int changed = 0;
        for (int i = 0; i < active.join().length; i++)
            if (active.join()[i] != baseline.join()[i]) changed++;
        if (changed < 400) throw new AssertionError("Unequal-size route did not draw in the local aperture: " + changed);
        PortalShowcaseCapture.still(context, name);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Actual {} unequal portal changed {} center pixels in its own {}x{} opening",
                name, changed, viewer.width(), viewer.height());
    }

    private static void readCenter(Minecraft client, CompletableFuture<int[]> result) {
        Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int[] colors = new int[25 * 25];
                int centerX = image.getWidth() / 2, centerY = image.getHeight() / 2;
                int index = 0;
                for (int y = centerY - 12; y <= centerY + 12; y++)
                    for (int x = centerX - 12; x <= centerX + 12; x++) colors[index++] = image.getPixel(x, y);
                result.complete(colors);
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
    }
}
