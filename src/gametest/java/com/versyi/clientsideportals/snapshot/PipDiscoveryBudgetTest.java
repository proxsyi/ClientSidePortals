package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.pip.PortalPixelPolicy;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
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
 * <p>Step 1 (control): one alternating Nether/Overworld chain using the exact branch-2
 * geometry that produced a visible depth-five leaf in Step 2. With no sibling competition,
 * prove that route publishes every level through depth 5 under the unchanged PIP caps.
 *
 * <p>Step 2 (scaled, gated by {@code clientSidePortals.testPipDiscoveryBudgetSiblings} > 1):
 * a vanilla-valid MULTI-DEPTH fixture (not a single wide row, which PipBranchTest-scale
 * siblings can't pack past ~5 per 21-wide vanilla frame). PipBranchTest already proves a
 * depth-3 child (its DEEP sibling) materializes, and PipLoopTest proves the recursive graph
 * walks to depth 8 via a repeated aperture — depth itself is not the limiting factor. This
 * fixture reuses that proven single-child-per-branch chain across 4 disjoint depth-2
 * siblings, each carrying its own depth-3/4/5 child (1 child per branch per level, exactly
 * like PipBranchTest's DEEP), placing 16 non-root portal targets in the intended topology.
 * Do not equate that placement count with actual graph candidates: the settled trace currently
 * reports 13 graph nodes. Two intended depth-4 openings have zero ancestor coverage; the two visible
 * depth-five targets have resident scene layers, and the settled admission trace distinguishes a
 * real-extent pixel-budget rejection from a parent that was not admitted. The fixture checks bounded
 * discovery, fairness, branch identity, and this explicit Option 1 omission; it does not claim every
 * placed target is discovered or every missing proof is caused by the pixel budget. Every individual
 * portal stays at the proven 4x14/5x14 scale, under vanilla's 21x21 cap.
 */
@SuppressWarnings("UnstableApiUsage")
public final class PipDiscoveryBudgetTest implements FabricClientGameTest {
    private static final String OW = "execute in minecraft:overworld run ";
    private static final String N = "execute in minecraft:the_nether run ";

    // Lane 2 (x=64, deep x=62) is the branch whose depth-five leaf had visible coverage.
    private static final int CONTROL_BRANCH_INDEX = 2;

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
            var cache = PortalCacheTestSupport.cacheDirectory(context);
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
            } else {
                int lane = LANE_X[CONTROL_BRANCH_INDEX];
                server.runCommand(OW + "forceload add " + (lane - 24) + " -16 " + (lane + 24) + " 100");
                server.runCommand(N + "forceload add " + (lane - 24) + " -16 " + (lane + 24) + " 100");
            }
            context.waitTicks(42);
            var clearSentinels = new ArrayList<FillSentinel>();
            setFillSentinel(server, clearSentinels, Level.OVERWORLD, "minecraft:overworld", 0, 150, -16);
            setFillSentinel(server, clearSentinels, Level.NETHER, "minecraft:the_nether", 0, 150, -16);
            if (count > 1) for (int lane : LANE_X) {
                setFillSentinel(server, clearSentinels, Level.OVERWORLD, "minecraft:overworld", lane + 24, 150, -16);
                setFillSentinel(server, clearSentinels, Level.NETHER, "minecraft:the_nether", lane + 24, 150, -16);
            } else {
                int lane = LANE_X[CONTROL_BRANCH_INDEX];
                setFillSentinel(server, clearSentinels, Level.OVERWORLD, "minecraft:overworld", lane + 24, 150, -16);
                setFillSentinel(server, clearSentinels, Level.NETHER, "minecraft:the_nether", lane + 24, 150, -16);
            }
            for (int y = 135; y <= 159; y += 6) {
                clearFixtureVolume(server, N, -24, y, -16, 63, y + 5, 100);
                clearFixtureVolume(server, OW, -24, y, -16, 63, y + 5, 100);
                if (count > 1) for (int lane : LANE_X) {
                    clearFixtureVolume(server, N, lane - 24, y, -16, lane + 24, y + 5, 100);
                    clearFixtureVolume(server, OW, lane - 24, y, -16, lane + 24, y + 5, 100);
                } else {
                    int lane = LANE_X[CONTROL_BRANCH_INDEX];
                    clearFixtureVolume(server, N, lane - 24, y, -16, lane + 24, y + 5, 100);
                    clearFixtureVolume(server, OW, lane - 24, y, -16, lane + 24, y + 5, 100);
                }
            }
            context.waitTicks(1);
            for (var sentinel : clearSentinels) {
                boolean cleared = server.computeOnServer(instance -> instance.getLevel(sentinel.dimension())
                        .getBlockState(sentinel.position()).isAir());
                if (!cleared)
                    throw new AssertionError("PIP discovery fixture did not clear its sentinel block: " + sentinel);
            }
            for (int z : new int[] {0, 8, 40, 48, 90}) server.runCommand(N + "fill -24 150 " + z + " 63 150 " + z + " minecraft:light[level=15]");
            for (int z : new int[] {16, 20, 60, 68}) server.runCommand(OW + "fill -24 150 " + z + " 63 150 " + z + " minecraft:light[level=15]");
            if (count > 1) for (int lane : LANE_X) {
                for (int z : new int[] {0, 8, 40, 48, 90})
                    server.runCommand(N + "fill " + (lane - 24) + " 150 " + z + " " + (lane + 24) + " 150 " + z + " minecraft:light[level=15]");
                for (int z : new int[] {16, 20, 60, 68})
                    server.runCommand(OW + "fill " + (lane - 24) + " 150 " + z + " " + (lane + 24) + " 150 " + z + " minecraft:light[level=15]");
            } else {
                int lane = LANE_X[CONTROL_BRANCH_INDEX];
                for (int z : new int[] {0, 8, 40, 48, 90})
                    server.runCommand(N + "fill " + (lane - 24) + " 150 " + z + " " + (lane + 24) + " 150 " + z + " minecraft:light[level=15]");
                for (int z : new int[] {16, 20, 60, 68})
                    server.runCommand(OW + "fill " + (lane - 24) + " 150 " + z + " " + (lane + 24) + " 150 " + z + " minecraft:light[level=15]");
            }

            if (count <= 1) {
                int i = CONTROL_BRANCH_INDEX, lane = LANE_X[i], dx = DEEP_X[i];
                fillPortal(server, WIDE_ROOT);
                fillPortal(server, WIDE_LAND);
                for (var aperture : List.of(SIBLING.get(i), SIBLING_LAND.get(i), DEEP.get(i), DEEP_LAND.get(i),
                        DEEPER.get(i), DEEPER_LAND.get(i), DEEPEST.get(i), DEEPEST_LAND.get(i)))
                    fillPortal(server, aperture);
                server.runCommand(N + "fill " + dx + " 145 98 " + (dx + 4) + " 158 98 minecraft:lime_concrete");
                capture(context, world.getConnection()::waitForChunksRender, server, cache, WIDE_ROOT, WIDE_LAND, 4);
                capture(context, world.getConnection()::waitForChunksRender, server, cache,
                        SIBLING.get(i), SIBLING_LAND.get(i), lane, SIBLING_LAND.get(i).corner().getZ() + 2);
                capture(context, world.getConnection()::waitForChunksRender, server, cache,
                        DEEP.get(i), DEEP_LAND.get(i), dx, DEEP_LAND.get(i).corner().getZ() + 4);
                capture(context, world.getConnection()::waitForChunksRender, server, cache,
                        DEEPER.get(i), DEEPER_LAND.get(i), dx, DEEPER_LAND.get(i).corner().getZ() + 4);
                capture(context, world.getConnection()::waitForChunksRender, server, cache,
                        DEEPEST.get(i), DEEPEST_LAND.get(i), dx, DEEPEST_LAND.get(i).corner().getZ() + 4);
                runControlGate(context, server, List.of(SIBLING.get(i), DEEP.get(i), DEEPER.get(i), DEEPEST.get(i)));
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
            // Match PipBranchTest's proven same-height marker four blocks ahead of the
            // capture pose. Portal blocks and light blocks alone produce empty render layers,
            // so they cannot establish whether a depth-five offer is deferred by a budget.
            for (int dx : DEEP_X)
                server.runCommand(N + "fill " + dx + " 145 98 " + (dx + 4) + " 158 98 minecraft:lime_concrete");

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
            var admissionTrace1 = admissionTrace(context, "sample #1");
            System.out.println("PIP admission trace sample #1: " + admissionTrace1);
            var sample1 = sample(context);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP discovery budget sample #1: examined={}, discoveryDeferred={}, renderedProofs={}, renderedByDepth={}, discoveryDeferredBudgetCount={}",
                    sample1.examined, sample1.discoveryDeferred, sample1.rendered, sample1.byDepth, sample1.discoveryDeferredBudgetCount);
            // Hard invariant: the live budget must never examine more nodes than the configured cap.
            if (sample1.examined > 16)
                throw new AssertionError("Discovery-unit budget exceeded: examined=" + sample1.examined
                        + " > cap=16; " + PreviewSession.pipStageSummary());

            context.waitTicks(400);
            String admissionTrace2 = admissionTrace(context, "sample #2 (+400 ticks)");
            System.out.println("PIP admission trace sample #2: " + admissionTrace2);
            int depthFourWinner1 = admittedDepthFourX(admissionTrace1);
            int depthFourWinner2 = admittedDepthFourX(admissionTrace2);
            var eligibleDepthFourX = java.util.Set.of(DEEP_X[1], DEEP_X[2]);
            if (!eligibleDepthFourX.contains(depthFourWinner1) || !eligibleDepthFourX.contains(depthFourWinner2))
                throw new AssertionError("Unexpected depth-four real-extent admission: "
                        + depthFourWinner1 + " -> " + depthFourWinner2 + "; expected contenders "
                        + eligibleDepthFourX + "; traces=" + admissionTrace1 + "\n" + admissionTrace2);
            // The cursor advances per render pass, not per GameTest tick. A 400-tick interval can
            // land on the same parity, so the bounded phase probes below seek the other phase and
            // verify the live real-extent admission actually alternates equal-demand winners.
            int depthFourCursor1 = depthFourAdmissionCursor(admissionTrace1);
            int depthFourCursor2 = depthFourAdmissionCursor(admissionTrace2);
            if (depthFourCursor2 <= depthFourCursor1)
                throw new AssertionError("Live depth-four real-extent cursor did not advance: "
                        + depthFourCursor1 + " -> " + depthFourCursor2 + "; traces="
                        + admissionTrace1 + "\n" + admissionTrace2);
            // The initial sample can precede the tied contenders' materialization, so its winner
            // is not a valid fairness baseline. Compare phase probes against the settled +400-tick
            // sample, where both equal-demand contenders are in the live admission order.
            depthFourCursor1 = depthFourCursor2;
            depthFourWinner1 = depthFourWinner2;
            // A fixed GameTest-tick interval can alias to the same parity because the cursor
            // advances per render pass. Seek the opposite phase explicitly before judging rotation.
            for (int phaseProbe = 0; phaseProbe < 16
                    && Math.floorMod(depthFourCursor2, 2) == Math.floorMod(depthFourCursor1, 2); phaseProbe++) {
                context.waitTicks(1);
                admissionTrace2 = admissionTrace(context, "sample #2 phase probe " + phaseProbe);
                depthFourCursor2 = depthFourAdmissionCursor(admissionTrace2);
                depthFourWinner2 = admittedDepthFourX(admissionTrace2);
            }
            if (Math.floorMod(depthFourCursor2, 2) == Math.floorMod(depthFourCursor1, 2))
                throw new AssertionError("Live depth-four cursor did not reach the opposite fairness phase: "
                        + depthFourCursor1 + " -> " + depthFourCursor2);
            if (!eligibleDepthFourX.contains(depthFourWinner2))
                throw new AssertionError("Unexpected depth-four real-extent admission at opposite phase: "
                        + depthFourWinner2 + "; expected contenders " + eligibleDepthFourX);
            if (depthFourWinner1 == depthFourWinner2)
                throw new AssertionError("Opposite depth-four fairness phases kept the same winner: cursor "
                        + depthFourCursor1 + " -> " + depthFourCursor2 + ", x=" + depthFourWinner1);
            // Admission-trace rotation alone does not prove that each contender reaches a published
            // render proof. Observe the live proofs over bounded ticks and require both real branches.
            var renderedDepthFourX = new java.util.TreeSet<Integer>();
            for (int tick = 0; tick < 160 && !renderedDepthFourX.containsAll(eligibleDepthFourX); tick++) {
                context.waitTicks(1);
                renderedDepthFourX.addAll(context.computeOnClient(client -> PreviewSession.pipBranchProofs().stream()
                        .filter(proof -> proof.depth() == 4)
                        .map(proof -> ((PortalOpening) proof.opening()).corner().getX())
                        .collect(java.util.stream.Collectors.toSet())));
            }
            if (!renderedDepthFourX.containsAll(eligibleDepthFourX))
                throw new AssertionError("Equal-demand depth-four contenders rotated in admission but did not both "
                        + "reach published render proofs within 160 ticks: expected=" + eligibleDepthFourX
                        + " observed=" + renderedDepthFourX);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP equal-demand depth-four contenders reached published render proofs within 160 ticks: {}",
                    renderedDepthFourX);
            var sample2 = sample(context);
            var rawProofs = context.computeOnClient(client -> PreviewSession.pipBranchProofs().stream()
                    .map(p -> "depth=" + p.depth() + " opening=" + p.opening() + " dest=" + p.destinationDimension())
                    .toList());
            System.out.println("DIAG raw proofs at sample #2: " + rawProofs);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP discovery budget sample #2 (+400 ticks): examined={}, discoveryDeferred={}, renderedProofs={}, renderedByDepth={}, discoveryDeferredBudgetCount={}, "
                            + "proofs {} -> {}",
                    sample2.examined, sample2.discoveryDeferred, sample2.rendered, sample2.byDepth,
                    sample2.discoveryDeferredBudgetCount, sample1.rendered, sample2.rendered);
            if (sample2.examined > 16)
                throw new AssertionError("Discovery-unit budget exceeded on sample #2: examined=" + sample2.examined
                        + " > cap=16; " + PreviewSession.pipStageSummary());
            if (sample2.rendered < sample1.rendered)
                throw new AssertionError("Rendered branch count regressed between samples (unstable/flapping): "
                        + sample1.rendered + " -> " + sample2.rendered);

            // Hard proof: all four live branches show their own correct, distinct marker at this
            // fixed pose and after invalidation; this checks branch identity separately from the
            // depth-four contenders below, which compete for the same remaining real-extent budget.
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

            // The fixed discovery-unit and 8x-screen limits remain unchanged. Acceptance here is
            // bounded discovery plus fair depth-four opportunities and correct branch identity—
            // not that every placed target becomes a graph candidate or render proof. The trace
            // records zero-coverage and real-extent admission outcomes separately; do not attribute
            // all missing proofs to the pixel budget.
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP discovery budget: all four depth-3 branches present with correct, distinct markers "
                            + "({}) at a fixed pose and again after look-away/look-back invalidation; depth-4 "
                            + "real-extent cursor advanced {} -> {}; caps remain unchanged (discovery units 16; "
                            + "render pixels 8x screen).",
                    expectedX, depthFourCursor1, depthFourCursor2);

            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP discovery fixture: intended topology has 16 non-root portal positions across 4 branches x 4 depths; "
                            + "this is not the observed candidate count. Examined<=16; depth-4 cursor {} -> {} "
                            + "(first admitted contender x={} -> {}); rendered proofs {} -> {} across +400 ticks; "
                            + "deeper route completion remains unverified; discoveryDeferred={} -> {}.",
                    depthFourCursor1, depthFourCursor2, depthFourWinner1, depthFourWinner2,
                    sample1.rendered, sample2.rendered, sample1.discoveryDeferred, sample2.discoveryDeferred);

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
                        "PIP discovery-budget dense-scene frame pacing (intended 4 branches x4 depth positions, renderDistance={}): "
                                + "stationary on/off: {} / {}; under camera motion on/off: {} / {}",
                        renderDistance > 0 ? renderDistance : "default",
                        pacingOnStill.report(), pacingOffStill.report(), pacingOnMoving.report(), pacingOffMoving.report());
            } finally {
                context.runOnClient(client -> AutomaticPreviews.enable(true));
            }
        }
    }

    private record Sample(int examined, boolean discoveryDeferred, int rendered, String byDepth, long discoveryDeferredBudgetCount) {}

    private record FillSentinel(ResourceKey<Level> dimension, BlockPos position) {}

    private static void clearFixtureVolume(TestServerContext server, String dimension,
            int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        long blocksPerZ = (long) (maxX - minX + 1) * (maxY - minY + 1);
        if (blocksPerZ > 32_768)
            throw new IllegalArgumentException("Fixture fill layer exceeds vanilla command limit: " + blocksPerZ);
        int zSpan = (int) (32_768 / blocksPerZ);
        for (int z = minZ; z <= maxZ; z += zSpan) {
            int endZ = Math.min(maxZ, z + zSpan - 1);
            server.runCommand(dimension + "fill " + minX + " " + minY + " " + z + " "
                    + maxX + " " + maxY + " " + endZ + " minecraft:air");
        }
    }

    private static void setFillSentinel(TestServerContext server, List<FillSentinel> sentinels,
            ResourceKey<Level> dimension, String commandDimension, int x, int y, int z) {
        server.runCommand("execute in " + commandDimension + " run setblock " + x + " " + y + " " + z
                + " minecraft:stone");
        sentinels.add(new FillSentinel(dimension, new BlockPos(x, y, z)));
    }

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

    private static String admissionTrace(ClientGameTestContext context, String label) {
        context.runOnClient(client -> PreviewSession.requestPipDiagnosticSnapshot(label));
        try {
            context.waitFor(client -> PreviewSession.pipDiagnosticSnapshot().startsWith("PIPTRACE " + label + "\n"), 40);
        } catch (AssertionError timeout) {
            throw new AssertionError("PIP diagnostic snapshot was not published: snapshot="
                    + context.computeOnClient(client -> PreviewSession.pipDiagnosticSnapshot())
                    + ", summary=" + context.computeOnClient(client -> PreviewSession.pipStageSummary()), timeout);
        }
        var trace = context.computeOnClient(client -> PreviewSession.pipDiagnosticSnapshot());
        if (trace.length() > 32_768)
            throw new AssertionError("PIP admission trace exceeded its 32 KiB bound: " + trace.length());
        // The base +400-tick trace has a settled branch scene for these geometry assertions.
        // One-tick fairness probes intentionally sample only admission/cursor state; a sibling
        // materialization can be transiently unavailable in an individual probe frame.
        if (label.equals("sample #2 (+400 ticks)")) for (String x : List.of("-194", "190")) {
            String scene = "PortalOpening[dimension=minecraft:overworld, corner=BlockPos{x=" + x + ", y=145, z=20}";
            var lines = trace.lines().toList();
            boolean completeIndex = lines.stream().anyMatch(line -> line.startsWith("index-query=scene:" + scene)
                    && line.endsWith("apertures:2;complete:true"));
            boolean zeroCoverage = lines.stream().anyMatch(line -> line.startsWith("index-opening=scene:" + scene)
                    && line.endsWith("outcome:zero-coverage"));
            boolean zeroCandidates = lines.stream().anyMatch(line -> line.startsWith("candidates=scene:" + scene)
                    && line.endsWith("complete:true;count:0"));
            String expectedProjection = "projection=tiles:1;invalid-quad:0;exit-plane:0;non-finite:0;camera-near:0;"
                    + "camera-left:0;camera-right:0;camera-bottom:0;camera-top:0;camera-far:0;root-near:0;"
                    + "root-left:0;root-right:0;root-bottom:0;root-top:0;ancestor-mask:1;visible:0;fragment-budget:0";
            boolean stageBreakdown = lines.stream().anyMatch(line -> line.startsWith("index-projection=scene:" + scene)
                    && line.contains("nether:minecraft:the_nether@BlockPos{x=" + x + ", y=145, z=48}:x:5x14;"
                    + expectedProjection));
            if (!completeIndex || !zeroCoverage || !zeroCandidates || !stageBreakdown)
                throw new AssertionError("Expected complete indexed aperture to project to zero coverage for branch x="
                        + x + ": completeIndex=" + completeIndex + ", zeroCoverage=" + zeroCoverage
                        + ", zeroCandidates=" + zeroCandidates + ", stageBreakdown=" + stageBreakdown + "; trace=" + trace);
        }
        if (label.equals("sample #2 (+400 ticks)")) for (int x : new int[] {DEEP_X[1], DEEP_X[2]}) {
            String parent = "PortalOpening[dimension=minecraft:the_nether, corner=BlockPos{x=" + x + ", y=145, z=48}";
            String leaf = "opening=PortalOpening[dimension=minecraft:overworld, corner=BlockPos{x="
                    + x + ", y=145, z=68}";
            boolean hasRenderableLeaf = trace.lines().anyMatch(line -> line.startsWith("materialize=scene:" + parent)
                    && line.contains(leaf) && line.matches(".*;layers:[1-9][0-9]*;ready:true"));
            if (!hasRenderableLeaf)
                throw new AssertionError("Settled depth-five leaf lacks selected render layers at x=" + x
                        + "; intended topology must contain visible leaf scene data before budget attribution: " + trace);
        }
        if (label.equals("sample #2 (+400 ticks)")) {
            String rejectedLeaf = trace.lines()
                    .filter(line -> line.startsWith("admission=") && line.contains(";depth:5;decision:RENDER;")
                            && line.contains(";outcome:real-extent-reject-no-retain"))
                    .findFirst().orElseThrow(() -> new AssertionError(
                            "No depth-five real-extent pixel-budget omission in settled trace: " + trace));
            long requested = traceLongField(rejectedLeaf, "requested");
            long remaining = traceLongField(rejectedLeaf, "remaining");
            long degraded = traceLongField(rejectedLeaf, "degraded");
            long minimum = PortalPixelPolicy.Target.MIN_USABLE_PIXELS;
            if (requested <= remaining || remaining >= minimum || degraded >= minimum)
                throw new AssertionError("Depth-five omission is not explained by the unchanged minimum-usable "
                        + "real-extent pixel budget: requested=" + requested + ", remaining=" + remaining
                        + ", degraded=" + degraded + ", minimum=" + minimum + "; admission=" + rejectedLeaf);
            String rejectedLeafId = traceField(rejectedLeaf, "id");
            String rejectedLeafNode = traceGraphNode(trace, rejectedLeafId);
            if (!"5".equals(traceField(rejectedLeafNode, "depth")))
                throw new AssertionError("Real-extent rejection does not map to a depth-five graph node: " + rejectedLeafNode);
            String innerBranchMarker = "opening:PortalOpening[dimension=minecraft:overworld, corner=BlockPos{x=";
            boolean rejectedLeafIsBranchOne = rejectedLeafNode.contains(innerBranchMarker + DEEP_X[1] + ",");
            boolean rejectedLeafIsBranchTwo = rejectedLeafNode.contains(innerBranchMarker + DEEP_X[2] + ",");
            if (rejectedLeafIsBranchOne == rejectedLeafIsBranchTwo)
                throw new AssertionError("Depth-five real-extent rejection is not exactly one of the two visible inner branches: "
                        + rejectedLeafNode + "; admission=" + rejectedLeaf);
            int budgetRejectedLeafX = rejectedLeafIsBranchOne ? DEEP_X[1] : DEEP_X[2];
            String rejectedLeafParent = traceField(rejectedLeafNode, "parent");
            String rejectedLeafParentNode = traceGraphNode(trace, rejectedLeafParent);
            if (!"4".equals(traceField(rejectedLeafParentNode, "depth"))
                    || !rejectedLeafParentNode.contains(
                            "opening:PortalOpening[dimension=minecraft:the_nether, corner=BlockPos{x="
                                    + budgetRejectedLeafX + ","))
                throw new AssertionError("Depth-five rejection's parent edge does not resolve to its matching depth-four branch x="
                        + budgetRejectedLeafX + ": " + rejectedLeafNode + "; parent=" + rejectedLeafParentNode);
            boolean rejectedLeafParentAdmitted = trace.lines().anyMatch(line -> line.startsWith(
                    "admission=id:" + rejectedLeafParent + ";depth:4;decision:RENDER;")
                    && line.contains(";outcome:real-extent-admit;"));
            if (!rejectedLeafParentAdmitted)
                throw new AssertionError("Depth-five real-extent rejection lacks its matching admitted depth-four parent at x="
                        + budgetRejectedLeafX + ": " + trace);
            int parentGatedLeafX = rejectedLeafIsBranchOne ? DEEP_X[2] : DEEP_X[1];
            String parentGatedLeaf = trace.lines()
                    .filter(line -> line.startsWith("graph-node=") && line.contains(";depth:5;")
                            && line.contains(innerBranchMarker + parentGatedLeafX + ","))
                    .findFirst().orElseThrow(() -> new AssertionError(
                            "No depth-five graph candidate for the other visible inner branch x=" + parentGatedLeafX
                                    + ": " + trace));
            String parentGatedId = traceField(parentGatedLeaf, "id");
            String parentGatedParent = traceField(parentGatedLeaf, "parent");
            boolean depthFiveParentOmission = trace.lines().anyMatch(line -> line.startsWith(
                    "admission=id:" + parentGatedId + ";parent:" + parentGatedParent + ";depth:5;decision:RENDER;")
                    && line.contains(";outcome:parent-not-admitted"));
            if (!depthFiveParentOmission)
                throw new AssertionError("Depth-five candidate x=" + parentGatedLeafX
                        + " was not gated by its unadmitted depth-four parent: " + trace);
            String parentGatedParentNode = traceGraphNode(trace, parentGatedParent);
            boolean parentNodeIsExpectedBranch = "4".equals(traceField(parentGatedParentNode, "depth"))
                    && parentGatedParentNode.contains(
                            "opening:PortalOpening[dimension=minecraft:the_nether, corner=BlockPos{x="
                                    + parentGatedLeafX + ",");
            boolean parentRejectedByPixelBudget = parentNodeIsExpectedBranch && trace.lines().anyMatch(line -> line.startsWith(
                    "admission=id:" + parentGatedParent + ";depth:4;decision:RENDER;")
                    && line.contains(";outcome:real-extent-reject-no-retain"));
            if (!parentRejectedByPixelBudget)
                throw new AssertionError("Depth-five branch x=" + parentGatedLeafX
                        + " was not blocked by its matching parent's depth-four real-extent budget rejection: " + trace);
        }
        return trace;
    }

    private static String traceGraphNode(String trace, String id) {
        var matches = trace.lines()
                .filter(line -> line.startsWith("graph-node=") && traceField(line, "id").equals(id))
                .toList();
        if (matches.size() != 1)
            throw new AssertionError("Expected one graph node for id=" + id + ", found " + matches.size() + ": " + matches);
        return matches.get(0);
    }

    private static long traceLongField(String line, String field) {
        return Long.parseLong(traceField(line, field));
    }

    private static String traceField(String line, String field) {
        String prefix = field + ":";
        int start = line.indexOf(prefix);
        if (start < 0) throw new AssertionError("Missing " + field + " in PIP admission: " + line);
        start += prefix.length();
        int end = line.indexOf(';', start);
        if (end < 0) end = line.length();
        return line.substring(start, end);
    }

    private static int admittedDepthFourX(String trace) {
        var admission = trace.lines()
                .filter(line -> line.startsWith("admission=") && line.contains("depth:4;decision:RENDER")
                        && line.contains("outcome:real-extent-admit;child:"))
                .findFirst().orElseThrow(() -> new AssertionError("No depth-four real-extent admission in trace: " + trace));
        int marker = admission.indexOf("corner=BlockPos{x=");
        if (marker < 0) throw new AssertionError("No opening identity in depth-four admission: " + admission);
        int start = marker + "corner=BlockPos{x=".length();
        int end = admission.indexOf(',', start);
        return Integer.parseInt(admission.substring(start, end));
    }

    private static int depthFourAdmissionCursor(String trace) {
        String prefix = "real-extent-cursor:depth:4;value:";
        var line = trace.lines().filter(value -> value.startsWith(prefix)).findFirst()
                .orElseThrow(() -> new AssertionError("No depth-four real-extent cursor in trace: " + trace));
        return Integer.parseInt(line.substring(prefix.length()));
    }

    private static void runControlGate(ClientGameTestContext context, TestServerContext server,
            List<PortalOpening> expected) {
        position(server, OW, -1.5, 0);
        context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                && client.gui.screen() == null && Math.abs(client.player.getZ() + 1.5) < .03, 240);
        context.runOnClient(client -> AutomaticPreviews.enable(true));
        try {
            context.waitFor(client -> PreviewSession.pipBranchProofs().stream()
                    .anyMatch(p -> p.depth() == 5 && expected.get(3).equals(p.opening())), 420);
        } catch (AssertionError timeout) {
            String trace;
            try {
                trace = admissionTrace(context, "single-chain depth-five timeout");
            } catch (AssertionError diagnosticFailure) {
                trace = "diagnostic unavailable: " + diagnosticFailure.getMessage();
            }
            throw new AssertionError(context.computeOnClient(client -> "DIAG depth-five control proof missing: proofs="
                    + PreviewSession.pipBranchProofs() + ", summary=" + PreviewSession.pipStageSummary())
                    + ", trace=" + trace, timeout);
        }
        var path = context.computeOnClient(client -> java.util.stream.IntStream.rangeClosed(2, 5)
                .mapToObj(depth -> PreviewSession.pipBranchProofs().stream()
                        .filter(p -> p.depth() == depth).findFirst().orElse(null)).toList());
        var targets = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (int i = 0; i < path.size(); i++) {
            var proof = path.get(i);
            if (proof == null || !expected.get(i).equals(proof.opening()) || !targets.add(proof.target())
                    || proof.mask().coverage().coveredPixels() < 1)
                throw new AssertionError("Single branch did not publish the exact nonempty depth-2..5 route: "
                        + "expected=" + expected + ", proofs=" + path);
        }
        LoggerFactory.getLogger("client_side_portals_test").info(
                "PIP single-chain control reached depth 5 under unchanged caps: route={}, targets={}x{} -> {}x{} -> {}x{} -> {}x{}",
                expected,
                path.get(0).target().width, path.get(0).target().height,
                path.get(1).target().width, path.get(1).target().height,
                path.get(2).target().width, path.get(2).target().height,
                path.get(3).target().width, path.get(3).target().height);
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
