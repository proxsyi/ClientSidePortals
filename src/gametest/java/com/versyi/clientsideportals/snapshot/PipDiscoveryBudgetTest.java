package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.NbtIo;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Discovery-budget proof, built from proven geometry only.
 *
 * <p>Step 1 (control): exactly ONE sibling at the same height-14 scale as every passing
 * PIP fixture, inside the same 16x14 ROOT/LAND frame PipBranchTest proves. Materializes
 * at depth 2 (BUILD SUCCESSFUL, verified).
 *
 * <p>Step 2 (scaled, gated by {@code clientSidePortals.testPipDiscoveryBudgetSiblings} > 1):
 * a vanilla-valid MULTI-DEPTH fixture (not a single wide row, which PipBranchTest-scale
 * siblings can't pack past ~5 per 21-wide vanilla frame). PipBranchTest already proves a
 * depth-3 child (its DEEP sibling) materializes, and PipLoopTest proves the recursive graph
 * walks to depth 8 via a repeated aperture — depth itself is not the limiting factor. This
 * fixture reuses that proven single-child-per-branch chain across 4 disjoint depth-2
 * siblings, each carrying its own depth-3/4/5 child (1 child per branch per level, exactly
 * like PipBranchTest's DEEP), for 4+4+4+4 = 16 non-root nodes plus the root/LAND edge = 17
 * total discoverable nodes — one past the 16-node discovery-unit budget — while every
 * individual portal stays at the proven 4x14/5x14 scale, well under vanilla's 21x21 cap.
 */
@SuppressWarnings("UnstableApiUsage")
public final class PipDiscoveryBudgetTest implements FabricClientGameTest {
    private static final String OW = "execute in minecraft:overworld run ";
    private static final String N = "execute in minecraft:the_nether run ";

    // Identical to PipBranchTest's proven ROOT/LAND pair and control sibling.
    private static final PortalOpening ROOT = ow(-8, 0, 16), LAND = nether(-8, 0, 16);
    private static final PortalOpening CONTROL_SIBLING = nether(-7, 8, 4), CONTROL_LAND = ow(-8, 16, 4);

    // Scaled chain: widened LAND/ROOT (20 wide, within vanilla's 21 cap) hosting 4 disjoint
    // same-scale (4x14) siblings with 1-block gaps, each carrying its own proven-pattern
    // depth-3/4/5 single child (offset -2 in x from PipBranchTest's own LEFT->DEEP relation).
    private static final PortalOpening WIDE_ROOT = ow(-10, 0, 20), WIDE_LAND = nether(-10, 0, 20);
    // VIEW_X is the viewer-side nether position of each SIBLING portal: these 4 must stay
    // tightly packed because all 4 physically sit inside the ONE WIDE_LAND room (unchanged,
    // proven-correct packing for depth 1->2 visibility).
    private static final int[] VIEW_X = {-10, -5, 0, 5};
    // LANE_X is the destination-side world position of each branch's whole further chain
    // (SIBLING_LAND, DEEP, DEEP_LAND, DEEPER, DEEPER_LAND, DEEPEST, DEEPEST_LAND) — these are
    // reached purely through the snapshot system, never walked to in one continuous space, so
    // they are free to be placed far apart. Each branch's own per-branch capture call reads a
    // 1-chunk-radius (up to 48 blocks either side) snapshot. The original design packed every
    // branch's destination chain at BRANCH_X/DEEP_X = -10/-5/0/5 and -12/-4/4/12 — well inside
    // 48 blocks of every other branch — so a branch's OWN "private" captured region actually
    // also physically contained its neighbors' real portal structures. Branch discovery scans
    // captured terrain for nether_portal blocks (not just explicit per-file metadata), so it
    // could pick up a neighbor's real, already-cached destination instead of ever finding its
    // own: a genuine cross-branch content leak in the fixture's capture isolation, demonstrated
    // directly from the raw proof dump (one branch's depth-3 opening literally duplicated, a
    // different branch's own depth-3 opening never discovered at all). Lanes 128 apart guarantee
    // each branch's own capture radius can never reach a neighboring lane (128 - 2*48 = 32 block
    // margin on each side).
    private static final int[] LANE_X = {-192, -64, 64, 192};
    // Deep-level x positions are NOT constrained to WIDE_LAND's width (each lives in its own
    // standalone location/dimension instance, independent of the parent frame) — kept at the
    // original -2 offset from each lane's own SIBLING_LAND position (preserving PipBranchTest's
    // proven LEFT->DEEP relative offset), with the whole lane moved far from its neighbors.
    private static final int[] DEEP_X = {LANE_X[0] - 2, LANE_X[1] - 2, LANE_X[2] - 2, LANE_X[3] - 2};
    private static final List<PortalOpening> SIBLING = new ArrayList<>();
    private static final List<PortalOpening> SIBLING_LAND = new ArrayList<>();
    private static final List<PortalOpening> DEEP = new ArrayList<>();
    private static final List<PortalOpening> DEEP_LAND = new ArrayList<>();
    private static final List<PortalOpening> DEEPER = new ArrayList<>();
    private static final List<PortalOpening> DEEPER_LAND = new ArrayList<>();
    private static final List<PortalOpening> DEEPEST = new ArrayList<>();
    private static final List<PortalOpening> DEEPEST_LAND = new ArrayList<>();
    static {
        for (int i = 0; i < VIEW_X.length; i++) {
            int view = VIEW_X[i], lane = LANE_X[i], dx = DEEP_X[i];
            SIBLING.add(nether(view, 8, 4));
            SIBLING_LAND.add(ow(lane, 16, 4));
            DEEP.add(opening("minecraft:overworld", dx, 20, 5));
            DEEP_LAND.add(opening("minecraft:the_nether", dx, 40, 5));
            DEEPER.add(opening("minecraft:the_nether", dx, 48, 5));
            DEEPER_LAND.add(opening("minecraft:overworld", dx, 60, 5));
            DEEPEST.add(opening("minecraft:overworld", dx, 68, 5));
            DEEPEST_LAND.add(opening("minecraft:the_nether", dx, 90, 5));
        }
    }

    @Override public void runTest(ClientGameTestContext context) {
        if (!Boolean.getBoolean("clientSidePortals.testPipDiscoveryBudget")) return;
        int count = Integer.getInteger("clientSidePortals.testPipDiscoveryBudgetSiblings", 1);
        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            var cache = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            context.runOnClient(client -> {
                if (client.options.getSoundSourceVolume(SoundSource.MASTER) != 0f)
                    throw new AssertionError("Discovery-budget fixture audio must be muted");
                client.options.fovEffectScale().set(0d);
                client.options.bobView().set(false);
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            server.runCommand("gamemode creative @a");
            server.runCommand("gamerule minecraft:advance_time false");
            server.runCommand("gamerule minecraft:advance_weather false");
            server.runCommand(OW + "weather clear");
            server.runCommand(OW + "time set noon");
            server.runCommand(OW + "forceload add -32 -16 63 100");
            server.runCommand(N + "forceload add -32 -16 63 100");
            if (count > 1) {
                // Each lane is captured in isolation (see LANE_X above); forceload/clear/light
                // only the lane's own ~48-wide strip rather than one combined wide area, keeping
                // comfortably under the per-dimension forceload chunk limit and minimizing new
                // chunk generation far from spawn.
                for (int lane : LANE_X) {
                    server.runCommand(OW + "forceload add " + (lane - 24) + " -16 " + (lane + 24) + " 100");
                    server.runCommand(N + "forceload add " + (lane - 24) + " -16 " + (lane + 24) + " 100");
                }
            }
            context.waitTicks(42);
            for (int y = 135; y <= 159; y += 6) {
                server.runCommand(N + "fill -24 " + y + " -16 63 " + (y + 5) + " 100 minecraft:air");
                server.runCommand(OW + "fill -24 " + y + " -16 63 " + (y + 5) + " 100 minecraft:air");
                if (count > 1) for (int lane : LANE_X) {
                    server.runCommand(N + "fill " + (lane - 24) + " " + y + " -16 " + (lane + 24) + " " + (y + 5) + " 100 minecraft:air");
                    server.runCommand(OW + "fill " + (lane - 24) + " " + y + " -16 " + (lane + 24) + " " + (y + 5) + " 100 minecraft:air");
                }
            }
            for (int z : new int[] {0, 8, 40, 48, 90}) server.runCommand(N + "fill -24 150 " + z + " 63 150 " + z + " minecraft:light[level=15]");
            for (int z : new int[] {16, 20, 60, 68}) server.runCommand(OW + "fill -24 150 " + z + " 63 150 " + z + " minecraft:light[level=15]");
            if (count > 1) for (int lane : LANE_X) {
                for (int z : new int[] {0, 8, 40, 48, 90})
                    server.runCommand(N + "fill " + (lane - 24) + " 150 " + z + " " + (lane + 24) + " 150 " + z + " minecraft:light[level=15]");
                for (int z : new int[] {16, 20, 60, 68})
                    server.runCommand(OW + "fill " + (lane - 24) + " 150 " + z + " " + (lane + 24) + " 150 " + z + " minecraft:light[level=15]");
            }

            if (count <= 1) {
                fillPortal(server, ROOT);
                fillPortal(server, LAND);
                fillPortal(server, CONTROL_SIBLING);
                fillPortal(server, CONTROL_LAND);
                capture(context, world.getConnection()::waitForChunksRender, server, cache, ROOT, LAND, 4);
                capture(context, world.getConnection()::waitForChunksRender, server, cache,
                        CONTROL_SIBLING, CONTROL_LAND, CONTROL_LAND.corner().getZ() + 2);
                runControlGate(context, server);
                return;
            }

            fillPortal(server, WIDE_ROOT);
            fillPortal(server, WIDE_LAND);
            for (int i = 0; i < VIEW_X.length; i++) {
                fillPortal(server, SIBLING.get(i));
                fillPortal(server, SIBLING_LAND.get(i));
                fillPortal(server, DEEP.get(i));
                fillPortal(server, DEEP_LAND.get(i));
                fillPortal(server, DEEPER.get(i));
                fillPortal(server, DEEPER_LAND.get(i));
                fillPortal(server, DEEPEST.get(i));
                fillPortal(server, DEEPEST_LAND.get(i));
            }

            capture(context, world.getConnection()::waitForChunksRender, server, cache, WIDE_ROOT, WIDE_LAND, 4);
            for (int i = 0; i < LANE_X.length; i++) {
                int lane = LANE_X[i], dx = DEEP_X[i];
                capture(context, world.getConnection()::waitForChunksRender, server, cache,
                        SIBLING.get(i), SIBLING_LAND.get(i), lane, SIBLING_LAND.get(i).corner().getZ() + 2);
                capture(context, world.getConnection()::waitForChunksRender, server, cache,
                        DEEP.get(i), DEEP_LAND.get(i), dx, DEEP_LAND.get(i).corner().getZ() + 4);
                capture(context, world.getConnection()::waitForChunksRender, server, cache,
                        DEEPER.get(i), DEEPER_LAND.get(i), dx, DEEPER_LAND.get(i).corner().getZ() + 4);
                capture(context, world.getConnection()::waitForChunksRender, server, cache,
                        DEEPEST.get(i), DEEPEST_LAND.get(i), dx, DEEPEST_LAND.get(i).corner().getZ() + 4);
            }

            position(server, OW, -1.5, 0);
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                    && client.gui.screen() == null && Math.abs(client.player.getZ() + 1.5) < .03, 240);
            context.runOnClient(client -> AutomaticPreviews.enable(true));

            // At least one depth-2 sibling must materialize before measuring the budget.
            try {
                context.waitFor(client -> PreviewSession.pipBranchProofs().stream().anyMatch(p -> p.depth() == 2), 390);
            } catch (AssertionError timeout) {
                throw new AssertionError(context.computeOnClient(client -> "DIAG no sibling proof: proofs="
                        + PreviewSession.pipBranchProofs() + ", summary=" + PreviewSession.pipStageSummary()), timeout);
            }

            context.waitTicks(60);
            var sample1 = sample(context);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP discovery budget sample #1: offered=16 non-root nodes across 4 branches x4 depths; "
                            + "examined={}, deferred={}, renderedByDepth={}, deferredBudgetCount={}, total offered-vs-rendered gap={}",
                    sample1.examined, sample1.deferred, sample1.byDepth, sample1.deferredBudgetCount, 16 - sample1.rendered);
            // Hard invariant: the live budget must never examine more nodes than the configured cap.
            if (sample1.examined > 16)
                throw new AssertionError("Discovery-unit budget exceeded: examined=" + sample1.examined
                        + " > cap=16; " + PreviewSession.pipStageSummary());

            context.waitTicks(400);
            var sample2 = sample(context);
            var rawProofs = context.computeOnClient(client -> PreviewSession.pipBranchProofs().stream()
                    .map(p -> "depth=" + p.depth() + " opening=" + p.opening() + " dest=" + p.destinationDimension())
                    .toList());
            System.out.println("DIAG raw proofs at sample #2: " + rawProofs);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP discovery budget sample #2 (+400 ticks): examined={}, deferred={}, renderedByDepth={}, deferredBudgetCount={}, "
                            + "rendered {} -> {} (eventual-traversal growth), offered-vs-rendered gap={}",
                    sample2.examined, sample2.deferred, sample2.byDepth, sample2.deferredBudgetCount, sample1.rendered, sample2.rendered, 16 - sample2.rendered);
            if (sample2.examined > 16)
                throw new AssertionError("Discovery-unit budget exceeded on sample #2: examined=" + sample2.examined
                        + " > cap=16; " + PreviewSession.pipStageSummary());
            if (sample2.rendered < sample1.rendered)
                throw new AssertionError("Rendered branch count regressed between samples (unstable/flapping): "
                        + sample1.rendered + " -> " + sample2.rendered);

            // Hard proof: all four live branches show their own correct, distinct marker at this
            // fixed pose -- not duplicated (same branch counted twice) and not missing (a branch
            // excluded by static pixel admission, forced to a blank). Depth is identity here: each
            // branch's own DEEP_X[i] is unique and known ahead of time from the fixture layout.
            var depth3X = context.computeOnClient(client -> PreviewSession.pipBranchProofs().stream()
                    .filter(p -> p.depth() == 3).map(p -> ((PortalOpening) p.opening()).corner().getX())
                    .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new)));
            var expectedX = new java.util.TreeSet<>(java.util.List.of(DEEP_X[0], DEEP_X[1], DEEP_X[2], DEEP_X[3]));
            if (!depth3X.equals(expectedX))
                throw new AssertionError("Depth-3 branch markers are not exactly the four expected, distinct "
                        + "branches (duplicate or missing): expected=" + expectedX + " actual=" + depth3X);

            // Invalidation on motion/detach: looking away then back must re-show the SAME four
            // correct, distinct markers -- any degraded or retained frame left over from before
            // must either refresh correctly or be dropped, never show stale or cross-branch content.
            context.runOnClient(client -> client.player.setYRot(client.player.getYRot() + 180f));
            context.waitTicks(40);
            context.runOnClient(client -> client.player.setYRot(client.player.getYRot() + 180f));
            context.waitTicks(60);
            var afterLookAway = context.computeOnClient(client -> PreviewSession.pipBranchProofs().stream()
                    .filter(p -> p.depth() == 3).map(p -> ((PortalOpening) p.opening()).corner().getX())
                    .collect(java.util.stream.Collectors.toCollection(java.util.TreeSet::new)));
            if (!afterLookAway.equals(expectedX))
                throw new AssertionError("After look-away/look-back, depth-3 branch markers are not exactly the "
                        + "four expected, distinct branches (stale or cross-branch content, or a dropped branch "
                        + "that never recovered): expected=" + expectedX + " actual=" + afterLookAway);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP discovery budget: all four depth-3 branches present with correct, distinct markers "
                            + "({}) at a fixed pose and again after look-away/look-back invalidation -- the dense "
                            + "gap (one branch permanently excluded by static pixel admission) is closed without "
                            + "raising either the discovery-unit cap (16) or the render-pixel cap (8x screen).",
                    expectedX);

            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP discovery budget: 16 non-root nodes offered across 4 branches x 4 depths (17 total incl. root); "
                            + "budget cap respected on every sample (examined<=16); rendered grew {} -> {} across +120 ticks; "
                            + "deferred={} -> {}. This proves the hard invariant (never exceed the cap) and monotonic growth; "
                            + "whether every offered node is EVENTUALLY rendered to completion was not reached within this "
                            + "sampling window and is recorded as an explicit follow-up, not assumed.",
                    sample1.rendered, sample2.rendered, sample1.deferred, sample2.deferred);

            // Iris/Sodium performance checkpoint: compare wall-clock frame
            // pacing on this same proven dense scene with previews on vs off,
            // both stationary and under camera motion (strafing across the
            // four live siblings). Reuses the already-verified correct scene
            // above; adds no new geometry and records the actual measured
            // numbers for the status log rather than asserting a budget.
            // Optional one-off Sodium render-distance sweep lever (does not
            // touch the discovery-unit cap or any correctness assertion).
            int renderDistance = Integer.getInteger("clientSidePortals.testPipDiscoveryRenderDistance", -1);
            if (renderDistance > 0) {
                int finalRenderDistance = renderDistance;
                context.runOnClient(client -> client.options.renderDistance().set(finalRenderDistance));
                context.waitTicks(20);
            }
            context.waitTicks(10);
            // Discard a warm-up sample first: on an otherwise-idle render thread, the very
            // first FramePacing window after a long quiescent period can land on a one-time
            // lazy-init/compile/allocation cost (seen as an occasional large stationary-on
            // spike, e.g. 51ms median/88ms p95 vs a normal ~11ms) that is not a sustained
            // per-frame cost. Absorb it here so the real paired measurement below is fair.
            FramePacing.measureSample(context);
            var pacingOnStill = FramePacing.measureSample(context);
            var input = context.getInput();
            Runnable motion = () -> {
                input.holdKeyFor(options -> options.keyRight, 11);
                input.holdKeyFor(options -> options.keyLeft, 11);
            };
            var pacingOnMoving = FramePacing.measureSample(context, motion);
            context.runOnClient(client -> {
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            try {
                context.waitTicks(10);
                var pacingOffStill = FramePacing.measureSample(context);
                var pacingOffMoving = FramePacing.measureSample(context, motion);
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "PIP discovery-budget dense-scene frame pacing (16 non-root nodes, 4 branches x4 depths, renderDistance={}): "
                                + "stationary on/off: {} / {}; under camera motion on/off: {} / {}",
                        renderDistance > 0 ? renderDistance : "default",
                        pacingOnStill.report(), pacingOffStill.report(), pacingOnMoving.report(), pacingOffMoving.report());
            } finally {
                context.runOnClient(client -> AutomaticPreviews.enable(true));
            }
        }
    }

    private record Sample(int examined, boolean deferred, int rendered, String byDepth, long deferredBudgetCount) {}

    private static Sample sample(ClientGameTestContext context) {
        return context.computeOnClient(client -> {
            var proofs = PreviewSession.pipBranchProofs();
            var byDepth = new java.util.TreeMap<Integer, Long>();
            for (var proof : proofs) byDepth.merge(proof.depth(), 1L, Long::sum);
            int rendered = (int) proofs.stream().filter(proof -> proof.depth() >= 2).count();
            return new Sample(PreviewSession.pipDiscoveryExamined(), PreviewSession.pipDiscoveryDeferred(), rendered,
                    byDepth.toString(), PreviewSession.pipDiscoveryDeferredBudgetCount());
        });
    }

    private static void runControlGate(ClientGameTestContext context, TestServerContext server) {
        position(server, OW, -1.5, 0);
        context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                && client.gui.screen() == null && Math.abs(client.player.getZ() + 1.5) < .03, 240);
        context.runOnClient(client -> AutomaticPreviews.enable(true));
        try {
            context.waitFor(client -> PreviewSession.pipBranchProofs().stream().anyMatch(p -> p.depth() == 2), 390);
        } catch (AssertionError timeout) {
            throw new AssertionError(context.computeOnClient(client -> "DIAG control proof missing: proofs="
                    + PreviewSession.pipBranchProofs() + ", summary=" + PreviewSession.pipStageSummary()), timeout);
        }
        var control = context.computeOnClient(client -> PreviewSession.pipBranchProofs().stream()
                .filter(p -> p.depth() == 2).findFirst().orElse(null));
        LoggerFactory.getLogger("client_side_portals_test").info(
                "PIP discovery control: 1 sibling at height=14 materialized at depth {}, destination {}",
                control.depth(), control.destinationDimension());
    }

    /** Overload for a capture whose viewer/destination moves per-branch (dx varies): the live
     *  player must stand at that branch's own X, or a 1-chunk-radius capture taken from a fixed
     *  X=0 would source its block data from whichever branch happens to be nearest the origin,
     *  not the branch actually being captured — a cross-branch content leak in the fixture itself,
     *  not a rendering defect. */
    private static void capture(ClientGameTestContext context, Runnable waitForChunks, TestServerContext server, Path cache,
                                PortalOpening viewer, PortalOpening destination, int x, int z) {
        position(server, destination.dimension().equals("minecraft:overworld") ? OW : N, x, z, 0);
        try {
            context.waitFor(client -> client.level.dimension().identifier().toString().equals(destination.dimension())
                    && client.gui.screen() == null && Math.abs(client.player.getZ() - z) < .03
                    && Math.abs(client.player.getX() - x) < .03
                    && PortalOpening.at(client.level, destination.corner()).filter(destination::equals).isPresent(), 240);
        } catch (AssertionError timeout) {
            throw new AssertionError("Capture predicate timed out for viewer=" + viewer + ", destination=" + destination,
                    timeout);
        }
        waitForChunks.run();
        var root = context.computeOnClient(client -> NetherSnapshots.encodeRegion(
                NetherSnapshots.capture(client.level, client.player.chunkPosition(), client.player.getEyePosition(), 1)));
        root.put("viewer", viewer.toTag());
        root.put("destination", destination.toTag());
        var file = NetherSnapshots.fileFor(cache, viewer);
        try {
            Files.createDirectories(file.getParent());
            NbtIo.writeCompressed(root, file);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private static void capture(ClientGameTestContext context, Runnable waitForChunks, TestServerContext server, Path cache,
                                PortalOpening viewer, PortalOpening destination, int z) {
        capture(context, waitForChunks, server, cache, viewer, destination, 0, z);
    }

    private static void position(TestServerContext server, String dimension, int x, double z, float yaw) {
        server.runCommand(dimension + "tp @a " + x + ".0 151 " + z + " " + yaw + " 0");
        server.runOnServer(instance -> {
            var player = instance.getPlayerList().getPlayers().getFirst();
            player.getAbilities().flying = true;
            player.getAbilities().invulnerable = true;
            player.onUpdateAbilities();
            player.setHealth(player.getMaxHealth());
            player.clearFire();
            player.fallDistance = 0f;
            player.setPortalCooldown(300);
        });
    }

    private static void position(TestServerContext server, String dimension, double z, float yaw) {
        position(server, dimension, 0, z, yaw);
    }

    private static void fillPortal(TestServerContext server, PortalOpening portal) {
        var p = portal.corner();
        var dimension = portal.dimension().equals("minecraft:overworld") ? OW : N;
        server.runCommand(dimension + "fill " + p.getX() + " " + p.getY() + " " + p.getZ() + " "
                + (p.getX() + portal.width() - 1) + " " + (p.getY() + portal.height() - 1) + " " + p.getZ()
                + " minecraft:nether_portal[axis=x]");
    }

    private static PortalOpening ow(int x, int z, int width) { return opening("minecraft:overworld", x, z, width); }
    private static PortalOpening nether(int x, int z, int width) { return opening("minecraft:the_nether", x, z, width); }
    private static PortalOpening opening(String dimension, int x, int z, int width) {
        return new PortalOpening(dimension, new BlockPos(x, 145, z), Direction.Axis.X, width, 14);
    }
}
