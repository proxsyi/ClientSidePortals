package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.sounds.SoundSource;
import net.minecraft.client.gui.screens.WinScreen;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

/** Real outer travel using cached/confirmed child geometry. Only the disposable fixture synthesizes its old cache. */
@SuppressWarnings("UnstableApiUsage")
public final class NestedHandoffTest implements FabricClientGameTest {
    private static final String OVERWORLD = "execute in minecraft:overworld run ";
    private static final String NETHER = "execute in minecraft:the_nether run ";
    private static final String END = "execute in minecraft:the_end run ";
    private static final PortalOpening OUTER = new PortalOpening("minecraft:overworld",
            new BlockPos(60, 85, 2), Direction.Axis.X, 8, 5);
    private static final PortalOpening LANDING = new PortalOpening("minecraft:the_nether",
            new BlockPos(4, 65, 2), Direction.Axis.X, 8, 5);
    private static final BlockPos CHILD = new BlockPos(7, 65, 8);
    private static final SectionPos MARKER_SECTION = SectionPos.of(new BlockPos(103, 114, 12));
    private static Tracker tracker;

    @Override public void runTest(ClientGameTestContext context) {
        if (Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        LevelRenderEvents.END_MAIN.register(ignored -> {
            if (tracker != null) tracker.observe(Minecraft.getInstance());
        });
        if (Boolean.getBoolean("clientSidePortals.testNestedEndHandoff")) {
            runEndOuter(context);
            return;
        }
        runNetherOuter(context);
    }

    private static void runNetherOuter(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            var directory = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            if (context.computeOnClient(client -> client.options.getSoundSourceVolume(SoundSource.MASTER)) != 0f)
                throw new AssertionError("Disposable graphics client must be muted");
            context.runOnClient(client -> {
                if (PreviewSession.normalPipMode(client) != com.versyi.clientsideportals.pip.PortalGraphFeature.Mode.LEGACY)
                    throw new AssertionError("Nested handoff fixture must exercise the legacy NestedDraw path: mode="
                            + PreviewSession.normalPipMode(client));
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            server.runCommand("forceload add 48 -16 80 31");
            server.runCommand(NETHER + "forceload add -16 -16 31 31");
            context.waitTicks(45);
            server.runCommand("gamemode creative @a");
            server.runCommand("fill 58 85 -1 70 94 9 minecraft:air");
            server.runCommand("fill 58 84 -1 70 84 9 minecraft:stone");
            frame(server, "", OUTER);
            server.runCommand(NETHER + "fill 0 65 -1 15 76 15 minecraft:air");
            server.runCommand(NETHER + "fill 0 64 -1 15 64 15 minecraft:polished_blackstone_bricks");
            server.runCommand(NETHER + "fill 7 65 8 9 65 10 minecraft:end_portal");
            frame(server, NETHER, LANDING);
            server.runCommand(NETHER + "tp @a 8.25 65 0.62 0 8");
            context.waitFor(client -> client.level.dimension().equals(Level.NETHER)
                    && client.level.getBlockState(CHILD).is(Blocks.END_PORTAL)
                    && PortalOpening.at(client.level, LANDING.corner()).filter(LANDING::equals).isPresent(), 240);
            world.getConnection().waitForChunksRender();
            var child = context.computeOnClient(client -> EndPortalPatch.at(client.level, CHILD).orElseThrow());
            var nether = context.computeOnClient(client -> NetherSnapshots.capture(client.level, client.player.chunkPosition(),
                    client.player.getEyePosition(), 2));
            var outerRoot = NetherSnapshots.encodeRegion(nether);
            outerRoot.put("viewer", OUTER.toTag());
            outerRoot.put("destination", LANDING.toTag());
            write(NetherSnapshots.fileFor(directory, OUTER), outerRoot);

            server.runCommand(END + "tp @a 103.5 119 1.5 0 90");
            context.waitFor(client -> client.level.dimension().equals(Level.END), 240);
            server.runCommand(END + "fill 99 108 5 107 108 14 minecraft:emerald_block");
            server.runCommand(END + "fill 99 108 12 107 119 12 minecraft:emerald_block");
            context.waitFor(client -> client.level.getBlockState(new BlockPos(103, 114, 12)).is(Blocks.EMERALD_BLOCK), 180);
            world.getConnection().waitForChunksRender();
            var end = context.computeOnClient(client -> NetherSnapshots.capture(client.level, client.player.chunkPosition(),
                    client.player.getEyePosition(), 2));
            var endFile = NetherSnapshots.fileFor(directory.resolve("end-routes"), child.key());
            var childRoot = NetherSnapshots.encodeRegion(end);
            childRoot.putString("route", "end_portal");
            childRoot.put("viewer", child.toTag());
            var position = new CompoundTag();
            position.putString("dimension", "minecraft:the_end");
            position.putDouble("x", 103.5);
            position.putDouble("y", 113);
            position.putDouble("z", 7.5);
            position.putFloat("yaw", 0);
            position.putFloat("pitch", 0);
            childRoot.put("arrival", position);
            write(endFile, childRoot);

            server.runCommand(OVERWORLD + "tp @a 64.25 85 0.62 0 8");
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                    && client.gui.screen() == null && Math.abs(client.player.getZ() - 0.62) < 0.025, 280);
            var witness = context.computeOnClient(client -> {
                var previous = new Tracker(MARKER_SECTION, Level.OVERWORLD);
                tracker = previous;
                AutomaticPreviews.enable(true);
                return previous;
            });
            context.waitFor(client -> witness.before.isDone(), 350);
            int beforePixels = witness.before.join();
            var scene = context.computeOnClient(client -> PreviewSession.nestedSceneIdentity());
            var target = context.computeOnClient(client -> PreviewSession.nestedTargetIdentity());
            var mesh = context.computeOnClient(client -> PreviewSession.nestedMeshIdentity(MARKER_SECTION));
            long loads = context.computeOnClient(client -> PreviewSession.nestedSceneLoadCount());
            if (beforePixels < 30 || scene == null || target == null || mesh == null)
                throw new AssertionError("The confirmed cached child wasn't visible before crossing: " + beforePixels);
            // Let the source player make a real timed transfer; no synthetic respawn or preview state activation.
            server.runCommand("gamerule minecraft:players_nether_portal_default_delay 30");
            server.runCommand("gamemode survival @a");
            server.runOnServer(instance -> instance.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
            server.runCommand(OVERWORLD + "tp @a 64.25 85 2.28 0 8");
            context.waitFor(client -> client.level.dimension().equals(Level.NETHER) && witness.held.isDone(), 330);
            int heldPixels = witness.held.join();
            context.waitFor(client -> witness.live.isDone(), 140);
            int livePixels = witness.live.join();
            if (heldPixels < 30 || livePixels < 30 || witness.heldScene != scene || witness.liveScene != scene
                    || witness.heldTarget != target || witness.liveTarget != target
                    || witness.heldMesh != mesh || witness.liveMesh != mesh)
                throw new AssertionError("Child on first held/live frame failed: RGB " + beforePixels + "/" + heldPixels
                        + "/" + livePixels + ", scene " + (witness.heldScene == scene) + "/" + (witness.liveScene == scene)
                        + ", target " + (witness.heldTarget == target) + "/" + (witness.liveTarget == target)
                        + ", mesh " + (witness.heldMesh == mesh) + "/" + (witness.liveMesh == mesh));
            var sameWorld = context.computeOnClient(client -> client.level);
            server.runCommand(NETHER + "tp @a 8.25 65 1.1 180 0");
            context.waitFor(client -> Math.abs(client.player.getYRot()) > 170, 100);
            long away = context.computeOnClient(client -> PreviewSession.liveChildFrameCount());
            context.waitTicks(5);
            if (context.computeOnClient(client -> PreviewSession.liveChildFrameCount()) != away
                    || context.computeOnClient(client -> PreviewSession.nestedTargetIdentity()) != target)
                throw new AssertionError("Walking/reversing camera offscreen lost residency or drew offscreen");
            server.runCommand(NETHER + "tp @a 8.25 65 1.3 0 8");
            context.waitFor(client -> PreviewSession.liveChildFrameCount() > away, 80);
            if (context.computeOnClient(client -> PreviewSession.nestedMeshIdentity(MARKER_SECTION)) != mesh
                    || context.computeOnClient(client -> PreviewSession.nestedSceneLoadCount()) != loads
                    || context.computeOnClient(client -> client.level) != sameWorld)
                throw new AssertionError("Looking back reloaded the child or changed world");
            server.runCommand(NETHER + "setblock 8 65 9 minecraft:air");
            context.waitFor(client -> client.level.getBlockState(new BlockPos(8, 65, 9)).isAir(), 100);
            context.waitFor(client -> PreviewSession.nestedSceneIdentity() != scene, 40);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Real Nether outer -> End child handoff: emerald pixels first aperture/held/live={}/{}/{}; same scene, framebuffer and mesh; no new child cache load and changed live geometry released it",
                    beforePixels, heldPixels, livePixels);
        } finally {
            context.runOnClient(client -> tracker = null);
        }
    }

    private static void runEndOuter(ClientGameTestContext context) {
        var source = new BlockPos(103, 90, 2);
        var child = new PortalOpening("minecraft:overworld", new BlockPos(64, 85, 7), Direction.Axis.X, 3, 3);
        var exit = new PortalOpening("minecraft:the_nether", new BlockPos(8, 65, 0), Direction.Axis.X, 3, 3);
        var landmark = new BlockPos(10, 67, 6);
        var marker = SectionPos.of(landmark);
        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            var cache = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            if (context.computeOnClient(client -> client.options.getSoundSourceVolume(SoundSource.MASTER)) != 0f)
                throw new AssertionError("Disposable graphics client must be muted");
            context.runOnClient(client -> { AutomaticPreviews.enable(false); PreviewSession.stop(); });
            server.runCommand("gamemode creative @a");
            server.runCommand("forceload add 48 -16 79 31");
            server.runCommand(END + "forceload add 96 -16 111 15");
            context.waitTicks(38);
            server.runCommand("fill 57 85 -9 72 93 15 minecraft:air");
            server.runCommand("fill 57 84 -9 72 84 15 minecraft:stone");
            server.runCommand("spawnpoint @a 65 85 0 0 0");
            frame(server, "", child);

            server.runCommand(END + "fill 98 90 -8 110 96 7 minecraft:air");
            server.runCommand(END + "fill 98 89 -8 110 89 7 minecraft:stone");
            server.runCommand(END + "fill 102 90 1 104 90 3 minecraft:end_portal");
            server.runCommand(END + "tp @a 103.5 90 -3.25 0 8");
            context.waitFor(client -> client.level.dimension().equals(Level.END)
                    && client.level.getBlockState(source).is(Blocks.END_PORTAL) && client.gui.screen() == null, 230);
            var opening = context.computeOnClient(client -> EndPortalPatch.at(client.level, source).orElseThrow());

            // First return follows vanilla credits and teaches the actual Overworld spawn/orientation.
            // The second return uses that observed route, not an invented End -> Nether native link.
            long captures = EndSnapshotCapture.completedCount();
            server.runCommand(END + "tp @a 103.5 90 2.5 0 8");
            context.waitFor(client -> client.gui.screen() instanceof WinScreen
                    || client.level.dimension().equals(Level.OVERWORLD), 320);
            context.runOnClient(client -> {
                if (client.gui.screen() instanceof WinScreen credits) credits.onClose();
            });
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                    && client.gui.screen() == null && EndSnapshotCapture.completedCount() > captures, 360);
            var routeFile = NetherSnapshots.fileFor(cache.resolve("end-routes"), opening.key());
            context.waitFor(client -> Files.isRegularFile(routeFile), 100);
            var codec = net.minecraft.world.level.chunk.PalettedContainer.codecRW(
                    net.minecraft.world.level.block.state.BlockState.CODEC,
                    net.minecraft.world.level.chunk.Strategy.createForBlockStates(net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY),
                    Blocks.AIR.defaultBlockState());
            try {
                var stock = SnapshotRegion.readEnd(routeFile, opening, codec);
                var cachedChild = PortalOpening.at("minecraft:overworld", child.corner(), stock.region()::blockState, true);
                if (!stock.region().destinationDimension().equals("minecraft:overworld")
                        || cachedChild.filter(child::equals).isEmpty())
                    throw new AssertionError("Stock End return did not capture the exact legitimate Overworld Nether child: "
                            + stock.position() + " " + cachedChild);
            } catch (IOException failure) { throw new UncheckedIOException(failure); }

            server.runCommand(NETHER + "tp @a 9.5 65 -3.5 0 0");
            context.waitFor(client -> client.level.dimension().equals(Level.NETHER) && client.gui.screen() == null, 230);
            server.runCommand(NETHER + "fill 3 65 -8 16 76 12 minecraft:air");
            server.runCommand(NETHER + "fill 3 64 -8 16 64 12 minecraft:polished_blackstone_bricks");
            server.runCommand(NETHER + "fill 5 65 6 15 74 6 minecraft:emerald_block");
            frame(server, NETHER, exit);
            server.runCommand(NETHER + "setblock 8 67 5 minecraft:glowstone");
            server.runCommand(NETHER + "setblock 12 67 5 minecraft:glowstone");
            context.waitFor(client -> client.level.getBlockState(landmark).is(Blocks.EMERALD_BLOCK)
                    && PortalOpening.at(client.level, exit.corner()).filter(exit::equals).isPresent(), 230);
            world.getConnection().waitForChunksRender();
            // Teach this independent link by taking a real, ordinary Nether crossing.
            // The cache must be the record the client saved from actual geometry and arrival.
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            server.runOnServer(instance -> instance.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
            server.runCommand(NETHER + "tp @a 9.5 65 0.5 0 0");
            var nativeChild = NetherSnapshots.fileFor(cache, child);
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                    && client.gui.screen() == null && Files.isRegularFile(nativeChild), 280);
            try {
                var record = SnapshotRegion.read(nativeChild, child, codec);
                if (!exit.equals(record.destination()) || !record.blockState(landmark).orElseThrow().is(Blocks.EMERALD_BLOCK))
                    throw new AssertionError("Observed Overworld child did not link exact intended Nether landmark: " + record.destination());
            } catch (IOException failure) { throw new UncheckedIOException(failure); }
            context.runOnClient(client -> { AutomaticPreviews.enable(false); PreviewSession.stop(); });

            server.runCommand(END + "tp @a 103.5 90 -3.25 0 8");
            context.waitFor(client -> client.level.dimension().equals(Level.END)
                    && client.gui.screen() == null && Math.abs(client.player.getZ() + 3.25) < 0.025, 240);
            var test = context.computeOnClient(client -> {
                Tracker value = new Tracker(marker, Level.END);
                tracker = value;
                AutomaticPreviews.enable(true);
                return value;
            });
            long outerFrames = context.computeOnClient(client -> PreviewSession.endFrameCount());
            context.waitFor(client -> PreviewSession.isActiveFor(client.level, opening)
                    && PreviewSession.endFrameCount() > outerFrames, 230);
            context.waitFor(client -> test.before.isDone(), 340);
            int outside = test.before.join();
            var scene = context.computeOnClient(client -> PreviewSession.nestedSceneIdentity());
            var target = context.computeOnClient(client -> PreviewSession.nestedTargetIdentity());
            var mesh = context.computeOnClient(client -> PreviewSession.nestedMeshIdentity(marker));
            long loads = context.computeOnClient(client -> PreviewSession.nestedSceneLoadCount());
            if (outside < 30 || scene == null || target == null || mesh == null)
                throw new AssertionError("End return did not show the cached Nether child before entry: " + outside);

            server.runOnServer(instance -> instance.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
            server.runCommand(END + "tp @a 103.5 90 1.26 0 8");
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD) && test.held.isDone(), 360);
            context.waitFor(client -> test.live.isDone(), 150);
            int held = test.held.join(), live = test.live.join();
            if (held < 30 || live < 30 || test.heldScene != scene || test.liveScene != scene
                    || test.heldTarget != target || test.liveTarget != target || test.heldMesh != mesh || test.liveMesh != mesh)
                throw new AssertionError("End return's first held/live child failed: pixels " + outside + "/" + held + "/" + live
                        + ", scene " + (test.heldScene == scene) + "/" + (test.liveScene == scene)
                        + ", target " + (test.heldTarget == target) + "/" + (test.liveTarget == target)
                        + ", mesh " + (test.heldMesh == mesh) + "/" + (test.liveMesh == mesh));

