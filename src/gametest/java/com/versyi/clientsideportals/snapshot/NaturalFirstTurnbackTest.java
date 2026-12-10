package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.transition.PortalTransitions;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Stock zero-delay transfer, actual forward input and actual destination camera, not a destination pose teleport. */
@SuppressWarnings("UnstableApiUsage")
public final class NaturalFirstTurnbackTest implements FabricClientGameTest {
    private static final boolean ENABLED = Boolean.getBoolean("clientSidePortals.testNaturalTurnback");
    private static final String N = "execute in minecraft:the_nether run ";
    private static final PortalOpening OW = new PortalOpening("minecraft:overworld",
            new BlockPos(39, 81, 4), Direction.Axis.X, 2, 3);
    private static final PortalOpening NETHER = new PortalOpening("minecraft:the_nether",
            new BlockPos(4, 49, 4), Direction.Axis.X, 2, 3);
    private static final int AREA = 17 * 17, FRAMES = 6;
    private static Witness active;
    private static long render;

    @Override public void runTest(ClientGameTestContext context) {
        if (!ENABLED) return;
        context.runOnClient(c -> {
            if (c.options.getSoundSourceVolume(SoundSource.MASTER) != 0)
                throw new AssertionError("Natural turnback client must be muted");
            c.options.bobView().set(false);
            c.options.fovEffectScale().set(0d);
            c.options.framerateLimit().set(60);
        });
        try (var game = context.worldBuilder().create()) {
            var server = game.getServer();
            game.getConnection().waitForChunksRender();
            CreativeReturnReadinessTest.buildPortals(context, server);
            server.runCommand("gamemode survival @a");
            server.runCommand("gamerule minecraft:players_nether_portal_default_delay 0");
            server.runCommand("gamerule minecraft:advance_time false");
            server.runCommand("time set noon");
            server.runCommand("weather clear");
            server.runCommand(N + "fill 0 49 -3 11 54 -3 minecraft:cyan_concrete");
            server.runCommand(N + "fill 0 49 9 11 54 9 minecraft:cyan_concrete");

            // Independent fresh stock-aperture control before crossing or caching.
            positionForWalk(context, server, false, 7.5);
            verifyUnknown(context);
            // Learn both physical routes by walking through the stock blocks.
            warmWalk(context, server, false);
            warmWalk(context, server, true);
            var cache = context.computeOnClient(c -> PortalCacheScope.current(c).directory());
            context.waitFor(c -> Files.isRegularFile(NetherSnapshots.fileFor(cache, OW)), 100);
            warmWalk(context, server, false);

            // Last setup position is in the SOURCE world, outside its aperture.
            // No command teleport, level generation override, or synthetic
            // dimension callback once the witness arms.
            positionForWalk(context, server, true, 5.4);
            context.waitFor(c -> PreviewSession.isPreparedFor(c.level, NETHER)
                    && PreviewSession.activeTarget() != null && c.gui.screen() == null, 200);
            resetCooldown(server);
            var watched = context.computeOnClient(c -> {
                if (!Files.isRegularFile(NetherSnapshots.fileFor(cache, OW)) || c.level.dimension() != Level.NETHER)
                    throw new AssertionError("Measured return lacks independently learned reverse link");
                var probe = new Witness(c, false);
                active = probe;
                c.options.keyUp.setDown(true);
                return probe;
            });
            try {
                try {
                    context.waitFor(c -> watched.complete(), 220);
                } catch (AssertionError timeout) {
                    throw new AssertionError(context.computeOnClient(c -> watched.progress()), timeout);
                }
                watched.verify();
            } finally {
                context.runOnClient(c -> {
                    active = null;
                    c.options.keyUp.setDown(false);
                    c.options.keyDown.setDown(false);
                });
            }
        }
    }

    private static void warmWalk(ClientGameTestContext context, TestServerContext server, boolean fromNether) {
        positionForWalk(context, server, fromNether, 5.4);
        resetCooldown(server);
        var input = context.getInput();
        input.holdKey(options -> options.keyUp);
        try {
            context.waitFor(c -> c.level != null && c.level.dimension() == (fromNether ? Level.OVERWORLD : Level.NETHER)
                    && c.gui.screen() == null, 160);
        } finally {
            input.releaseKey(options -> options.keyUp);
        }
    }

