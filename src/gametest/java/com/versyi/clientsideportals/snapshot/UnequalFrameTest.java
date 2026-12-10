package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.serialization.Codec;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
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
        verifyProjectileIntersections();
        verifyThinNativeFace();
        verifyDestinationCull();
        try (var game = context.worldBuilder().create()) {
            var server = game.getServer();
            game.getConnection().waitForChunksRender();
            verifySeamPixels(context);
            verifyMatchingFrameBridge(context);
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
            server.runCommand("execute in minecraft:the_nether run fill 4 49 7 5 49 7 minecraft:crimson_nylium");
            server.runCommand("execute in minecraft:the_nether run fill 4 50 7 5 50 7 minecraft:crimson_roots");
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
            if ("shadow".equals(System.getProperty("clientSidePortals.irisDiagnostic"))) {
                IrisShadowStockProbe.verify(context, LARGE);
                return;
            }
            verifyOutlineSuppression(context);
            verifyCapturedRoots(folder);
            verifyObservedProjectile(context, server);
            verifyThrownProjectiles(context, server);
            verifyPropsThroughPortal(context, server);
            recordRootsWhileWalking(context, server);
            if (!Boolean.getBoolean("clientSidePortals.testUnequalWarmFixture")
                    || Boolean.getBoolean("clientSidePortals.testUnequalNaturalTurns")) {
                verifyResidentTurn(context, server);
                verifyNativeWalkTurn(context, server);
                if (Boolean.getBoolean("clientSidePortals.testUnequalStalePromotion")) return;
            }
            verifyWarmBeforeTurn(context, server);
            verifyMovingNearFrame(context, server);
            recordMatchedNetherViews(context, server, game.getConnection()::waitForChunksRender);
        }
    }

    private static void recordMatchedNetherViews(ClientGameTestContext context, TestServerContext server,
            Runnable waitForChunks) {
        if (!PortalShowcaseCapture.enabled()) return;
        server.runCommand("tp @a 4.0 82 -6.0 0 -6");
        context.waitFor(client -> PreviewSession.isPreparedFor(client.level, LARGE), 220);
        context.waitTicks(20);
        var pose = new NetherLanding(new Vec3(5.0, 49, 5.7), 0, -6);
        PortalShowcaseCapture.still(context, "nether-matched-detached",
                client -> PreviewMeshProbe.preparedNetherFrame(client, pose));
        server.runCommand("execute in minecraft:the_nether run tp @a 5.0 49 5.7 0 -6");
        context.waitFor(client -> client.level != null && client.level.dimension() == Level.NETHER
                && client.player != null && pose.matches(client.player) && client.gui.screen() == null, 240);
        waitForChunks.run();
        context.waitTicks(40);
        PortalShowcaseCapture.still(context, "nether-matched-live");
    }

    private static void verifyThinNativeFace() {
        for (int side : new int[]{-1, 1}) {
            for (double distance : new double[]{0.2, 0.29, 0.8, 9}) {
                double depth = PreviewSession.maskDepth(distance * side, side) * side;
                if (depth <= 0.125 || depth > 0.13)
                    throw new AssertionError("Composited face does not cover its native film tightly");
            }
            if (PreviewSession.maskDepth(0.1 * side, side) * side >= 0)
                throw new AssertionError("Slab-inside viewer should use the visible opposite face");
        }
        var side = new ApertureTraversal();
        if (side.sample(-0.22, false).entrySide() != -1 || side.sample(0.22, false).entrySide() != 1
                || side.sample(-0.22, true).reveal() <= 0)
            throw new AssertionError("The side tracker conflated circumnavigation and an actual crossing");
        if (PreviewSession.maskFaces(LARGE, Vec3.ZERO, -0.04, -1).size() != 2
                || !PreviewSession.withinOpening(LARGE, new Vec3(7.95, 82, 2.4))
                || PreviewSession.withinOpening(LARGE, new Vec3(8.05, 82, 2.4)))
            throw new AssertionError("Native face pair or horizontal aperture footprint is incorrect");
        var interior = PreviewSession.maskFaces(LARGE, Vec3.ZERO, 0.04, 1);
        if (interior.get(0).getFirst().z() <= LARGE.corner().getZ() + 0.375
                || interior.get(1).getFirst().z() >= LARGE.corner().getZ() + 0.625)
            throw new AssertionError("A film plane was offset away from an inside viewer");
        var volume = new UnreadySections.Box(-1, -1, -1, 10, 10, 10);
        var near = volume.clipExit(new Vector4f(0, 0, 1, -3));
        var far = volume.clipExit(new Vector4f(0, 0, -1, 3));
        if (near == null || near.z0() != 3 || far == null || far.z1() != 3
                || volume.clipExit(new Vector4f(1, 0, 0, -20)) != null)
            throw new AssertionError("Missing-section depth cover was not clipped at the linked exit");
        if (!PreviewSession.keepLiveOutsideTraversal(LARGE, new Vec3(8.2, 82, 2.5), 0, 0)
                || PreviewSession.keepLiveOutsideTraversal(LARGE, new Vec3(4, 82, 2.5), 0, 0)
                || PreviewSession.keepLiveOutsideTraversal(LARGE, new Vec3(8.2, 82, 2.8), 0.3, 0.2f))
            throw new AssertionError("Only an exterior, non-crossing orbit may keep incomplete live coverage");
        verifyInsideSlabNearPlane();
        verifyDiagonalFrameBypass();
        if (!LARGE.contains(LARGE.corner()) || LARGE.contains(LARGE.corner().above(LARGE.height()))
                || LARGE.contains(LARGE.corner().north()) || LARGE.contains(LARGE.corner().west()))
            throw new AssertionError("Portal interior permits an edge, frame, or neighboring depth");
    }

    private static void verifyProjectileIntersections() {
        Vec3 before = new Vec3(4, 84, 1.9);
        Vec3 after = new Vec3(4, 84, 3.1);
        Vec3 hit = PortalProjectiles.intersection(LARGE, before, after);
        Vec3 reverse = PortalProjectiles.intersection(LARGE, after, before);
        if (hit == null || reverse == null || hit.distanceTo(new Vec3(4, 84, 2.5)) > 1e-8
                || reverse.distanceTo(hit) > 1e-8
                || PortalProjectiles.intersection(LARGE, before.add(7, 0, 0), after.add(7, 0, 0)) != null
                || PortalProjectiles.intersection(LARGE, before, before.add(1, 0, 0)) != null)
            throw new AssertionError("Projectile preview admitted an outside/parallel path or missed a valid crossing");
    }

    private static void verifyCapturedRoots(Path folder) {
        var codec = PalettedContainer.codecRW(BlockState.CODEC,
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
        try {
            var decoded = SnapshotRegion.read(NetherSnapshots.fileFor(folder, LARGE), LARGE, codec);
            if (decoded.blockState(new BlockPos(4, 50, 7)).filter(s -> s.is(Blocks.CRIMSON_ROOTS)).isEmpty())
                throw new AssertionError("Live crimson roots were absent from the detached Nether capture");
        } catch (IOException problem) {
            throw new UncheckedIOException(problem);
        }
    }

    private static void recordRootsWhileWalking(ClientGameTestContext context, TestServerContext server) {
        if (!PortalShowcaseCapture.enabled()) return;
        server.runCommand("tp @a 3.3 82 -2.2 0 0");
        context.waitTicks(6);
        var input = context.getInput();
        input.holdKey(options -> options.keyLeft);
        try {
            PortalShowcaseCapture.clip(context, "crimson-roots-walking", 14, 1);
        } finally {
            input.releaseKey(options -> options.keyLeft);
        }
    }

    private static void verifyOutlineSuppression(ClientGameTestContext context) {
        context.runOnClient(client -> {
            if (!PreviewSession.hidePortalOutline(LARGE.corner())
                    || PreviewSession.hidePortalOutline(LARGE.corner().west()))
                throw new AssertionError("Suppress only the live portal film's outline, never obsidian");
        });
    }

    private static void verifyInsideSlabNearPlane() {
        var projection = new Matrix4f().perspective((float) Math.toRadians(70), 1.8f, 128, 0.05f, true);
        var facing = new Matrix4f(projection).rotateY((float) Math.PI);
        var eye = new Vec3(4.0, 82.7, 2.615);
        var forward = new Vec3(0, 0, 1);
        var ordinary = PreviewSession.maskFaces(LARGE, eye, 0.115, -1);
        for (var face : ordinary)
            for (var corner : face) {
                var p = new Vector4f(corner, 1).mul(facing);
                if (p.w > 0 && p.z <= p.w)
                    throw new AssertionError("Near-plane fixture left an ordinary film face drawable");
            }
        var recovered = PreviewSession.maskFacesForView(LARGE, eye, 0.115, -1, forward, facing);
        if (recovered.size() != 3) throw new AssertionError("Inside-slab near-plane view lost both film faces");
        for (var corner : recovered.get(2)) {
            var p = new Vector4f(corner, 1).mul(facing);
            if (p.w <= 0 || p.z > p.w) throw new AssertionError("Recovery face is still behind the GPU near plane");
        }
        if (PreviewSession.maskFacesForView(LARGE, eye.add(4.1, 0, 0), 0.115, -1, forward, facing).size() != 2
                || PreviewSession.maskFacesForView(LARGE, eye, 0.115, -1, forward.reverse(), projection).size() != 2
                || PreviewSession.maskFacesForView(LARGE, eye.add(0, 0, 0.2), 0.315, -1, forward, facing).size() != 2)
            throw new AssertionError("Near-plane recovery escaped the lit aperture, slab, or direction of travel");
        Vec3 afterFilm = eye.add(0, 0, 0.28);
        if (PreviewSession.maskFacesForView(LARGE, afterFilm, 0.395, -1, forward, facing, true).size() != 3
                || PreviewSession.maskFacesForView(LARGE, afterFilm, 0.395, -1, forward.reverse(), projection, true).size() != 2
                || PreviewSession.maskFacesForView(LARGE, afterFilm.add(4.1, 0, 0), 0.395, -1, forward, facing, true).size() != 2)
            throw new AssertionError("Forward dissolve is not limited to the approached opening and viewing direction");
    }

    private static void verifyDiagonalFrameBypass() {
        // Both paths end at the same point. The first crosses outside the
        // frame's horizontal edge; the second crosses through the opening.
        var orbit = new ApertureTraversal();
        orbit.sample(LARGE, new Vec3(-0.30, 82, 2.30), -0.20);
        var bypass = orbit.sample(LARGE, new Vec3(0.05, 82, 2.65), 0.15);
        if (bypass.entrySide() != 1 || bypass.reveal() != 0
                || orbit.sample(LARGE, new Vec3(0.12, 82, 2.70), 0.20).entrySide() != 1)
            throw new AssertionError("A diagonal frame bypass retained the wrong destination half-space");
        var crossing = new ApertureTraversal();
        crossing.sample(LARGE, new Vec3(0.30, 82, 2.30), -0.20);
        var inside = crossing.sample(LARGE, new Vec3(0.05, 82, 2.65), 0.15);
        var lateral = crossing.sample(LARGE, new Vec3(-0.05, 82, 2.8), 0.30);
        if (inside.entrySide() != -1 || inside.reveal() <= 0
                || lateral.entrySide() != -1 || lateral.reveal() <= inside.reveal()
                || crossing.sample(LARGE, new Vec3(0.20, 82, 2.42), -0.08).reveal() != 0)
            throw new AssertionError("A real diagonal crossing lost its entry side or reverse playback");
    }

    private static void verifyDestinationCull() {
        var exit = new Vector4f(0, 0, 1, -1);
        if (ApertureSectionCull.inFrontOfExit(exit, 0, 0, -32)
                || !ApertureSectionCull.inFrontOfExit(exit, 0, 0, 0))
            throw new AssertionError("Destination culling rejected a partial section or retained the wrong half-space");
        var projection = new Matrix4f().perspective(1.0f, 1.0f, 0.1f, 100f, true);
        var grazing = java.util.List.of(new org.joml.Vector3f(0.1f, -0.2f, 0.1f),
                new org.joml.Vector3f(0.42f, -0.2f, -1f), new org.joml.Vector3f(0.42f, 0.2f, -1f),
                new org.joml.Vector3f(0.1f, 0.2f, 0.1f));
        var bounds = ApertureSectionCull.fromMask(projection, grazing);
        if (!(bounds.left() > 0.5f && bounds.right() > bounds.left()))
            throw new AssertionError("Grazing view reverted to the full frustum: " + bounds);
        var filled = ApertureSectionCull.fromMask(projection, java.util.List.of());
        var warmed = filled.expand(0.4f);
        if (warmed.right() <= filled.right() || warmed.left() >= filled.left()
                || warmed.top() <= filled.top() || warmed.bottom() >= filled.bottom())
            throw new AssertionError("A near aperture lost the look-ahead margin at the viewport edges");
        var axes = new Matrix4f().perspective(1.0f, 1.0f, 0.1f, 100f, true);
        var planes = ApertureSectionCull.compile(axes, filled);
        if (!planes.intersects(0, 0, 0.4f) || planes.intersects(0, 0, 2f))
            throw new AssertionError("Front culling lost a protruding model or kept a fully behind-camera section");

        var reverse = new Matrix4f().perspective((float) Math.toRadians(60), 1, 128, 0.1f, true);
        var nearGhost = java.util.List.<org.joml.Vector3fc>of(
                new org.joml.Vector3f(-.012f, -.008f, -.02f),
                new org.joml.Vector3f(.012f, -.008f, -.02f),
                new org.joml.Vector3f(.012f, .008f, -.02f),
                new org.joml.Vector3f(-.012f, .008f, -.02f));
        var visibleRight = java.util.List.<org.joml.Vector3fc>of(
                new org.joml.Vector3f(.6f, -.4f, -2),
                new org.joml.Vector3f(.9f, -.4f, -2),
                new org.joml.Vector3f(.9f, .4f, -2),
                new org.joml.Vector3f(.6f, .4f, -2));
        var twoFaces = new java.util.ArrayList<>(nearGhost);
        twoFaces.addAll(visibleRight);
        var actuallyVisible = ApertureSectionCull.fromVisibleNetherMask(reverse, twoFaces);
        if (actuallyVisible == null || actuallyVisible.left() < .4f || actuallyVisible.right() < .75f
                || ApertureSectionCull.fromMask(reverse, twoFaces).left() >= 0
                || ApertureSectionCull.fromVisibleNetherMask(reverse, nearGhost) != null
                || !ApertureSectionCull.fromVisibleNetherMask(reverse, java.util.List.of())
                    .equals(ApertureSectionCull.fromMask(reverse, java.util.List.of()))) {
            throw new AssertionError("An invisible near face expanded the right opening, or explicit full mode changed: "
                    + actuallyVisible);
        }

        // A crossing edge must still be clipped and retained, not discarded.
        var mixed = java.util.List.<org.joml.Vector3fc>of(
                new org.joml.Vector3f(.01f, -.02f, -.02f),
                new org.joml.Vector3f(.2f, -.1f, -.5f),
                new org.joml.Vector3f(.2f, .1f, -.5f),
                new org.joml.Vector3f(.01f, .02f, -.02f));
        var partlyVisible = ApertureSectionCull.fromVisibleNetherMask(reverse, mixed);
        if (partlyVisible == null || partlyVisible.right() < .72f || partlyVisible.left() > .70f
                || partlyVisible.bottom() > -.57f || partlyVisible.top() < .57f) {
            throw new AssertionError("A genuinely visible edge was discarded by near clipping: " + partlyVisible);
        }
    }

    private static void verifyPropsThroughPortal(ClientGameTestContext context, TestServerContext server) {
        long beforeDrop = context.computeOnClient(client -> PreviewSession.dropDrawCount());
        server.runCommand("execute in minecraft:the_nether run summon minecraft:item 5.1 49.4 6.1 "
                + "{Item:{id:\"minecraft:stone\",count:1},Tags:[\"portal_props_render\"]}");
        context.waitFor(client -> PreviewSession.dropDrawCount() > beforeDrop, 55);
        PortalShowcaseCapture.clip(context, "live-drop-in-portal", 16, 1);
        server.runCommand("execute in minecraft:the_nether run kill @e[tag=portal_props_render]");
        context.waitTicks(16);
        long afterPickup = context.computeOnClient(client -> PreviewSession.dropDrawCount());
        context.waitTicks(6);
        if (context.computeOnClient(client -> PreviewSession.dropDrawCount()) != afterPickup)
            throw new AssertionError("Removed destination item still rendered through the portal");
        server.runCommand("execute in minecraft:the_nether run summon minecraft:oak_boat 5.1 49.1 6.5 "
                + "{Tags:[\"portal_props_render\"]}");
        context.waitFor(client -> PreviewSession.dropDrawCount() > afterPickup, 55);
        if (context.computeOnClient(client -> client.level.dimension()) != Level.OVERWORLD)
            throw new AssertionError("Displaying a destination boat moved the source player");
        PortalShowcaseCapture.clip(context, "live-boat-in-portal", 16, 1);
        server.runCommand("execute in minecraft:the_nether run kill @e[tag=portal_props_render]");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "A fresh native item and placed boat drew through the existing preview without a crossing; removing the item cleared it");
    }

    private static void verifyResidentTurn(ClientGameTestContext context, TestServerContext server) {
        // A compositor submission can be incomplete. Establish an actual fully
        // rendered frame at the authoritative standing pose before looking away.
        var prior = new java.util.concurrent.atomic.AtomicReference<TurnFrame>();
        var owner = new java.util.concurrent.atomic.AtomicReference<Object>();
        var target = new java.util.concurrent.atomic.AtomicReference<Object>();
        var scope = new java.util.concurrent.atomic.AtomicReference<PortalCacheScope>();
        var probe = new WarmTurnTrace() {
            @Override void afterDraw(net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext render) {
                if (!armed || prior.get() != null) return;
                samples.clear();
                super.afterDraw(render);
                if (samples.isEmpty()) return;
                var frame = samples.getFirst();
                if (frame.projectedPortal() && frame.samePosition() && frame.exactDraw() == 1
                        && frame.fallback() == 0 && frame.incomplete() == 0
                        && Boolean.TRUE.equals(frame.exactReady()) && Integer.valueOf(0).equals(frame.missingCells())) {
                    var client = net.minecraft.client.Minecraft.getInstance();
                    var known = PortalCacheScope.current(client);
                    var actualOwner = rawTrialField(PreviewSession.class, null, "active");
                    var actualTarget = PreviewSession.activeTarget();
                    if (known != null && PreviewSession.isPreparedFor(client.level, LARGE)
                            && actualOwner != null && actualTarget != null) {
                        scope.set(known);
                        owner.set(actualOwner);
                        target.set(actualTarget);
                        prior.set(frame);
                    }
                }
                // Compare the next submitted frame to this callback, not to
                // cumulative draws during the whole precondition wait.
                fallback = PreviewSession.firstVisibleFallbackFrames();
                incomplete = PreviewSession.liveCoverageGapFrameCount();
                draws = PreviewSession.frameCount();
            }
        };
        net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents.END_MAIN.register(probe::afterDraw);
        server.runCommand("tp @a 4.0 81 -1.0 0 0");
        context.waitFor(client -> client.player.onGround() && Math.abs(client.player.getX() - 4) < .03
                && Math.abs(client.player.getZ() + 1) < .03
                && Math.abs(net.minecraft.util.Mth.wrapDegrees(client.player.getYRot())) < .01f, 20);
        context.runOnClient(client -> probe.arm(client.player.position()));
        try {
            context.waitFor(client -> prior.get() != null, 180);
        } catch (AssertionError timeout) {
            throw new AssertionError(context.computeOnClient(client -> "Resident unequal never published a complete prior draw"
                    + "; last=" + probe.samples + "; state=" + warmAudit(client)), timeout);
        } finally {
            context.runOnClient(client -> probe.armed = false);
        }
        assertLink(scope.get().directory(), LARGE, SMALL);
        var scene = owner.get();
        var texture = target.get();
        server.runCommand("rotate @a[limit=1] 180 0");
        context.waitFor(client -> Math.abs(net.minecraft.util.Mth.wrapDegrees(client.player.getYRot() - 180)) < .01f, 20);
        context.waitTicks(4);
        long off = context.computeOnClient(client -> PreviewSession.frameCount());
        context.waitTicks(7);
        if (context.computeOnClient(client -> PreviewSession.frameCount()) != off
                || context.computeOnClient(client -> trialField(PreviewSession.class, null, "active")) != scene
                || context.computeOnClient(client -> PreviewSession.activeTarget()) != texture)
            throw new AssertionError("Resident unequal preview rendered or retired while the exact portal stayed loaded offscreen");
        boolean sameStandingPose = context.computeOnClient(client ->
                probe.expected.distanceToSqr(client.player.position()) < .001);
        var first = turnInPlace(context, server);
        if (!sameStandingPose || !first.samePosition || first.exactDraw != 1 || first.fallback != 0 || first.incomplete != 0
                || !Boolean.TRUE.equals(first.exactReady()) || !Integer.valueOf(0).equals(first.missingCells())
                || !scope.get().equals(context.computeOnClient(PortalCacheScope::current))
                || context.computeOnClient(client -> trialField(PreviewSession.class, null, "active")) != scene
                || context.computeOnClient(client -> PreviewSession.activeTarget()) != texture)
            throw new AssertionError("Previously resident unequal route lost its exact first on-screen scene; prior="
                    + prior.get() + "; first=" + first);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Resident unequal portal retained exact scene/texture: prior={}; first={}", prior.get(), first);
    }

    private static void verifyNativeWalkTurn(ClientGameTestContext context, TestServerContext server) {
        context.runOnClient(client -> { AutomaticPreviews.enable(false); PreviewSession.stop(); });
        server.runCommand("fill 3 80 -15 5 80 -2 minecraft:stone");
        server.runCommand("fill 3 81 -15 5 84 -2 minecraft:air");
        server.runCommand("tp @a 4.0 81 -14.0 180 0");
        context.waitFor(client -> client.player.onGround() && Math.abs(client.player.getZ() + 14) < .03
                && Math.abs(net.minecraft.util.Mth.wrapDegrees(client.player.getYRot() - 180)) < .01f
                && PortalOpening.at(client.level, LARGE.corner()).filter(LARGE::equals).isPresent(), 100);
        long base = context.computeOnClient(client -> PreviewSession.frameCount());
        long start = System.nanoTime();
        long candidateBase = context.computeOnClient(client -> PreviewSession.candidateCheckCount());
        context.runOnClient(client -> PreviewTiming.startOrRead());
        var handoff = new java.util.concurrent.atomic.AtomicReference<String>();
        var firstWarm = new java.util.concurrent.atomic.AtomicReference<String>();
        var distantOwner = new java.util.concurrent.atomic.AtomicReference<Object>();
        var armed = new java.util.concurrent.atomic.AtomicBoolean(true);
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (!armed.get() || client.player == null) return;
            Object owner = distantOwner.get();
            if (owner != null && handoff.get() == null
                    && trialField(PreviewSession.class, null, "active") == owner) {
                handoff.compareAndSet(null, String.format(java.util.Locale.ROOT,
                        "z=%.3f, %.0fms, resident=%d", client.player.getZ(),
                        (System.nanoTime() - start) / 1_000_000d, PreviewSession.meshedSectionCount()));
            }
            if (firstWarm.get() != null) return;
            int residents = Math.max(PreviewSession.meshedSectionCount(), PreviewSession.distantMeshedSectionCount());
            if (residents <= 0) return;
            distantOwner.set(trialField(PreviewSession.class, null, "distant"));
            firstWarm.compareAndSet(null, String.format(java.util.Locale.ROOT,
                    "z=%.3f, world %.0fms, resident=%d, standing=%s", client.player.getZ(),
                    (System.nanoTime() - start) / 1_000_000d, residents,
                    nearbyTurnCoverage(client.level, LARGE)));
        });
        context.runOnClient(client -> AutomaticPreviews.enable(true));
        var input = context.getInput();
        Object replacedDistant = null;
        boolean staleControl = Boolean.getBoolean("clientSidePortals.testUnequalStalePromotion");
        input.holdKey(options -> options.keyDown);
        try {
            if (staleControl) {
                context.waitFor(client -> firstWarm.get() != null
                        && PreviewSession.distantMeshedSectionCount() > 0, 90);
                replacedDistant = context.computeOnClient(client -> trialField(PreviewSession.class, null, "distant"));
                var path = context.computeOnClient(client -> NetherSnapshots.fileFor(
                        PortalCacheScope.current(client).directory(), LARGE));
                rejectReplacedDistantFile(path);
            }
            // A player facing away approaches backwards through ordinary key input.
            // Nothing after arming moves the player, force-prepares, or changes the link.
            context.waitFor(client -> client.player.getZ() >= -1.4, 150);
        } finally {
            input.releaseKey(options -> options.keyDown);
        }
        context.waitFor(client -> Math.abs(client.player.getDeltaMovement().z) < .014, 20);
        var prediction = context.computeOnClient(client -> nearbyTurnCoverage(client.level, LARGE));
        if (firstWarm.get() == null || context.computeOnClient(client -> PreviewSession.frameCount()) != base)
            throw new AssertionError("No autonomous warmup during physical approach or preview drew offscreen");
        TurnFrame first;
        try {
            first = turnInPlace(context, server);
        } finally {
            armed.set(false);
        }
        var metrics = context.computeOnClient(client -> PreviewTiming.startOrRead());
        long candidateChecks = context.computeOnClient(client -> PreviewSession.candidateCheckCount()) - candidateBase;
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Physical unequal approach (no teleport after arm, host aperture already loaded): "
                        + "warm began {}; handoff {}; turn after {}ms readiness {}; first {}; candidates {}; {}",
                firstWarm.get(), handoff.get(), (System.nanoTime() - start) / 1_000_000,
                prediction, first, candidateChecks, metrics);
        if (staleControl) {
            final Object stale = replacedDistant;
            if (stale == null || first.exactDraw != 0 || !first.samePosition
                    || context.computeOnClient(client -> trialField(PreviewSession.class, null, "active") == stale
                            || trialField(PreviewSession.class, null, "distant") == stale))
                throw new AssertionError("Changed near cache promoted/rendered the old scoped scene: " + first);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Distant warm scene was retired before first visible native frame after same-size/mtime cache inode replacement");
        } else {
            boolean ownerTransferred = distantOwner.get() != null && context.computeOnClient(client ->
                    trialField(PreviewSession.class, null, "active") == distantOwner.get());
            if (!first.samePosition || first.exactDraw != 1 || first.fallback != 0 || first.incomplete != 0 || !ownerTransferred)
                throw new AssertionError("Physical approach did not transfer ready ownership on the first frame: " + first
                        + "; same owner=" + ownerTransferred);
            LoggerFactory.getLogger("client_side_portals_test").info("Physical approach retained the original distant mesh owner");
        }
    }

    private static void rejectReplacedDistantFile(Path file) {
        try {
            var old = CachedPortalRoute.CacheStamp.read(file);
            var replacement = Files.createTempFile(file.getParent(), "unequal-stale-", ".tmp");
            try {
                Files.copy(file, replacement, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                try (var channel = java.nio.channels.FileChannel.open(replacement, java.nio.file.StandardOpenOption.WRITE)) {
                    if (channel.write(java.nio.ByteBuffer.wrap(new byte[]{0, 1, 2, 3})) != 4)
                        throw new IOException("Failed to invalidate the copied cache header");
                }
                Files.setLastModifiedTime(replacement, old.modified());
                Files.move(replacement, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                var actual = CachedPortalRoute.CacheStamp.read(file);
                if (old.identity() == null || actual.identity() == null || old.identity().equals(actual.identity())
                        || old.size() != actual.size() || !old.modified().equals(actual.modified()))
                    throw new AssertionError("Fixture did not preserve mtime and file size but replace exact inode");
            } finally {
                Files.deleteIfExists(replacement);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static TurnFrame turnInPlace(ClientGameTestContext context, TestServerContext server) {
        var probe = new WarmTurnTrace();
        net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents.END_MAIN.register(probe::afterDraw);
        context.runOnClient(client -> probe.arm(client.player.position()));
        server.runCommand("rotate @a[limit=1] 0 0");
        try {
            context.waitFor(client -> probe.samples.stream().anyMatch(TurnFrame::projectedPortal), 20);
            return context.computeOnClient(client -> probe.samples.stream().filter(TurnFrame::projectedPortal)
                    .findFirst().orElseThrow());
        } finally {
            context.runOnClient(client -> probe.armed = false);
        }
    }

    private static void verifyWarmBeforeTurn(ClientGameTestContext context, TestServerContext server) {
        context.runOnClient(client -> {
            AutomaticPreviews.enable(false);
            PreviewSession.stop();
        });
        server.runCommand("tp @a 4.0 82 -1.0 180 0");
        context.waitTicks(8);
        boolean diagnostics = Boolean.getBoolean("clientSidePortals.testUnequalWarmFixture");
        long started = System.nanoTime();
        if (diagnostics) LoggerFactory.getLogger("client_side_portals_test").info("Unequal warm setup: {}",
                context.computeOnClient(UnequalFrameTest::warmAudit));
        long frames = context.computeOnClient(client -> PreviewSession.frameCount());
        context.runOnClient(client -> AutomaticPreviews.enable(true));
        try {
            context.waitFor(client -> PreviewSession.isPreparedFor(client.level, LARGE)
                    && PreviewSession.meshedSectionCount() > 1, 180);
        } catch (AssertionError timeout) {
            throw new AssertionError("Unequal warm stalled after " + (System.nanoTime() - started) / 1_000_000
                    + " ms, baseline frames=" + frames + ": " + context.computeOnClient(UnequalFrameTest::warmAudit), timeout);
        }
        if (diagnostics) LoggerFactory.getLogger("client_side_portals_test").info("Unequal warm resolved in {}ms: {}",
                (System.nanoTime() - started) / 1_000_000, context.computeOnClient(UnequalFrameTest::warmAudit));
        if (context.computeOnClient(client -> PreviewSession.frameCount()) != frames)
            throw new AssertionError("Portal drew outside its view while warming nearby cached sections");
        PortalShowcaseCapture.still(context, "preload-facing-away");
        boolean coveredControl = !Boolean.getBoolean("clientSidePortals.testUnequalWarmFixture")
                || Boolean.getBoolean("clientSidePortals.testUnequalCoveredTurn");
        long candidates = context.computeOnClient(client -> PreviewSession.candidateCheckCount());
        long coverSince = System.nanoTime();
        if (coveredControl) {
            context.runOnClient(client -> PreviewTiming.startOrRead());
            try {
                context.waitFor(client -> {
                    var coverage = nearbyTurnCoverage(client.level, LARGE);
                    return coverage != null && coverage.needed() > 1 && coverage.missing() == 0;
                }, 180);
            } catch (AssertionError failure) {
                throw new AssertionError(context.computeOnClient(client -> "Unequal predicted view not fully ready"
                        + "; coverage=" + nearbyTurnCoverage(client.level, LARGE)
                        + "; state=" + warmAudit(client)), failure);
            }
            if (context.computeOnClient(client -> PreviewSession.frameCount()) != frames)
                throw new AssertionError("Fully covered prediction rendered before the native camera turn");
        }
        var turn = new WarmTurnTrace();
        var predicted = context.computeOnClient(client -> nearbyTurnCoverage(client.level, LARGE));
        net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents.END_MAIN.register(turn::afterDraw);
        var expected = context.computeOnClient(client -> {
            var player = client.player;
            if (!PreviewSession.isPreparedFor(client.level, LARGE) || PreviewSession.meshedSectionCount() < 2
                    || Math.abs(net.minecraft.util.Mth.wrapDegrees(player.getYRot() - 180)) > .01f)
                throw new AssertionError("Unequal turn did not start from the real warmed back-facing pose: " + warmAudit(client));
            turn.arm(player.position());
            return player.position();
        });
        // Rotate at the exact authoritative current pose, not at the original injected Y=82
        // after gravity has already landed the player. Keep the original wall-clock tick budget.
        try {
            server.runCommand("tp @a " + expected.x + " " + expected.y + " " + expected.z + " 0 0");
            context.waitFor(client -> PreviewSession.frameCount() > frames, 20);
        } catch (AssertionError failure) {
            throw new AssertionError(context.computeOnClient(client -> "Unequal warm turn missing within original 20 ticks"
                    + "; predicted at turn=" + predicted + "; trace=" + turn.samples + "; final=" + warmAudit(client)), failure);
        } finally {
            context.runOnClient(client -> turn.armed = false);
        }
        if (coveredControl) {
            var front = context.computeOnClient(client -> turn.samples.stream().filter(TurnFrame::projectedPortal)
                    .findFirst().orElseThrow());
            String timing = context.computeOnClient(client -> PreviewTiming.startOrRead());
            long candidateDelta = context.computeOnClient(client -> PreviewSession.candidateCheckCount()) - candidates;
            if (!front.samePosition || front.fallback != 0 || front.incomplete != 0 || front.exactDraw != 1)
                throw new AssertionError("Complete prediction missed its first exact native front frame " + front);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Fully covered unequal turn: {} ms for covered-to-live window, {} candidate checks; {}; first={}",
                    (System.nanoTime() - coverSince) / 1_000_000, candidateDelta, timing, front);
        }
        if (diagnostics) {
            String evidence = context.computeOnClient(client -> List.copyOf(turn.samples).toString());
            LoggerFactory.getLogger("client_side_portals_test").info("Unequal post-turn native frame trace {}; predicted at turn={}",
                    evidence, predicted);
        }
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Nearby hidden Nether preview preloaded multiple sections, drew nothing until the turn");
        PortalShowcaseCapture.clip(context, "preloaded-portal", 20, 1);
    }

    private record TurnFrame(long relativeFrame, float packetYaw, float renderedYaw, boolean samePosition,
                             boolean projectedPortal, int resident, Object pending, Object residentBytes, Object exactReady,
                             Object missingCells,
                             long fallback, long incomplete, long exactDraw, String coverageOverlap) {}

    private static class WarmTurnTrace {
        final ArrayList<TurnFrame> samples = new ArrayList<>();
        boolean armed;
        Vec3 expected;
        long first, fallback, incomplete, draws;
        Set<SectionPos> predicted = Set.of();
        boolean compared;

        void arm(Vec3 position) {
            expected = position;
            first = PreviewSession.worldFrameCount();
            fallback = PreviewSession.firstVisibleFallbackFrames();
            incomplete = PreviewSession.liveCoverageGapFrameCount();
            draws = PreviewSession.frameCount();
            predicted = trialCoverage(trialField(PreviewSession.class, null, "active"), "turnView");
            armed = true;
        }

        void afterDraw(net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext context) {
            if (!armed) return;
            var client = net.minecraft.client.Minecraft.getInstance();
            var camera = context.levelState().cameraRenderState;
            if (client.player == null || camera == null || !camera.initialized || client.gui.screen() != null) return;
            boolean front = Math.abs(net.minecraft.util.Mth.wrapDegrees(camera.yRot)) < .01f;
            boolean hasFootprint = false;
            if (front) {
                var projection = HostProjection.withView(camera.projectionMatrix, camera.viewRotationMatrix);
                var faces = PreviewSession.maskFaces(LARGE, camera.pos, camera.pos.z - 2.5, -1);
                var target = context.gameRenderer().mainRenderTarget();
                var frame = new com.versyi.clientsideportals.pip.PortalPixelPolicy.Framebuffer(target.width, target.height);
                var aperture = PipScreenMask.projectTiles(projection, faces, frame, null, PipProjectiveWindow.ROOT);
                hasFootprint = aperture != null && aperture.coverage().onScreen();
            }
            if ((!front && samples.size() >= 3) || (front && samples.size() >= 15)) return;
            var active = trialField(PreviewSession.class, null, "active");
            Object pending = active == null ? 0 : trialField(active.getClass(), active, "pendingNative");
            Object exact = active == null ? false : trialField(active.getClass(), active, "lastNativeComplete");
            Object missing = active == null ? "none" : trialMissing(active);
            String overlap = null;
            if (front && hasFootprint && !compared) {
                var actual = trialCoverage(active, "view");
                if (!actual.isEmpty()) {
                    long common = actual.stream().filter(predicted::contains).count();
                    overlap = "predicted=" + predicted.size() + ", actual=" + actual.size() + ", shared=" + common
                            + ", predictionOnly=" + (predicted.size() - common) + ", actualOnly=" + (actual.size() - common);
                    compared = true;
                }
            }
            var evidence = new TurnFrame(PreviewSession.worldFrameCount() - first, client.player.getYRot(), camera.yRot,
                    expected.distanceToSqr(client.player.position()) < .001, hasFootprint,
                    PreviewSession.meshedSectionCount(), pending,
                    active == null ? 0 : trialField(active.getClass(), active, "residentBytes"), exact, missing,
                    PreviewSession.firstVisibleFallbackFrames() - fallback,
                    PreviewSession.liveCoverageGapFrameCount() - incomplete, PreviewSession.frameCount() - draws, overlap);
            // Keep the first several completed renders facing the portal exactly,
            // plus enough pre-ack state to tell delayed packet from early render work.
            if (front && samples.stream().filter(TurnFrame::projectedPortal).count() < 12
                    || !front && samples.size() < 3) samples.add(evidence);
        }
    }

    private static String warmAudit(net.minecraft.client.Minecraft client) {
        var viewer = client.player;
        var scope = PortalCacheScope.current(client);
        var nearby = PortalOpening.nearPlayer(client.level, viewer.getBoundingBox(), 5);
        String cache;
        try {
            var path = scope == null ? null : NetherSnapshots.fileFor(scope.directory(), LARGE);
            var stamp = path == null ? null : CachedPortalRoute.CacheStamp.read(path);
            cache = stamp == null ? "unscoped" : stamp.size() + " bytes; modified=" + stamp.modified();
        } catch (IOException absent) {
            cache = absent.getClass().getSimpleName();
        }
        return "dim=" + client.level.dimension().identifier() + " eye=" + viewer.getEyePosition()
                + " pitch/yaw=" + viewer.getXRot() + "/" + viewer.getYRot() + " screen=" + client.gui.screen()
                + " opening=" + PortalOpening.at(client.level, LARGE.corner()) + " nearby=" + nearby
                + " scoped=" + (scope != null) + " cache=" + cache + " enabled=" + AutomaticPreviews.enabled()
                + " workerBusy=" + trialField(AutomaticPreviews.class, null, "busy")
                + " wanted=" + trialField(AutomaticPreviews.class, null, "wanted")
                + " retry/tick=" + trialField(AutomaticPreviews.class, null, "retryTick")
                + "/" + trialField(AutomaticPreviews.class, null, "tick")
                + " active=" + PreviewSession.isActiveFor(client.level, LARGE)
                + " ready=" + PreviewSession.isPreparedFor(client.level, LARGE)
                + " meshes=" + PreviewSession.meshedSectionCount() + "/" + PreviewSession.distantMeshedSectionCount()
                + " nativePlan=" + nativeTrialState() + " worldFrames=" + PreviewSession.worldFrameCount()
                + " portalFrames=" + PreviewSession.frameCount();
    }

    private record TurnCoverage(int needed, int missing, int pending) {}

    private static TurnCoverage nearbyTurnCoverage(net.minecraft.client.multiplayer.ClientLevel level, PortalOpening portal) {
        var session = trialField(PreviewSession.class, null, "active");
        if (session == null || session instanceof String || trialField(session.getClass(), session, "level") != level
                || !portal.equals(trialField(session.getClass(), session, "viewer"))
                || !Boolean.TRUE.equals(trialField(session.getClass(), session, "nearbyStandingTurn"))
                || !(rawTrialField(session.getClass(), session, "resident") instanceof java.util.Map<?,?> resident)
                || !(rawTrialField(session.getClass(), session, "pendingNative") instanceof java.util.Map<?,?> pending))
            return null;
        var selected = trialCoverage(session, "turnView");
        if (selected.isEmpty()) return null;
        int missing = 0;
        for (var cell : selected) if (!resident.containsKey(cell)) missing++;
        return new TurnCoverage(selected.size(), missing, pending.size());
    }

    private static Set<SectionPos> trialCoverage(Object active, String selectionName) {
        if (active == null) return Set.of();
        var selection = trialField(active.getClass(), active, selectionName);
        var plan = trialField(active.getClass(), active, "plan");
        var anchor = trialField(active.getClass(), active, "anchor");
        if (selection == null || plan == null || !(anchor instanceof SectionPos origin)) return Set.of();
        if (!(trialField(plan.getClass(), plan, "candidates") instanceof List<?> candidates)) return Set.of();
        try {
            var includes = selection.getClass().getDeclaredMethod("includes", SectionPos.class, SectionPos.class, boolean.class);
            includes.setAccessible(true);
            Set<SectionPos> selected = new HashSet<>();
            for (var key : candidates) if (key instanceof SectionPos section
                    && Boolean.TRUE.equals(includes.invoke(selection, origin, section, false))) selected.add(section);
            return Set.copyOf(selected);
        } catch (ReflectiveOperationException unavailable) {
            return Set.of();
        }
    }

    private static Object trialMissing(Object active) {
        try {
            var method = active.getClass().getDeclaredMethod("visibleMissingSections");
            method.setAccessible(true);
            return ((List<?>) method.invoke(active)).size();
        } catch (ReflectiveOperationException unavailable) {
            return "unavailable";
        }
    }

    private static String nativeTrialState() {
        var active = trialField(PreviewSession.class, null, "active");
        if (active == null || active instanceof String) return "none";
        return "pending=" + trialField(active.getClass(), active, "pendingNative")
                + "; inspected=" + trialField(active.getClass(), active, "finishedNativePlan");
    }

    private static Object trialField(Class<?> type, Object target, String name) {
        var value = rawTrialField(type, target, name);
        return value instanceof java.util.Map<?, ?> map ? map.size() : value;
    }

    private static Object rawTrialField(Class<?> type, Object target, String name) {
        // Keep raw collection identity only inside test predicates; logs report counts.
        try {
            var field = type.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException unavailable) {
            return "unavailable: " + name;
        }
    }

    private static void verifyMovingNearFrame(ClientGameTestContext context, TestServerContext server) {
        // Move the player across the previous face-switch boundary beside the
        // inner rim, then walk around rather than through the obsidian frame.
        String[] positions = {"7.55 82 1.90 32 0", "7.55 82 2.22 32 0",
                "7.55 82 2.33 32 0", "7.55 82 2.395 32 0", "7.55 82 2.46 32 0",
                "10.5 82 2.22 60 0", "10.5 82 2.78 120 0", "7.55 82 3.05 148 0"};
        for (int i = 0; i < positions.length; i++) {
            long frames = context.computeOnClient(client -> PreviewSession.frameCount());
            server.runCommand("tp @a " + positions[i]);
            if (i == 5 || i == 6) {
                context.waitTicks(4);
                var state = context.computeOnClient(client -> PreviewSession.lastTraversal());
                if (state != null && state.reveal() != 0)
                    throw new AssertionError("Walking alongside the frame started a crossing dissolve");
            } else {
                context.waitFor(client -> PreviewSession.frameCount() > frames, 28);
            }
            PortalShowcaseCapture.still(context, "moving-rim-" + i);
        }
        long beforeCameraJump = context.computeOnClient(client -> PreviewSession.frameCount());
        server.runCommand("tp @a 3.5 81 1.55 0 0");
        context.waitFor(client -> client.player.onGround() && Math.abs(client.player.getZ() - 1.55) < 0.2
                && PreviewSession.frameCount() > beforeCameraJump && PreviewSession.lastTraversal().entrySide() < 0, 40);
        double startX = context.computeOnClient(client -> client.player.getX());
        var input = context.getInput();
        input.holdKey(options -> options.keyLeft);
        try {
            for (int sample = 0; sample < 6; sample++) {
                long[] before = context.computeOnClient(client ->
                        new long[]{PreviewSession.worldFrameCount(), PreviewSession.frameCount()});
                context.waitFor(client -> PreviewSession.worldFrameCount() >= before[0] + 2, 20);
                boolean uninterrupted = context.computeOnClient(client ->
                        PreviewSession.worldFrameCount() - before[0] == PreviewSession.frameCount() - before[1]);
                if (!uninterrupted)
                    throw new AssertionError("Portal missed a rendered world frame while the player strafed");
            }
            if (PortalShowcaseCapture.enabled()) {
                input.releaseKey(options -> options.keyLeft);
                input.holdKey(options -> options.keyRight);
                PortalShowcaseCapture.clip(context, "moving-portal-preview", 16, 1);
                input.releaseKey(options -> options.keyRight);
            } else if (Math.abs(context.computeOnClient(client -> client.player.getX()) - startX) < 0.5) {
                throw new AssertionError("Movement regression did not actually move the player");
            }
        } finally {
            input.releaseKey(options -> options.keyLeft);
            input.releaseKey(options -> options.keyRight);
        }
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Close-angle motion and physical strafing kept submitting the aperture; circling the frame did not start a dissolve");
    }

    private static void verifyObservedProjectile(ClientGameTestContext context, TestServerContext server) {
        long started = context.computeOnClient(client -> PortalProjectiles.startedCount());
        long drawn = context.computeOnClient(client -> PortalProjectiles.modelDrawCount());
        server.runCommand("summon minecraft:arrow 4.3 84 0 {Motion:[0.0d,0.0d,0.42d],NoGravity:1b}");
        if (PortalShowcaseCapture.enabled()) PortalShowcaseCapture.clip(context, "beta-projectile", 26, 1);
        context.waitFor(client -> PortalProjectiles.startedCount() == started + 1
                && PortalProjectiles.modelDrawCount() > drawn, 120);
        if (context.computeOnClient(client -> client.level.dimension()) != Level.OVERWORLD)
            throw new AssertionError("Render-only projectile preview moved the observer");
        context.waitTicks(12);
        long finalDraws = context.computeOnClient(client -> PortalProjectiles.modelDrawCount());
        context.waitTicks(6);
        if (context.computeOnClient(client -> PortalProjectiles.modelDrawCount()) != finalDraws)
            throw new AssertionError("Render-only arrow cue outlived its short preview");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Locally observed vanilla arrow produced one bounded native-model render-only cue through the unequal frame, then expired ({} draw samples)",
                finalDraws - drawn);
    }

    private static void verifyThrownProjectiles(ClientGameTestContext context, TestServerContext server) {
        verifyProjectileCue(context, server, "snowball", ProjectileGeometry.ITEM);
        verifyProjectileCue(context, server, "egg", ProjectileGeometry.ITEM);
        verifyProjectileCue(context, server, "ender_pearl", ProjectileGeometry.ITEM);

        verifyProjectileCue(context, server, "wither_skull", ProjectileGeometry.MODEL);
        verifyProjectileCue(context, server, "dragon_fireball", ProjectileGeometry.CUSTOM_QUAD);

        long started = context.computeOnClient(client -> PortalProjectiles.startedCount());
        server.runCommand("setblock 6 84 1 minecraft:stone");
        try {
            // Both travel toward the plane: the first hits a solid block before reaching it,
            // and the second is just outside the real opening.
            server.runCommand("summon minecraft:snowball 6.3 84 0.2 {Motion:[0.0d,0.0d,0.42d],NoGravity:1b}");
            server.runCommand("summon minecraft:snowball 8.35 84 0.2 {Motion:[0.0d,0.0d,0.42d],NoGravity:1b}");
            context.waitTicks(20);
            if (context.computeOnClient(client -> PortalProjectiles.startedCount()) != started)
                throw new AssertionError("Thrown preview admitted an obstructed or outside-aperture trajectory");
        } finally {
            server.runCommand("setblock 6 84 1 minecraft:air");
        }
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Local projectile previews submitted native vanilla items and textured models, expired, and rejected obstructed and outside trajectories");
    }

    private enum ProjectileGeometry {
        ITEM(PortalProjectiles::itemDrawCount), MODEL(PortalProjectiles::modelDrawCount),
        CUSTOM_QUAD(PortalProjectiles::customDrawCount);

        private final java.util.function.LongSupplier draws;

        ProjectileGeometry(java.util.function.LongSupplier draws) { this.draws = draws; }
    }

    private static void verifyProjectileCue(ClientGameTestContext context, TestServerContext server,
            String entityId, ProjectileGeometry expectedGeometry) {
        boolean observedMotion = expectedGeometry != ProjectileGeometry.ITEM;
        var trajectory = new java.util.ArrayList<String>();
        int watchedEntity = -1;
        long started = context.computeOnClient(client -> PortalProjectiles.startedCount());
        long drawn = context.computeOnClient(client -> PortalProjectiles.drawCount());
        long expectedDraw = context.computeOnClient(client -> expectedGeometry.draws.getAsLong());
        if (observedMotion) {
            // Stage the real larger custom-quad entity well away from the frame in open air.
            // Track its assigned ID, not an AABB that could see another test projectile or miss
            // a brief client position correction. Then move that same entity through the portal.
            var staged = new Vec3(4.3, 84, 0.35);
            int observed = server.computeOnServer(instance -> {
                var world = instance.overworld();
                var type = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.withDefaultNamespace(entityId));
                if (!(type.create(world, EntitySpawnReason.COMMAND) instanceof AbstractHurtingProjectile projectile))
                    throw new AssertionError("No native projectile fixture type for " + entityId);
                projectile.setPos(staged);
                projectile.setDeltaMovement(Vec3.ZERO);
                projectile.accelerationPower = 0.0;
                projectile.setNoGravity(true);
                projectile.addTag("csp_native_projectile_fixture");
                if (!world.addFreshEntity(projectile)) throw new AssertionError("Could not spawn " + entityId);
                return projectile.getId();
            });
            try {
                context.waitFor(client -> client.level.getEntity(observed) instanceof AbstractHurtingProjectile projectile
                        && projectile.position().distanceToSqr(staged) < 0.25, 50);
            } catch (AssertionError failure) {
                var serverPose = server.computeOnServer(instance -> {
                    var projectile = instance.overworld().getEntity(observed);
                    return projectile == null ? "not present" : projectile.position().toString();
                });
                var clientPose = context.computeOnClient(client -> {
                    var projectile = client.level.getEntity(observed);
                    return projectile == null ? "not present" : projectile.position().toString();
                });
                throw new AssertionError("Native " + entityId + " did not arrive at its staging position (server "
                        + serverPose + ", client " + clientPose + ")", failure);
            }
            context.waitTicks(3);
            watchedEntity = observed;
            if (expectedGeometry == ProjectileGeometry.CUSTOM_QUAD) {
                // Use an actual native flight for wide projectiles. Teleporting them only 0.8
                // blocks beyond the center puts their trailing side in the original portal cell,
                // allowing vanilla to relocate them before the local observer receives motion.
                server.computeOnServer(instance -> {
                    if (!(instance.overworld().getEntity(observed) instanceof AbstractHurtingProjectile projectile))
                        throw new AssertionError("Lost the staged " + entityId + " before launch");
                    projectile.setDeltaMovement(0.0, 0.0, 0.98);
                    projectile.needsSync = true;
                    return true;
                });
            } else {
                server.runCommand("tp @e[tag=csp_native_projectile_fixture,limit=1] 4.3 84 3.3");
            }
        } else {
            server.runCommand("summon minecraft:" + entityId
                    + " 4.3 84 0.2 {Motion:[0.0d,0.0d,0.42d],NoGravity:1b}");
        }
        boolean record = PortalShowcaseCapture.enabled() && (observedMotion || entityId.equals("snowball"));
        int watched = watchedEntity;
        try {
            if (record && watched >= 0) {
                for (int frame = 0; frame < 22; frame++) {
                    trajectory.add(context.computeOnClient(client -> projectilePose(client, watched)));
                    PortalShowcaseCapture.motionSample(context, "beta-projectile-" + entityId, frame);
                    context.waitTicks(1);
                }
            } else if (record) {
                PortalShowcaseCapture.clip(context, "beta-projectile-" + entityId, 22, 1);
            }
            context.waitFor(client -> {
                if (watched >= 0 && trajectory.size() < 40)
                    trajectory.add(projectilePose(client, watched));
                return PortalProjectiles.startedCount() == started + 1 && PortalProjectiles.drawCount() > drawn;
            }, 100);
        } catch (AssertionError failure) {
            long starts = context.computeOnClient(client -> PortalProjectiles.startedCount()) - started;
            long draws = context.computeOnClient(client -> PortalProjectiles.drawCount()) - drawn;
            throw new AssertionError("Projectile fixture missed " + entityId + " (starts " + starts + ", draws " + draws
                    + ", client poses " + trajectory + ")", failure);
        }
        long geometryDraws = context.computeOnClient(client -> expectedGeometry.draws.getAsLong()) - expectedDraw;
        if (geometryDraws <= 0)
            throw new AssertionError("Expected native " + expectedGeometry + " geometry not submitted for " + entityId);
        LoggerFactory.getLogger("client_side_portals_test").info("{} used native {} geometry: {} draws",
                entityId, expectedGeometry, geometryDraws);
        if (context.computeOnClient(client -> client.level.dimension()) != Level.OVERWORLD)
            throw new AssertionError("Render-only " + entityId + " cue moved the observer");
        context.waitTicks(12);
        long finalDraws = context.computeOnClient(client -> PortalProjectiles.drawCount());
        context.waitTicks(6);
        if (context.computeOnClient(client -> PortalProjectiles.drawCount()) != finalDraws)
            throw new AssertionError("Render-only " + entityId + " cue did not expire");
        if (observedMotion) server.runCommand("kill @e[tag=csp_native_projectile_fixture]");
    }

    private static String projectilePose(Minecraft client, int id) {
        var entity = client.level.getEntity(id);
        return entity == null ? "removed" : entity.position() + " at velocity " + entity.getDeltaMovement();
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

    static void setFrame(TestServerContext server, PortalOpening opening) {
        var corner = opening.corner();
        int x = corner.getX(), y = corner.getY(), z = corner.getZ();
        String prefix = "execute in " + opening.dimension() + " run ";
        server.runCommand(prefix + "fill " + (x - 1) + " " + (y - 1) + " " + z + " "
                + (x + opening.width()) + " " + (y + opening.height()) + " " + z + " minecraft:obsidian");
        server.runCommand(prefix + "fill " + x + " " + y + " " + z + " "
                + (x + opening.width() - 1) + " " + (y + opening.height() - 1) + " " + z + " minecraft:air");
        server.runCommand(prefix + "setblock " + x + " " + y + " " + z + " minecraft:fire");
    }

    static void assertLink(Path folder, PortalOpening viewer, PortalOpening target) {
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

    static void verifyAperture(ClientGameTestContext context, PortalOpening viewer, String name) {
        verifyAperture(context, viewer, name, true);
    }

    static void verifyAperture(ClientGameTestContext context, PortalOpening viewer, String name, boolean unequal) {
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
        long source = context.computeOnClient(client -> PortalSeam.sourceDrawCount());
        long destination = context.computeOnClient(client -> PortalSeam.destinationDrawCount());
        long caps = context.computeOnClient(client -> PortalFrameCaps.drawCount());
        long complete = context.computeOnClient(client -> PreviewSession.frameCount());
        context.waitFor(client -> PreviewSession.isPreparedFor(client.level, viewer)
                && PreviewSession.frameCount() > complete
                && (!unequal || PortalSeam.sourceDrawCount() > source && PortalSeam.destinationDrawCount() > destination
                && PortalFrameCaps.drawCount() > caps), 220);
        context.waitTicks(10);
        context.runOnClient(client -> {
            var target = PreviewSession.activeTarget().target();
            var host = client.gameRenderer.mainRenderTarget();
            if (target.width != host.width || target.height != host.height) {
                throw new AssertionError("Portal target does not match full framebuffer resolution: "
                        + target.width + "x" + target.height + " vs " + host.width + "x" + host.height);
            }
            readCenter(client, active);
        });
        context.waitFor(client -> active.isDone(), 100);
        int changed = 0;
        for (int i = 0; i < active.join().length; i++)
            if (active.join()[i] != baseline.join()[i]) changed++;
        if (changed < 400) throw new AssertionError("Route did not draw in the local aperture: " + changed);
        PortalShowcaseCapture.still(context, name);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Actual {} portal changed {} center pixels in its own {}x{} opening",
                name, changed, viewer.width(), viewer.height());
    }

    private static void verifyMatchingFrameBridge(ClientGameTestContext context) {
        var opening = new PortalOpening("minecraft:the_nether", BlockPos.ZERO, Direction.Axis.X, 2, 3);
        var reflected = new PortalOpening("minecraft:the_nether", BlockPos.ZERO, Direction.Axis.Z, 2, 3);
        if (PortalFrameCaps.innerDirection(opening, new BlockPos(0, -1, 0)) != Direction.UP
                || PortalFrameCaps.innerDirection(opening, new BlockPos(-1, 0, 0)) != Direction.EAST
                || PortalFrameCaps.innerDirection(reflected, new BlockPos(0, 0, 2)) != Direction.NORTH
                || PortalFrameCaps.innerDirection(opening, new BlockPos(0, 3, 0)) != Direction.DOWN
                || PortalFrameCaps.innerDirection(opening, new BlockPos(-1, -1, 0)) != null
                || PortalFrameCaps.innerDirection(opening, new BlockPos(0, -1, 1)) != null)
            throw new AssertionError("The joining strip must follow only the existing opening's inner frame faces");
        var strip = PortalFrameCaps.bridgeDepth(1, 0.126f, 0.001f);
        var reverse = PortalFrameCaps.bridgeDepth(-1, 0.126f, 0.001f);
        if (Math.abs(strip.minDepth() + reverse.maxDepth() - 1) > 0.00001f
                || Math.abs(strip.maxDepth() + reverse.minDepth() - 1) > 0.00001f)
            throw new AssertionError("The center joint should be symmetric in both crossing directions");
        var result = new CompletableFuture<Integer>();
        context.runOnClient(client -> {
            var target = new PreviewTarget(256, 144);
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            // Looking down at the floor from the entrance puts the strip below the aperture.
            var eye = new Vec3(1, 2, -3);
            var projection = new Matrix4f().perspective((float) Math.toRadians(46), 256f / 144, 32, 0.05f, true)
                    .lookAt(1, 2, -3, 1, 0.5f, 0.5f, 0, 1, 0);
            var faces = java.util.List.of(
                    new PortalFrameCaps.InnerFace(new BlockPos(0, -1, 0), Direction.UP, 13, 0),
                    new PortalFrameCaps.InnerFace(new BlockPos(1, -1, 0), Direction.UP, 13, 0));
            var bridge = PortalFrameCaps.bridge(client, encoder, opening, faces, Vec3.ZERO, strip);
            if (bridge == null || !bridge.frameBridge()) throw new AssertionError("No matching frame terrain was built");
            target.drawUploaded(client, encoder, java.util.List.of(bridge), projection,
                    new Vector4f(0, 0, 1, -0.501f), eye);
            encoder.submit();
            Screenshot.takeScreenshot(target.target(), image -> {
                try (image) {
                    int background = image.getPixel(0, 0);
                    int changed = 0;
                    for (int y = 0; y < image.getHeight(); y++)
                        for (int x = 0; x < image.getWidth(); x++)
                            if (image.getPixel(x, y) != background) changed++;
                    if (image.getPixel(128, 72) != background || image.getPixel(248, 130) != background) changed = -1;
                    result.complete(changed);
                } finally {
                    target.close();
                }
            });
        });
        context.waitFor(client -> result.isDone(), 100);
        if (result.join() < 70 || result.join() > 3_000)
            throw new AssertionError("The native join should draw a narrow textured region, not cover the opening: " + result.join());
        LoggerFactory.getLogger("client_side_portals_test").info("Matching obsidian joint rendered {} native terrain pixels", result.join());
    }

    private static void verifySeamPixels(ClientGameTestContext context) {
        var result = new CompletableFuture<Integer>();
        context.runOnClient(client -> {
            var target = new PreviewTarget(256, 144);
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(target.target().getColorTexture(), new Vector4f(0.07f, 0.07f, 0.07f, 1),
                    target.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            var model = new Matrix4f().scale(0.55f, 0.47f, 1f).translate(-1, -1.5f, 0);
            var opening = new PortalOpening("minecraft:the_nether", BlockPos.ZERO, Direction.Axis.X, 2, 3);
            PortalSeam.draw(encoder, target.target(), model, opening, Vec3.ZERO, 0, 0, false);
            encoder.submit();
            Screenshot.takeScreenshot(target.target(), image -> {
                try (image) {
                    int plain = image.getPixel(0, 0);
                    int tinted = 0;
                    if (image.getPixel(128, 72) == plain && image.getPixel(8, 8) == plain) {
                        for (int y = 0; y < image.getHeight(); y++) {
                            for (int x = 0; x < image.getWidth(); x++) {
                                int color = image.getPixel(x, y);
                                int r = (color >>> 16) & 255, g = (color >>> 8) & 255, b = color & 255;
                                if (b > r + 4 && r > g + 4) tinted++;
                            }
                        }
                    }
                    result.complete(tinted);
                } finally {
                    target.close();
                }
            });
        });
        context.waitFor(client -> result.isDone(), 100);
        if (result.join() < 100 || result.join() > 6_000)
            throw new AssertionError("The purple rim must visibly tint the edge without filling the pane: " + result.join());
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Native seam pass colored {} edge GPU pixels without filling the center or outside", result.join());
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