            server.runCommand(OVERWORLD + "tp @a 65.5 85 1.3 180 0");
            context.waitFor(client -> Math.abs(client.player.getYRot()) > 170, 100);
            long away = context.computeOnClient(client -> PreviewSession.liveChildFrameCount());
            context.waitTicks(6);
            if (context.computeOnClient(client -> PreviewSession.liveChildFrameCount()) != away
                    || context.computeOnClient(client -> PreviewSession.nestedTargetIdentity()) != target)
                throw new AssertionError("Turning away in live Overworld did not preserve the exact idle child");
            server.runCommand(OVERWORLD + "tp @a 65.5 85 1.5 0 0");
            context.waitFor(client -> PreviewSession.liveChildFrameCount() > away, 90);
            if (context.computeOnClient(client -> PreviewSession.nestedMeshIdentity(marker)) != mesh
                    || context.computeOnClient(client -> PreviewSession.nestedSceneLoadCount()) != loads)
                throw new AssertionError("End return child rebuilt after turning back");
            server.runCommand("setblock 65 86 7 minecraft:air");
            context.waitFor(client -> client.level.getBlockState(new BlockPos(65, 86, 7)).isAir(), 100);
            context.waitFor(client -> PreviewSession.nestedSceneIdentity() != scene, 50);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Real End return -> Overworld Nether child handoff: emerald first aperture/held/live={}/{}/{}; same scene, framebuffer and mesh; no cache reload and mismatched geometry retired",
                    outside, held, live);
        } finally {
            context.runOnClient(client -> tracker = null);
        }
    }

    private static void frame(net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server,
                              String dimension, PortalOpening portal) {
        var p = portal.corner();
        int x = p.getX(), y = p.getY(), z = p.getZ();
        int w = portal.width(), h = portal.height();
        server.runCommand(dimension + "fill " + (x - 1) + " " + (y - 1) + " " + z + " " + (x + w)
                + " " + (y + h) + " " + z + " minecraft:obsidian");
        server.runCommand(dimension + "fill " + x + " " + y + " " + z + " " + (x + w - 1)
                + " " + (y + h - 1) + " " + z + " minecraft:air");
        server.runCommand(dimension + "setblock " + x + " " + y + " " + z + " minecraft:fire");
    }

    private static void write(Path file, CompoundTag root) {
        try {
            Files.createDirectories(file.getParent());
            NbtIo.writeCompressed(root, file);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private static void capture(RenderTarget target, CompletableFuture<Integer> result) {
        Screenshot.takeScreenshot(target, image -> {
            try (image) {
                int pixels = 0;
                for (int y = image.getHeight() / 6; y < image.getHeight() * 5 / 6; y++)
                    for (int x = image.getWidth() / 6; x < image.getWidth() * 5 / 6; x++) {
                        int color = image.getPixel(x, y);
                        int red = color >>> 16 & 255, green = color >>> 8 & 255, blue = color & 255;
                        if (green > 70 && green > red + 26 && green > blue + 22) pixels++;
                    }
                result.complete(pixels);
            } catch (RuntimeException failure) { result.completeExceptionally(failure); }
        });
    }

    private static final class Tracker {
        private final long apertureStart = PreviewSession.nestedCompositeFrameCount();
        private final long heldStart = PreviewSession.heldChildFrameCount();
        private final long liveStart = PreviewSession.liveChildFrameCount();
        final CompletableFuture<Integer> before = new CompletableFuture<>(), held = new CompletableFuture<>(),
                live = new CompletableFuture<>();
        Object heldScene, liveScene, heldTarget, liveTarget, heldMesh, liveMesh;
        boolean capturedBefore, capturedHeld, capturedLive;
        private final SectionPos marker;
        private final ResourceKey<Level> outsideDimension;

        Tracker(SectionPos marker, ResourceKey<Level> outsideDimension) {
            this.marker = marker;
            this.outsideDimension = outsideDimension;
        }

        void observe(Minecraft client) {
            if (!capturedBefore && client.level.dimension().equals(outsideDimension)
                    && PreviewSession.nestedCompositeFrameCount() > apertureStart && PreviewSession.activeTarget() != null) {
                capturedBefore = true;
                capture(PreviewSession.activeTarget().target(), before);
            }
            if (!capturedHeld && PreviewSession.heldChildFrameCount() > heldStart && PreviewSession.heldChildOutput() != null) {
                capturedHeld = true;
                heldScene = PreviewSession.nestedSceneIdentity();
                heldTarget = PreviewSession.nestedTargetIdentity();
                heldMesh = PreviewSession.nestedMeshIdentity(marker);
                capture(PreviewSession.heldChildOutput(), held);
            }
            if (!capturedLive && PreviewSession.liveChildFrameCount() > liveStart) {
                capturedLive = true;
                liveScene = PreviewSession.nestedSceneIdentity();
                liveTarget = PreviewSession.nestedTargetIdentity();
                liveMesh = PreviewSession.nestedMeshIdentity(marker);
                capture(client.gameRenderer.mainRenderTarget(), live);
            }
        }
    }
}