    private static void positionForWalk(ClientGameTestContext context, TestServerContext server,
                                        boolean fromNether, double z) {
        String prefix = fromNether ? N : "";
        double x = fromNether ? 5.0 : 40.0;
        int y = fromNether ? 49 : 81;
        server.runCommand(prefix + "tp @a " + x + " " + y + " " + z + " 180 0");
        context.waitFor(c -> c.player != null && c.level != null
                && c.level.dimension() == (fromNether ? Level.NETHER : Level.OVERWORLD)
                && Math.abs(c.player.getX() - x) < .02 && Math.abs(c.player.getZ() - z) < .02
                && Math.abs(Math.abs(Mth.wrapDegrees(c.player.getYRot())) - 180) < .1, 40);
    }

    private static void resetCooldown(TestServerContext server) {
        server.runOnServer(i -> i.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
    }

    private static void verifyUnknown(ClientGameTestContext context) {
        // Prove base Minecraft has a compiled physical portal section at the
        // setup pose. The first run armed immediately on its setup teleport,
        // when even the freshly built native mesh could still be absent.
        context.waitFor(c -> c.levelRenderer.isSectionCompiledAndVisible(OW.corner(), 0L), 120);
        long beforeAway = context.computeOnClient(c -> {
            c.player.setYRot(0);
            c.player.setOldRot();
            return render;
        });
        context.waitFor(c -> render > beforeAway && Math.abs(Mth.wrapDegrees(c.gameRenderer.mainCamera().yRot())) < .5f, 30);
        var probe = context.computeOnClient(c -> {
            if (PreviewSession.confirmedInstance(c.level, OW) != null)
                throw new AssertionError("Fresh unknown stock control unexpectedly contained a confirmed return");
            active = new Witness(c, true);
            c.player.setYRot(180);
            c.player.setOldRot();
            return active;
        });
        try {
            context.waitFor(c -> probe.complete(), 50);
            probe.verify();
        } finally {
            context.runOnClient(c -> active = null);
        }
    }

    public static void finalRender() {
        if (!ENABLED) return;
        long serial = ++render;
        if (active != null) active.observe(Minecraft.getInstance(), serial);
    }

    private record Pose(long serial, Vec3 eye, float yaw, float pitch, boolean interactive,
                        boolean looksBack, double signedDistance, boolean geometricallyVisible) {}
    private record Color(long serial, int cyan, int purple, long fallback, long drawn) {}

    private static final class Witness {
        final boolean unknown;
        final long baselineFallback, baselineDraws, baselineCommits;
        final List<Pose> frames = new ArrayList<>();
        final Color[] colors = new Color[FRAMES];
        long switched = -1, firstInteractive = -1, turn = -1;
        Pose nativePose;
        int samples, side, sourceRenders;
        long committed;
        final double sourceStartZ;
        double sourceNearestZ;

        Witness(Minecraft client, boolean unknown) {
            this.unknown = unknown;
            baselineFallback = PreviewSession.firstVisibleFallbackFrames();
            baselineDraws = PreviewSession.frameCount();
            baselineCommits = PortalTransitions.instantCommitCount();
            sourceStartZ = client.player.getZ();
            sourceNearestZ = sourceStartZ;
            if (unknown) side = 1;
        }

        void observe(Minecraft client, long serial) {
            if (client.level == null || client.player == null || complete()) return;
            if (!unknown && client.level.dimension() == Level.NETHER && switched < 0) {
                sourceRenders++;
                sourceNearestZ = Math.min(sourceNearestZ, client.player.getZ());
                return;
            }
            if (client.level.dimension() != Level.OVERWORLD) return;
            if (switched == -1) switched = serial;
            if (frames.size() >= 180) return;
            var camera = client.gameRenderer.mainCamera();
            boolean interactive = client.gui.screen() == null && client.options.getCameraType().isFirstPerson();
            var eye = camera.position();
            float yaw = camera.yRot(), pitch = camera.xRot();
            double dist = eye.z - (OW.corner().getZ() + .5);
            boolean looking = side != 0 && Math.abs(Mth.wrapDegrees(yaw - (side > 0 ? 180 : 0))) < .5;
            boolean visible = interactive && looking && centerVisible(eye, pitch, side, dist);
            var pose = new Pose(serial, eye, yaw, pitch, interactive, looking, dist, visible);
            frames.add(pose);
            if (!interactive) return;
            if (firstInteractive < 0) firstInteractive = serial;
            if (!unknown && turn == -1) {
                nativePose = pose; // record exactly what stock handed us before changing view.
                committed = PortalTransitions.instantCommitCount() - baselineCommits;
                double outgoing = client.player.getDeltaMovement().z;
                if (Math.abs(dist) <= .13 && Math.abs(outgoing) < .005)
                    outgoing = Vec3.directionFromRotation(pitch, yaw).z;
                side = (Math.abs(dist) > .13 ? dist : outgoing) < 0 ? -1 : 1;
                turn = serial;
                client.player.setYRot(side > 0 ? 180 : 0);
                // Roll/pitch are not manufactured, and no position is written.
                client.player.setOldRot();
                client.options.keyUp.setDown(false);
                client.options.keyDown.setDown(true);
                return;
            }
            if (visible && samples < FRAMES) {
                int slot = samples++;
                long fallback = PreviewSession.firstVisibleFallbackFrames() - baselineFallback;
                long drawn = PreviewSession.frameCount() - baselineDraws;
                Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
                    try (image) {
                        int cyan = 0, purple = 0, x = image.getWidth()/2;
                        int y = image.getHeight()/2 - 22 * image.getHeight()/480;
                        for (int dy=-8; dy<=8; dy++) for (int dx=-8; dx<=8; dx++) {
                            int pixel = image.getPixel(x+dx, y+dy);
                            int r = pixel >>> 16 & 255, g = pixel >>> 8 & 255, b = pixel & 255;
                            if (g >= r + 14 && b >= r + 14) cyan++;
                            if (r >= g + 12 && b >= g + 25) purple++;
                        }
                        colors[slot] = new Color(serial, cyan, purple, fallback, drawn);
                    }
                });
            }
        }

