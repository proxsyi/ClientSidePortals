package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.WinScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;

/**
 * Saved-world rejoin verification.
 * Phase 1 (build): create world, build Nether / End entrance / End return
 * scenes exactly as PipMixedTest did, cross every link by vanilla travel,
 * then save (close TestSingleplayerContext) so a truly persisted world exists.
 * Phase 2 (rejoin): fresh process re-opens the saved world; first playable
 * frame at each warmed viewpoint must be non-blank and non-vanilla
 * (distinct landmark pixels present) — blank-or-vanilla is failure.
 */
@SuppressWarnings("UnstableApiUsage")
public final class SavedRejoinWarmTest implements FabricClientGameTest {
    private static final String MODE = System.getProperty("clientSidePortals.testSavedRejoin", "");
    private static final String PARK = System.getProperty("clientSidePortals.testSavedRejoinPark", "nether");
    private static final String OW = "execute in minecraft:overworld run ";
    private static final String N = "execute in minecraft:the_nether run ";
    private static final String END = "execute in minecraft:the_end run ";
    private static final PortalOpening OUTER = new PortalOpening("minecraft:the_nether",
            new BlockPos(4, 65, 2), Direction.Axis.X, 8, 5);
    private static final PortalOpening ARRIVE = new PortalOpening("minecraft:overworld",
            new BlockPos(60, 85, 2), Direction.Axis.X, 8, 5);
    private static final BlockPos ENTRANCE = new BlockPos(64, 85, 6);
    private static final BlockPos EXIT = new BlockPos(94, 49, 0);

    @Override public void runTest(ClientGameTestContext context) {
        if ("build".equals(MODE)) buildWarm(context);
        else if ("rejoin".equals(MODE)) rejoinVerify(context);
        else if ("first".equals(MODE)) rejoinFirst(context);
    }

    private void buildWarm(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            mute(context);
            server.runCommand("gamemode creative @a");
            server.runCommand("gamerule minecraft:advance_time false");
            server.runCommand("gamerule minecraft:advance_weather false");
            server.runCommand(OW + "weather clear");
            server.runCommand(OW + "time set noon");
            server.runCommand(OW + "forceload add 48 -16 79 63");
            server.runCommand(N + "forceload add -16 -16 15 15");
            server.runCommand(END + "forceload add 80 -16 111 15");
            context.waitTicks(38);
            server.runCommand(OW + "fill 56 85 -5 72 96 12 minecraft:air");
            server.runCommand(OW + "fill 56 84 -5 72 84 12 minecraft:stone");
            server.runCommand(OW + "fill 57 87 9 71 93 9 minecraft:red_concrete");
            server.runCommand(OW + "fill 63 85 5 65 85 7 minecraft:end_portal");
            server.runCommand(OW + "fill 58 85 30 72 96 47 minecraft:air");
            server.runCommand(OW + "fill 58 84 30 72 84 47 minecraft:stone");
            server.runCommand(OW + "fill 58 85 40 72 95 40 minecraft:lime_concrete");
            server.runCommand("spawnpoint @a 64 85 34 0 0");
            frame(server, OW, ARRIVE);
            server.runCommand(N + "fill 0 65 -4 15 78 10 minecraft:air");
            server.runCommand(N + "fill 0 64 -4 15 64 10 minecraft:polished_blackstone_bricks");
            frame(server, N, OUTER);
            server.runCommand(END + "fill 90 49 -7 105 62 7 minecraft:air");
            server.runCommand(END + "fill 90 48 -7 105 48 7 minecraft:stone");
            server.runCommand(END + "fill 93 49 -1 95 49 1 minecraft:end_portal");

            long endCaptures = EndSnapshotCapture.completedCount();
            server.runCommand(OW + "tp @a 64.5 85 3.9 0 9");
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                    && client.level.getBlockState(ENTRANCE).is(Blocks.END_PORTAL), 240);
            clearCooldown(server);
            server.runCommand(OW + "tp @a 64.5 85 6.5 60 -42");
            context.waitFor(client -> client.level.dimension().equals(Level.END) && client.gui.screen() == null, 320);
            server.runCommand(END + "fill 96 49 -1 98 49 1 minecraft:cyan_concrete");
            context.waitFor(client -> EndSnapshotCapture.completedCount() > endCaptures, 320);
            clearCooldown(server);
            server.runCommand(END + "tp @a 94.5 49 0.5 90 9");
            context.waitFor(client -> client.gui.screen() instanceof WinScreen
                    || client.level.dimension().equals(Level.OVERWORLD), 300);
            context.runOnClient(client -> {
                if (client.gui.screen() instanceof WinScreen credits) credits.onClose();
            });
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD) && client.gui.screen() == null
                    && EndSnapshotCapture.completedCount() > endCaptures + 1, 340);

            server.runCommand(OW + "tp @a 64.25 85 0.6 0 9");
            context.waitFor(client -> Math.abs(client.player.getZ() - .6) < .03
                    && PortalOpening.at(client.level, ARRIVE.corner()).filter(ARRIVE::equals).isPresent(), 200);
            world.getConnection().waitForChunksRender();
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            clearCooldown(server);
            server.runCommand(OW + "tp @a 64.25 85 2.5 0 9");
            var cache = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            var outerFile = NetherSnapshots.fileFor(cache, OUTER);
            context.waitFor(client -> client.level.dimension().equals(Level.NETHER)
                    && client.gui.screen() == null && Files.isRegularFile(outerFile), 300);
            // Park the player already facing the chosen opening, then save by closing.
            // The saved player position/rotation is what rejoin-first later samples.
            switch (PARK) {
                case "entrance" -> {
                    server.runCommand(OW + "tp @a 64.5 85 3.5 0 35");
                    context.waitFor(client -> Math.abs(client.player.getX() - 64.5) < .05
                            && Math.abs(client.player.getY() - 85) < .05
                            && Math.abs(client.player.getZ() - 3.5) < .05
                            && client.player.onGround(), 200);
                }
                case "return" -> {
                    server.runCommand(END + "tp @a 96.5 51 0.5 90 9");
                    context.waitFor(client -> Math.abs(client.player.getX() - 96.5) < .05
                            && Math.abs(client.player.getY() - 50) < .06
                            && Math.abs(client.player.getZ() - .5) < .05
                            && client.player.onGround(), 200);
                }
                default -> {
                    server.runCommand(N + "tp @a 8.25 65 0.62 0 25");
                    context.waitFor(client -> Math.abs(client.player.getZ() - .62) < .04, 100);
                }
            }
            context.waitTicks(10);
            var savedDir = world.getWorldSave().getSaveDirectory();
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "SavedRejoin build saved world dir={} levelExists={} snapshotsPresent",
                    savedDir, Files.isRegularFile(savedDir.resolve("level.dat")));
            // try-with-resources close() persists the world (integrated server save).
        }
    }

    private void rejoinVerify(ClientGameTestContext context) {
        // Full process restart: this JVM is fresh; PreviewSession statics are empty.
        // Re-open the truly saved world from the build phase through the production
        // singleplayer load path, then verify first-playable views warm from the
        // persisted level + client-side-portals snapshots on disk.
        var saveName = System.getProperty("clientSidePortals.testSavedRejoinWorld", "");
        if (saveName.isBlank()) throw new AssertionError("SavedRejoin rejoin requires testSavedRejoinWorld");
        var saveDir = java.nio.file.Path.of(saveName);
        if (!Files.isRegularFile(saveDir.resolve("level.dat")))
            throw new AssertionError("Saved world level.dat missing: " + saveDir);
        var save = new net.fabricmc.fabric.impl.client.gametest.world.TestWorldSaveImpl(context, saveDir);
        try (var world = save.open()) {
            var server = world.getServer();
            mute(context);
            context.waitFor(client -> client.level != null && client.player != null
                    && client.gui.screen() == null, 600);
            server.runCommand("gamemode creative @a");
            server.runCommand("gamerule minecraft:advance_time false");
            server.runCommand("gamerule minecraft:advance_weather false");
            server.runCommand(OW + "weather clear");
            server.runCommand(OW + "time set noon");
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            int[] nether = checkView(context, world, server, N + "tp @a 8.25 65 0.62 0 25",
                    Level.NETHER.identifier(), "warmed-nether", 0,
                    client -> client.level != null
                            && PortalOpening.at(client.level, OUTER.corner()).filter(OUTER::equals).isPresent()
                            && PreviewSession.isPreparedFor(client.level, OUTER));
            int[] endEntrance = checkView(context, world, server, OW + "tp @a 64.5 85 3.5 0 35",
                    Level.OVERWORLD.identifier(), "end-entrance", 1,
                    client -> client.level != null
                            && EndPortalPatch.at(client.level, ENTRANCE).map(p ->
                                    PreviewSession.isActiveFor(client.level, p)).orElse(false));
            int[] endReturn = checkView(context, world, server, END + "tp @a 96.5 50 0.5 90 9",
                    Level.END.identifier(), "end-return-overworld", 2,
                    client -> client.level != null
                            && EndPortalPatch.at(client.level, EXIT).map(p ->
                                    PreviewSession.isActiveFor(client.level, p)).orElse(false));
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "SavedRejoin rejoin first-playable verified: save={} nether={} endEntrance={} endReturn={}",
                    saveDir, Arrays.toString(nether), Arrays.toString(endEntrance), Arrays.toString(endReturn));
        }
    }

    private void rejoinFirst(ClientGameTestContext context) {
        // Stricter gate: the saved world was parked already facing the opening.
        // No teleport, no chunk wait, no preview-readiness wait: sample the first
        // presented frame at the tick the loading screen clears. AutomaticPreviews
        // stays enabled from process start (production startup, no mute() disable).
        var saveName = System.getProperty("clientSidePortals.testSavedRejoinWorld", "");
        if (saveName.isBlank()) throw new AssertionError("SavedRejoin first requires testSavedRejoinWorld");
        var saveDir = java.nio.file.Path.of(saveName);
        if (!Files.isRegularFile(saveDir.resolve("level.dat")))
            throw new AssertionError("Saved world level.dat missing: " + saveDir);
        int expectedLandmark = switch (PARK) {
            case "entrance" -> 1;
            case "return" -> 2;
            default -> 0;
        };
        var save = new net.fabricmc.fabric.impl.client.gametest.world.TestWorldSaveImpl(context, saveDir);
        try (var world = save.open()) {
            context.runOnClient(client -> {
                if (client.options.getSoundSourceVolume(SoundSource.MASTER) != 0f)
                    throw new AssertionError("The disposable graphics client is not muted");
                client.options.fovEffectScale().set(0d);
                client.options.bobView().set(false);
            });
            // The ONLY waits: first playable tick (loading screen cleared), then
            // the next presented world frame after the clear. The main render
            // target still holds that presented frame until the following
            // render, so the runOnClient screenshot below reads the literal
            // first playable frame. No teleport, no chunk wait, no
            // preview-readiness wait: if that frame is blank, shows the vanilla
            // portal, or no native preview frame had been drawn yet, FAIL.
            // (Entrance cyan concrete also exists in the vanilla scene, so the
            // draw-counter delta is the operative evidence there.)
            long baselineDraw = PreviewSession.frameCount();
            context.waitFor(client -> client.level != null && client.player != null
                    && client.gui.screen() == null, 600);
            long clearFrames = PreviewSession.worldFrameCount();
            context.waitFor(client -> PreviewSession.worldFrameCount() > clearFrames, 600);
            var drawAtSample = new long[1];
            var result = new CompletableFuture<int[]>();
            var diag = new String[1];
            context.runOnClient(client -> {
                boolean prepared;
                try {
                    prepared = switch (PARK) {
                        case "entrance" -> EndPortalPatch.at(client.level, ENTRANCE)
                                .map(p -> PreviewSession.isActiveFor(client.level, p)).orElse(false);
                        case "return" -> EndPortalPatch.at(client.level, EXIT)
                                .map(p -> PreviewSession.isActiveFor(client.level, p)).orElse(false);
                        default -> PortalOpening.at(client.level, OUTER.corner()).filter(OUTER::equals).isPresent()
                                && PreviewSession.isPreparedFor(client.level, OUTER);
                    };
                } catch (Throwable failure) {
                    prepared = false;
                }
                String stage;
                try { stage = PreviewSession.pipStageSummary(); }
                catch (Throwable failure) { stage = "stage-error:" + failure; }
                drawAtSample[0] = PreviewSession.frameCount();
                var player = client.player;
                diag[0] = "dim=" + client.level.dimension().identifier()
                        + " pos=[" + player.getX() + "," + player.getY() + "," + player.getZ() + "]"
                        + " yaw=" + player.getYRot() + " pitch=" + player.getXRot()
                        + " frames=" + PreviewSession.frameCount()
                        + " wframes=" + PreviewSession.worldFrameCount()
                        + " prepared=" + prepared + " stage=" + stage
                        + " endMissing=" + PreviewSession.remainingEndCoverage()
                        + " endFrames=" + PreviewSession.endFrameCount()
                        + " hold=[" + AutomaticPreviews.holdState() + "]";
                Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
                    try (image) {
                        int w = image.getWidth(), h = image.getHeight();
                        int nonBlank = 0, red = 0, cyan = 0, lime = 0;
                        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                            int c = image.getPixel(x, y);
                            int r = c >>> 16 & 255, g = c >>> 8 & 255, b = c & 255;
                            if (r + g + b > 30) nonBlank++;
                            if (r > 60 && r > g * 1.8 && r > b * 1.75) red++;
                            if (g > 45 && b > 45 && g > r * 1.45 && b > r * 1.45) cyan++;
                            if (g > 60 && g > b * 1.7 && g > r * 1.35) lime++;
                        }
                        result.complete(new int[]{nonBlank, red, cyan, lime});
                    } catch (RuntimeException failure) { result.completeExceptionally(failure); }
                });
            });
            context.waitFor(client -> result.isDone(), 100);
            int[] counts = result.join();
            int expected = counts[1 + expectedLandmark];
            if (counts[0] < 100 || expected < 20 || drawAtSample[0] <= baselineDraw) {
                throw new AssertionError("SavedRejoin first-frame " + PARK + " blank-or-vanilla: "
                        + Arrays.toString(counts) + " expected=" + expected
                        + " (need nonBlank>=100, expected>=20, drawnFrames>=1; drawn="
                        + (drawAtSample[0] - baselineDraw) + ") diag=" + diag[0]);
            }
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "SavedRejoin first-frame verified: park={} save={} counts={} diag={}",
                    PARK, saveDir, Arrays.toString(counts), diag[0]);
        }
    }

    private int[] checkView(ClientGameTestContext context,
                            net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext world,
                            TestServerContext server, String tp, net.minecraft.resources.Identifier dim,
                            String label, int expectedLandmark,
                            java.util.function.Predicate<net.minecraft.client.Minecraft> prepared) {
        server.runCommand(tp);
        context.waitFor(client -> client.level != null && client.player != null
                && client.level.dimension().identifier().equals(dim) && client.gui.screen() == null, 400);
        world.getConnection().waitForChunksRender();
        try {
            context.waitFor(prepared, 420);
        } catch (AssertionError timeout) {
            throw new AssertionError("SavedRejoin " + label + " preview never prepared on rejoin: "
                    + context.computeOnClient(client -> PreviewSession.pipStageSummary()), timeout);
        }
        long framesBefore = context.computeOnClient(client -> PreviewSession.frameCount());
        context.waitFor(client -> PreviewSession.frameCount() > framesBefore + 2, 200);
        var result = new CompletableFuture<int[]>();
        context.runOnClient(client -> {
            Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
                try (image) {
                    int w = image.getWidth(), h = image.getHeight();
                    int nonBlank = 0, red = 0, cyan = 0, lime = 0;
                    for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
                        int c = image.getPixel(x, y);
                        int r = c >>> 16 & 255, g = c >>> 8 & 255, b = c & 255;
                        if (r + g + b > 30) nonBlank++;
                        if (r > 60 && r > g * 1.8 && r > b * 1.75) red++;
                        if (g > 45 && b > 45 && g > r * 1.45 && b > r * 1.45) cyan++;
                        if (g > 60 && g > b * 1.7 && g > r * 1.35) lime++;
                    }
                    result.complete(new int[]{nonBlank, red, cyan, lime});
                } catch (RuntimeException failure) { result.completeExceptionally(failure); }
            });
        });
        context.waitFor(client -> result.isDone(), 100);
        int[] counts = result.join();
        int expected = counts[1 + expectedLandmark];
        if (counts[0] < 100 || expected < 20) {
            throw new AssertionError("SavedRejoin " + label + " first-playable frame blank-or-vanilla: "
                    + Arrays.toString(counts) + " expectedLandmarkIndex=" + expectedLandmark
                    + " expected=" + expected + " (need nonBlank>=100 and expected>=20)");
        }
        return counts;
    }

    private static void mute(ClientGameTestContext context) {
        context.runOnClient(client -> {
            if (client.options.getSoundSourceVolume(SoundSource.MASTER) != 0f)
                throw new AssertionError("The disposable graphics client is not muted");
            client.options.fovEffectScale().set(0d);
            client.options.bobView().set(false);
            AutomaticPreviews.enable(false);
            PreviewSession.stop();
        });
    }

    private static void clearCooldown(TestServerContext server) {
        server.runOnServer(instance -> instance.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
    }

    private static void frame(TestServerContext server, String run, PortalOpening opening) {
        var p = opening.corner();
        int x = p.getX(), y = p.getY(), z = p.getZ(), w = opening.width(), h = opening.height();
        server.runCommand(run + "fill " + (x - 1) + " " + (y - 1) + " " + z + " " + (x + w)
                + " " + (y + h) + " " + z + " minecraft:obsidian");
        server.runCommand(run + "fill " + x + " " + y + " " + z + " " + (x + w - 1) + " " + (y + h - 1) + " " + z + " minecraft:air");
        server.runCommand(run + "setblock " + x + " " + y + " " + z + " minecraft:fire");
    }
}