        // Beyond the film's outer face (1/8 block from its midplane) and
        // normal 1/20-block near plane. A centered 17² ROI is wholly inside
        // portal X/Y bounds with margin to avoid frame geometry/crosshair.
        private static boolean centerVisible(Vec3 eye, float pitch, int side, double dist) {
            if (dist * side <= .18 || eye.x < 39.25 || eye.x > 40.75) return false;
            double y = eye.y - Math.tan(Math.toRadians(pitch)) * Math.abs(dist);
            return y >= 81.4 && y <= 83.6 && Math.abs(dist) < 4;
        }

        boolean complete() { return colors[FRAMES - 1] != null; }

        String progress() {
            return "natural turnback: source frames=" + sourceRenders + ", walking z=" + sourceStartZ + "→"
                    + sourceNearestZ + ", switched=" + switched + ", first-interactive=" + firstInteractive
                    + ", native=" + nativePose + ", turn=" + turn + ", sampled=" + samples
                    + ", last destination poses=" + frames.subList(Math.max(0, frames.size()-8), frames.size());
        }

        void verify() {
            var expected = frames.stream().filter(Pose::geometricallyVisible).findFirst().orElseThrow();
            if (!unknown && (sourceRenders <= 0 || sourceStartZ - sourceNearestZ < .20 || switched < 0 || turn != firstInteractive
                    || colors[0].serial <= turn || committed != 1))
                throw new AssertionError("Did not witness one stock transfer and immediate first interactive turn; native="
                        + nativePose + ", commits=" + committed + "; " + progress());
            if (colors[0].serial != expected.serial)
                throw new AssertionError("Skipped first geometrically visible reverse frame");
            for (int i = 0; i < FRAMES; i++) {
                var frame = colors[i];
                if (frame.serial != colors[0].serial + i
                        || (unknown ? frame.purple < AREA * 3 / 4 || frame.cyan > AREA / 10 : frame.cyan < AREA / 2))
                    throw new AssertionError("Unexpected aperture in consecutive completed frame " + i
                            + ", all=" + List.of(colors) + ", native=" + nativePose + ", first visible=" + expected);
            }
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Natural first-turn {}: switch={}, first-interactive={}, native={}, turn={}, first-visible={}, samples={}",
                    unknown ? "unknown stock control" : "confirmed prepared return", switched, firstInteractive,
                    nativePose, turn, expected, List.of(colors));
        }
    }
}
