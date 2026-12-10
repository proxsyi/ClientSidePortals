package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.compat.iris.NativeArrivalPipelines;
import com.versyi.clientsideportals.transition.PortalTransitions;
import com.versyi.clientsideportals.transition.ArrivalBlendCheck;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;

/** Real Nether returns in Creative, zero-delay Survival, and timed Survival. */
@SuppressWarnings("UnstableApiUsage")
public final class CreativeReturnReadinessTest implements FabricClientGameTest {
    private static final String HOLD_SCENE = "clientSidePortals.testHoldCreativeArrivalScene";
    private static final String HOLD_LEVEL = "clientSidePortals.testHoldLevelReadiness";
    private static final String NETHER = "execute in minecraft:the_nether run ";
    private static final PortalOpening NETHER_OPENING =
            new PortalOpening("minecraft:the_nether", new BlockPos(4, 49, 4), Direction.Axis.X, 2, 3);

    private final java.util.List<AssertionError> instantFailures = new java.util.ArrayList<>();
    private static final boolean RESIDENCY = Boolean.getBoolean("clientSidePortals.testPortalResidency");
    private static final java.util.concurrent.atomic.AtomicReference<TurnWitness> TURN = new java.util.concurrent.atomic.AtomicReference<>();

    private static final class TurnWitness {
        final long before;
        volatile Boolean drew;
        TurnWitness(long before) { this.before = before; }
    }

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")
                || Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        ArrivalBlendCheck.verify();
        if (RESIDENCY) context.runOnClient(c -> {
            // Advertise the real QA distance in the initial local login packet.
            c.options.renderDistance().set(8);
            c.options.simulationDistance().set(8);
        });
        if (RESIDENCY) LevelRenderEvents.END_MAIN.register(render -> {
            var witness = TURN.get();
            var camera = render.levelState().cameraRenderState;
            if (witness == null || witness.drew != null || camera == null
                    || !camera.initialized || Math.abs(Math.abs(Mth.wrapDegrees(camera.yRot)) - 180) > 3) return;
            witness.drew = PreviewSession.frameCount() > witness.before;
        });
        String setting = "clientSidePortals.testSnapshotArrival";
        try {
            System.setProperty(setting, "true");
            if (InstantParityCapture.ENABLED) {
                context.runOnClient(client -> {
                    if (client.options.getSoundSourceVolume(net.minecraft.sounds.SoundSource.MASTER) != 0f)
                        throw new AssertionError("Instant parity fixture must be muted");
                    client.options.fovEffectScale().set(0d);
                    client.options.bobView().set(false);
                    client.options.framerateLimit().set(60);
                    if (ArrivalAtmosphereTrace.ENABLED) {
                        client.options.weatherRadius().set(10);
                        client.options.cloudStatus().set(net.minecraft.client.CloudStatus.OFF);
                    }
                });
                instantCheck(() -> runFixture(context, true, true, false));
                instantCheck(() -> runFixture(context, false, true, false));
                if (!instantFailures.isEmpty()) {
                    var aggregate = new AssertionError(instantFailures.size() + " instant diagnostic cohort(s) failed");
                    instantFailures.forEach(aggregate::addSuppressed);
                    throw aggregate;
                }
                return;
            }
            if (Boolean.getBoolean("clientSidePortals.testTimedArrivalOnly")) {
                runFixture(context, false, true, true);
                return;
            }
            if (RESIDENCY) {
                runFixture(context, false, true, true);
                return;
            }
            runFixture(context, true, true, false);
            if (Boolean.getBoolean("clientSidePortals.arrivalReplayIsolationOnly")
                    || Boolean.getBoolean("clientSidePortals.testTurnbackOnly")) return;
            runFixture(context, false, true, false);
            runFixture(context, false, true, true);
            System.setProperty(setting, "false");
            runFixture(context, true, false, false);
        } finally {
            System.clearProperty(setting);
        }
    }

    private void instantCheck(Runnable probe) {
        try { probe.run(); }
        catch (AssertionError result) {
            instantFailures.add(result);
            LoggerFactory.getLogger("client_side_portals_test").error("Instant cohort failed", result);
        }
    }

    private void runFixture(ClientGameTestContext context, boolean creative, boolean snapshotEnabled, boolean timedReturn) {
        try (var game = context.worldBuilder().create();
             var replay = prepareFixture(context, game, creative && snapshotEnabled
                     && Boolean.getBoolean("clientSidePortals.arrivalReplayIsolationOnly"))) {
            var server = game.getServer();
            context.runOnClient(client -> IrisRouteFixture.verify());
            long firstCommit = context.computeOnClient(client -> PortalTransitions.instantCommitCount());
            long firstFallback = context.computeOnClient(client -> PortalTransitions.instantFallbackCount());
            long firstBreak = context.computeOnClient(client -> PortalTransitions.revealFrameCount());
            long firstTimedPixels = context.computeOnClient(client -> PortalTransitions.survivalPixelFadeFrameCount());
            long coldSurvival = context.computeOnClient(client -> PortalTransitions.survivalNativeFallbackCount());
            if (!creative) {
                server.runCommand("gamerule minecraft:players_nether_portal_default_delay " + (timedReturn ? 20 : 0));
                server.runCommand("gamemode survival @a");
            } else server.runCommand("gamemode creative @a");
            if (InstantParityCapture.ENABLED && !ArrivalAtmosphereTrace.ENABLED)
                instantCheck(() -> InstantTurnCapture.verifyUnknown(context, server,
                        new PortalOpening("minecraft:overworld", new BlockPos(39, 81, 4), Direction.Axis.X, 2, 3)));
            if (Boolean.getBoolean("clientSidePortals.testApproachWarmFixture")) {
                // This fixture exercises a separate case: normal approach lead time.
                // It is never substituted for the cold no-delay gate.
                long approachTime = System.nanoTime() + 650_000_000L;
                context.waitFor(c -> System.nanoTime() >= approachTime, 160);
            }
            if (RESIDENCY) {
                // Match the loaded column count seen in the player's eight-chunk configuration.
                // This wait is outside the portal, before staging or crossing; it never pads look-back.
                context.waitFor(c -> c.player != null && loadedFixtureColumns(c) >= 260, 360);
            }
            long entered = context.computeOnClient(client -> NetherSnapshots.usedEntrySnapshots());
            long afterRevealWrites = Boolean.getBoolean("clientSidePortals.testDeferredPortalWrite")
                    ? context.computeOnClient(c -> NetherSnapshots.deferredWritesAfterReveal()) : 0;
            server.runCommand("tp @a 39.5 81 4.5 180 0");
            context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.NETHER)
                    && client.player != null && client.player.isCreative() == creative && client.gui.screen() == null
                    && client.level.getBlockState(NETHER_OPENING.corner()).is(Blocks.NETHER_PORTAL), 240);
            if (Boolean.getBoolean("clientSidePortals.testTurnbackOnly"))
                verifyTurnback(context, server, NETHER, "4.5 49 7.5", NETHER_OPENING);
            if (RESIDENCY) {
                if (context.computeOnClient(c -> NetherSnapshots.usedEntrySnapshots()) <= entered)
                    throw new AssertionError("Timed entry did not reuse the contact snapshot");
                int captured = context.computeOnClient(c -> NetherSnapshots.lastEntrySnapshotColumns());
                if (captured < 260)
                    throw new AssertionError("Entry snapshot only captured " + captured + " columns at QA distance");
                if (Boolean.getBoolean("clientSidePortals.testDeferredPortalWrite")) {
                    var cache = context.computeOnClient(client -> PortalCacheScope.current(client).directory());
                    var persisted = NetherSnapshots.fileFor(cache, NETHER_OPENING);
                    context.waitFor(client -> Files.isRegularFile(persisted), 70);
                    if (context.computeOnClient(c -> NetherSnapshots.deferredWritesAfterReveal()) != afterRevealWrites + 1)
                        throw new AssertionError("The cache did not commit by the visible and quiet gate");
                    LoggerFactory.getLogger("client_side_portals_test")
                            .info("Deferred Nether snapshot verified on disk after immediate return view");
                }
                verifyResidency(context, server);
                return;
            }
            var cache = context.computeOnClient(client -> PortalCacheScope.current(client).directory());
            context.waitFor(client -> Files.isRegularFile(NetherSnapshots.fileFor(cache, NETHER_OPENING)), 120);
            if (replay != null) replay.updateLiveAfterDeparting(server, cache, NETHER_OPENING);
            if (context.computeOnClient(client -> PortalTransitions.instantCommitCount()) != firstCommit + (timedReturn ? 0 : 1)
                    || context.computeOnClient(client -> PortalTransitions.instantFallbackCount()) != firstFallback + (timedReturn ? 0 : 1)
                    || context.computeOnClient(client -> PortalTransitions.survivalNativeFallbackCount()) != coldSurvival + (timedReturn ? 1 : 0)
                    || context.computeOnClient(client -> PortalTransitions.revealFrameCount()) != firstBreak
                    || context.computeOnClient(client -> PortalTransitions.survivalPixelFadeFrameCount()) != firstTimedPixels) {
                throw new AssertionError("Uncached crossing did not use the unanimated native fallback");
            }
            if (Boolean.getBoolean("clientSidePortals.testTurnbackOnly")) {
                // The QA report shows the return to the Overworld. Wait for the
                // ordinary cooldown in the real Nether before the measured turn.
                server.runCommand(NETHER + "tp @a 4.5 49 7.5 0 0");
                context.waitFor(c -> c.player != null && c.player.getZ() > 7.4, 30);
                context.waitTicks(320);
                server.runCommand(NETHER + "tp @a 4.5 49 4.5 180 0");
                var overworldOpening = new PortalOpening("minecraft:overworld",
                        new BlockPos(39, 81, 4), Direction.Axis.X, 2, 3);
                context.waitFor(c -> c.level != null && c.level.dimension().equals(Level.OVERWORLD)
                        && c.player != null && c.gui.screen() == null
                        && c.level.getBlockState(overworldOpening.corner()).is(Blocks.NETHER_PORTAL), 240);
                verifyTurnback(context, server, "", "39.5 81 7.5", overworldOpening);
                return;
            }
            if (replay == null) game.getConnection().waitForChunksRender();
            // Fabric's generic checkpoint waits for a full nominal square of FULL
            // chunks. At the QA render distance, unclipped corners need not arrive.
            // The focused control instead waits for the actual camera, geometry and preview.
            server.runCommand(NETHER + "tp @a 4.5 49 7.5 180 0");
            context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.NETHER)
                    && (replay == null || focusedNetherPocketReady(client))
                    && PreviewSession.isPreparedFor(client.level, NETHER_OPENING)
                    && PreviewSession.activeTarget() != null, 180);
            // Let the real portal cooldown expire while facing the opening and warming its view.
            context.waitTicks(320);

            if (timedReturn) {
                server.runCommand("gamerule minecraft:players_nether_portal_default_delay 20");
                // Align half a block outside the lit opening; forward input enters it.
                server.runCommand(NETHER + "tp @a 4.5 49 5.075 180 0");
                context.waitFor(client -> client.player.getZ() > 5.03 && client.player.getZ() < 5.1, 30);
            }

            long committed = context.computeOnClient(client -> PortalTransitions.instantCommitCount());
            long gpuCopied = context.computeOnClient(client -> PortalTransitions.instantPreviewCommitCount());
            long completed = context.computeOnClient(client -> PortalTransitions.completedCount());
            long breakFrames = context.computeOnClient(client -> PortalTransitions.revealFrameCount());
            long sampled = context.computeOnClient(client -> PortalTransitions.sampledFrameCount());
            long fallback = context.computeOnClient(client -> PortalTransitions.instantFallbackCount());
            long previewFrames = context.computeOnClient(client -> PortalTransitions.instantPreviewFrameCount());
            long blendFrames = context.computeOnClient(client -> PortalTransitions.instantPreviewBlendCount());
            long hudHold = context.computeOnClient(client -> PortalTransitions.deferredHudCoverFrameCount());
            long sceneHold = context.computeOnClient(client -> PortalTransitions.instantWaitingForSceneFrameCount());
            long snapshotFrames = context.computeOnClient(client -> PortalTransitions.snapshotFrameCount());
            long earlyInput = context.computeOnClient(client -> PortalTransitions.earlySnapshotInputCount());
            long statusFrames = context.computeOnClient(client -> PortalTransitions.survivalBackgroundCueFrameCount());
            long survivalBlends = context.computeOnClient(c -> PortalTransitions.survivalTerrainBlendFrameCount());
            long nativeScreenFrames = context.computeOnClient(client -> PortalTransitions.survivalSnapshotLoadingFrameCount());
            try {
                System.setProperty(HOLD_SCENE, "true");
                if (snapshotEnabled) System.setProperty("clientSidePortals.testHoldArrivalSectionCallback", "true");
                if (timedReturn) {
                    System.setProperty(HOLD_LEVEL, "true");
                    context.getInput().holdKeyFor(options -> options.keyUp, 6);
                    context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.OVERWORLD)
                            && client.gui.screen() instanceof LevelLoadingScreen
                            && PortalTransitions.survivalSnapshotLoadingFrameCount() > nativeScreenFrames, 120);
                    if (context.computeOnClient(c -> PortalTransitions.survivalPixelFadeFrameCount()) <= firstTimedPixels)
                        throw new AssertionError("Timed veil did not start peeling at dimension switch");
                    PortalShowcaseCapture.clip(context, "survival-pullaway-before-live", 8, 1);
                    PortalShowcaseCapture.still(context, "survival-committed-snapshot-loading");
                    System.clearProperty(HOLD_LEVEL);
                } else server.runCommand(NETHER + "tp @a 4.5 49 4.5 180 0");
                context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.OVERWORLD)
                        && client.player != null && client.player.isCreative() == creative && client.gui.screen() == null
                        && PortalTransitions.instantCommitCount() == committed + (timedReturn ? 0 : 1), 240);
                if (!snapshotEnabled) {
                    if (context.computeOnClient(c -> PortalTransitions.snapshotFrameCount()) != snapshotFrames
                            || context.computeOnClient(c -> PortalTransitions.earlySnapshotInputCount()) != earlyInput
                            || context.computeOnClient(c -> PortalTransitions.instantPreviewCommitCount()) != gpuCopied
                            || context.computeOnClient(c -> PortalTransitions.instantFallbackCount()) != fallback + 1) {
                        throw new AssertionError("Disabled arrival did not preserve native loading");
                    }
                    return;
                }
                if (context.computeOnClient(c -> PortalTransitions.instantPreviewCommitCount()) != gpuCopied + (timedReturn ? 0 : 1)
                        || context.computeOnClient(c -> PortalTransitions.instantFallbackCount()) != fallback) {
                    throw new AssertionError("Prepared instant route never committed the matched GPU preview: " + creative);
                }
                context.waitFor(client -> PortalTransitions.instantWaitingForSceneFrameCount() > sceneHold
                        && PortalTransitions.deferredHudCoverFrameCount() > hudHold
                        && (timedReturn ? PortalTransitions.snapshotFrameCount() > snapshotFrames
                                : PortalTransitions.instantPreviewFrameCount() > previewFrames), 50);
                if (context.computeOnClient(c -> PortalTransitions.instantPreviewBlendCount()) != blendFrames
                        || context.computeOnClient(c -> PortalTransitions.survivalTerrainBlendFrameCount()) != survivalBlends)
                    throw new AssertionError("Snapshot terrain faded before the live scene was ready");
                if (Boolean.getBoolean("clientSidePortals.probeIrisArrivalRawPipeline"))
                    context.waitFor(client -> NativeArrivalPipelines.testedSkyAndTerrain(), 40);
                var arrival = context.computeOnClient(client -> client.player.position());
                long movingFrames = context.computeOnClient(client -> PortalTransitions.movingSnapshotFrameCount());
                long movingWithEffects = context.computeOnClient(client -> PortalTransitions.movingTransformedSnapshotFrameCount());
                context.getInput().holdKeyFor(options -> options.keyDown, 4);
                context.waitFor(client -> client.player.position().distanceToSqr(arrival) > 0.0075, 15);
                context.waitFor(client -> PortalTransitions.movingSnapshotFrameCount() > movingFrames, 10);
                if (replay != null) {
                    context.waitFor(client -> PortalTransitions.movingTransformedSnapshotFrameCount() > movingWithEffects, 10);
                    LoggerFactory.getLogger("client_side_portals_test").info(
                            "Moving snapshot drew using the live projection with camera effects, not the raw camera projection");
                }
                if (context.computeOnClient(client -> PortalTransitions.snapshotFrameCount()) <= snapshotFrames
                        || context.computeOnClient(client -> PortalTransitions.earlySnapshotInputCount()) <= earlyInput
                        || context.computeOnClient(client -> PortalTransitions.instantPreviewBlendCount()) != blendFrames) {
                    throw new AssertionError("Snapshot did not follow actual player motion before live terrain was ready");
                }
                PortalShowcaseCapture.still(context, timedReturn ? "timed-survival-held-preview"
                        : creative ? "instant-creative-held-preview" : "instant-survival-held-preview");
                if (InstantParityCapture.ENABLED) {
                    String label = creative ? "instant-creative" : "instant-zero-delay-survival";
                    instantCheck(() -> {
                        // The preceding ordinary fixture already proves early player movement.
                        // Lock a literal same-world pose outside reverse aperture collision.
                        server.runCommand("tp @a 39.5 81 7.0 -90 0");
                        context.waitFor(c -> c.player != null
                                && Math.abs(c.player.getZ() - 7.0) < .001
                                && Math.abs(Mth.wrapDegrees(c.player.getYRot() + 90)) < .1f, 40);
                        var capture = context.computeOnClient(c -> InstantParityCapture.start(c, label, completed));
                        try {
                            capture.awaitHeld(context);
                            System.clearProperty(HOLD_SCENE);
                            System.clearProperty("clientSidePortals.testHoldArrivalSectionCallback");
                            capture.verify(context);
                        } finally {
                            capture.disarm();
                        }
                    });
                }
                if (timedReturn) {
                    // After proving real movement, choose a stable camera on the other side of
                    // the frame for GPU review, so the reverse portal cannot cover the new props.
                    server.runCommand("tp @a 40.15 81 2.8 180 0");
                    context.waitFor(client -> client.player.getZ() < 3
                            && Math.abs(client.player.getX() - 40.15) < 0.1, 15);
                    long changedBlocks = context.computeOnClient(client -> PortalTransitions.nearbyBlockArrivalCount());
                    long newEntities = context.computeOnClient(client -> PortalTransitions.nearbyEntityArrivalCount());
                    server.runCommand("fill 39 81 0 39 83 0 minecraft:emerald_block");
                    server.runCommand("summon minecraft:slime 40.65 81 0.5 {Size:1,NoAI:1b,NoGravity:1b}");
                    context.waitFor(client -> PortalTransitions.nearbyBlockArrivalCount() > changedBlocks
                            && PortalTransitions.nearbyEntityArrivalCount() > newEntities, 20);
                    context.waitFor(client -> PortalTransitions.survivalBackgroundCueFrameCount() > statusFrames, 25);
                    if (context.computeOnClient(client -> PortalTransitions.completedCount()) != completed)
                        throw new AssertionError("Snapshot retired before the newly arrived block and entity could fade");
                    LoggerFactory.getLogger("client_side_portals_test").info(
                            "Snapshot held through late nearby live block update and entity arrival");
                }
            } finally {
                System.clearProperty(HOLD_SCENE);
                System.clearProperty(HOLD_LEVEL);
                System.clearProperty("clientSidePortals.testHoldArrivalSectionCallback");
            }
            if (timedReturn) PortalShowcaseCapture.clip(context, "late-live-objects-fade", 16, 1);
            context.waitFor(client -> !(client.gui.screen() instanceof LevelLoadingScreen)
                    && PortalTransitions.completedCount() == completed + 1
                    && (timedReturn || PortalTransitions.instantPreviewBlendCount() > blendFrames), 120);
            long timedFrames = context.computeOnClient(client -> PortalTransitions.survivalPixelFadeFrameCount())
                    - firstTimedPixels;
            if (timedReturn ? timedFrames < 2 : timedFrames != 0) {
                throw new AssertionError("Only a timed crossing should peel the translucent veil before live readiness; counted "
                        + timedFrames + " timed frames");
            }
            if (timedReturn) {
                if (context.computeOnClient(c -> PortalTransitions.survivalTerrainBlendFrameCount()) <= survivalBlends)
                    throw new AssertionError("Timed arrival did not fade into live terrain independently of its veil");
                var timing = context.computeOnClient(client -> PortalTransitions.lastSurvivalArrivalTiming());
                if (timing == null || timing.poseMs() > timing.inputMs()
                        || timing.inputMs() > timing.blendMs() || timing.blendMs() > timing.finishedMs()) {
                    throw new AssertionError("Invalid committed Survival handoff timing: " + timing);
                }
                LoggerFactory.getLogger("client_side_portals_test").info("Survival committed loading timing: {}", timing);
            }
            if (context.computeOnClient(c -> PortalTransitions.revealFrameCount()) != breakFrames
                    || context.computeOnClient(c -> PortalTransitions.sampledFrameCount()) != sampled)
                throw new AssertionError("Snapshot arrival used the legacy animation or CPU tile readback");
            if (replay != null) replay.verifyAfterReturn(context, server);
            if (InstantParityCapture.ENABLED && !ArrivalAtmosphereTrace.ENABLED) {
                var opening = new PortalOpening("minecraft:overworld", new BlockPos(39, 81, 4), Direction.Axis.X, 2, 3);
                instantCheck(() -> InstantTurnCapture.verifyConfirmed(context, server, opening, false));
                instantCheck(() -> InstantTurnCapture.verifyConfirmed(context, server, opening, true));
            }
            if (snapshotEnabled) PortalShowcaseCapture.still(context, timedReturn ? "timed-survival-live"
                    : creative ? "instant-creative-live" : "instant-survival-live");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "{} Nether return passed with snapshot arrival {}: movement and handoff, no legacy tile readback",
                    timedReturn ? "Timed Survival" : creative ? "Instant Creative" : "Zero-delay Survival",
                    snapshotEnabled ? "enabled" : "disabled");
        }
    }

    private static boolean focusedNetherPocketReady(net.minecraft.client.Minecraft client) {
        // Both the return opening and the backed-up player position are in chunk (0, 0).
        return client.player != null && client.player.isCreative() && !client.player.isSpectator()
                && client.gui.screen() == null && client.level.hasChunk(0, 0)
                && client.player.position().distanceToSqr(4.5, 49, 7.5) < 1e-6
                && Math.abs(Mth.wrapDegrees(client.player.getYRot() - 180)) < 1e-4
                && Math.abs(client.player.getXRot()) < 1e-4
                && client.level.getBlockState(new BlockPos(4, 48, 7)).is(Blocks.OBSIDIAN)
                && PortalOpening.at(client.level, NETHER_OPENING.corner()).filter(NETHER_OPENING::equals).isPresent();
    }

    private static void verifyTurnback(ClientGameTestContext context, TestServerContext server,
                                       String commandPrefix, String pose, PortalOpening opening) {
        server.runCommand(commandPrefix + "tp @a " + pose + " 0 0");
        context.waitFor(c -> c.player != null && c.player.getZ() > 7.4 && Math.abs(c.player.getYRot()) < 1, 30);
        long framesAway = context.computeOnClient(c -> PreviewSession.frameCount());
        // Turn on the next client callback, without a server round trip or a timed wait.
        if (context.computeOnClient(c -> PreviewSession.frameCount()) != framesAway)
            throw new AssertionError("Offscreen return preview submitted a draw");
        long fallbacks = context.computeOnClient(c -> PreviewSession.firstVisibleFallbackFrames());
        if (RESIDENCY) {
            turnOnFirstRenderedFrame(context, framesAway);
        } else {
            context.runOnClient(c -> c.player.setYRot(180));
            context.waitFor(c -> PreviewSession.frameCount() > framesAway, 4);
        }
        if (context.computeOnClient(c -> PreviewSession.firstVisibleFallbackFrames()) != fallbacks)
            throw new AssertionError("A visible turn-back frame exposed the vanilla portal before exact terrain");
        org.slf4j.LoggerFactory.getLogger("client_side_portals_test")
                .info("Immediate turn-back in {}: first visible aperture drew without vanilla fallback", opening.dimension());
        PortalShowcaseCapture.still(context, opening.dimension().endsWith("the_nether")
                ? "turnback-in-nether" : "turnback-in-overworld");
    }

    private static void verifyResidency(ClientGameTestContext context, TestServerContext server) {
        var scene = context.computeOnClient(c -> PreviewSession.confirmedInstance(c.level, NETHER_OPENING));
        if (scene == null) throw new AssertionError("Newly crossed portal has no confirmed scene");
        server.runCommand(NETHER + "tp @a 4.5 49 7.5 0 0");
        context.waitFor(c -> c.player != null && Math.abs(c.player.getYRot()) < 1, 30);
        long draws = context.computeOnClient(c -> PreviewSession.frameCount());
        context.waitTicks(45);
        if (context.computeOnClient(c -> PreviewSession.frameCount()) != draws
                || context.computeOnClient(c -> PreviewSession.confirmedInstance(c.level, NETHER_OPENING)) != scene)
            throw new AssertionError("Looking away drew or discarded the resident portal snapshot");
        turnOnFirstRenderedFrame(context, draws);
        server.runCommand(NETHER + "tp @a 4.5 49 38.5 0 0");
        context.waitFor(c -> c.player != null && c.player.getZ() > 37
                && PreviewSession.confirmedInstance(c.level, NETHER_OPENING) == null, 40);
        LoggerFactory.getLogger("client_side_portals_test")
                .info("Contact snapshot persisted offscreen, drew on first return frame, and released beyond range");
    }

    private static void turnOnFirstRenderedFrame(ClientGameTestContext context, long before) {
        var witness = new TurnWitness(before);
        try {
            context.runOnClient(c -> {
                TURN.set(witness);
                c.player.setYRot(180);
            });
            context.waitFor(c -> witness.drew != null, 10);
            if (!Boolean.TRUE.equals(witness.drew))
                throw new AssertionError("The first camera frame toward a resident portal did not composite it");
        } finally {
            TURN.set(null);
        }
    }

    private static int loadedFixtureColumns(net.minecraft.client.Minecraft client) {
        var center = client.player.chunkPosition();
        int loaded = 0;
        for (int x = center.x() - 8; x <= center.x() + 8; x++)
            for (int z = center.z() - 8; z <= center.z() + 8; z++)
                if (client.level.getChunkSource().hasChunk(x, z)) loaded++;
        return loaded;
    }

    private static ArrivalReplayIsolationCheck prepareFixture(ClientGameTestContext context,
                                                              TestSingleplayerContext game, boolean checkReplay) {
        if (RESIDENCY) {
            // Vanilla's view distance has clipped corners, so Fabric's nominal
            // full-square render wait never finishes at 8. Independently assert
            // the required 260 actual columns above at the source portal.
            context.waitFor(c -> c.player != null && c.level != null && c.gui.screen() == null
                    && c.level.getChunkSource().hasChunk(c.player.chunkPosition().x(), c.player.chunkPosition().z()), 120);
        } else {
            game.getConnection().waitForChunksRender();
        }
        var server = game.getServer();
        buildPortals(context, server);
        return checkReplay ? ArrivalReplayIsolationCheck.prepare(context, server) : null;
    }

    private static void buildPortals(ClientGameTestContext context, TestServerContext server) {
        server.runCommand("forceload add -16 -16 48 32");
        server.runCommand(NETHER + "forceload add -16 -16 16 16");
        context.waitTicks(32);
        server.runCommand("fill 28 81 -12 50 89 12 minecraft:air");
        server.runCommand("fill 28 80 -12 50 80 12 minecraft:stone");
        server.runCommand("fill 32 81 -6 48 83 -6 minecraft:blue_concrete");
        server.runCommand("fill 32 84 -6 48 88 -6 minecraft:red_concrete");
        if (InstantParityCapture.ENABLED) {
            // +X points beside the reverse aperture. Fixed-width opposed
            // landmarks isolate offcenter projection without masking that
            // aperture or confusing its legitimate live image for a pop.
            server.runCommand("fill 46 81 -9 46 88 6 minecraft:cyan_concrete");
            server.runCommand("fill 46 81 7 46 88 12 minecraft:yellow_concrete");
        }
        server.runCommand("fill 38 80 4 41 84 4 minecraft:obsidian");
        server.runCommand("fill 39 81 4 40 83 4 minecraft:air");
        server.runCommand("setblock 39 81 4 minecraft:fire");
        server.runCommand(NETHER + "fill 0 49 -3 11 56 9 minecraft:air");
        server.runCommand(NETHER + "fill 0 48 -3 11 48 9 minecraft:obsidian");
        server.runCommand(NETHER + "fill 3 48 4 6 52 4 minecraft:obsidian");
        server.runCommand(NETHER + "fill 4 49 4 5 51 4 minecraft:air");
        if (InstantParityCapture.ENABLED) {
            server.runCommand(NETHER + "fill 0 49 -3 11 54 -3 minecraft:cyan_concrete");
            server.runCommand(NETHER + "fill 0 49 9 11 54 9 minecraft:cyan_concrete");
        }
        server.runCommand(NETHER + "setblock 4 49 4 minecraft:fire");
        if (ArrivalAtmosphereTrace.ENABLED) {
            server.runCommand("gamerule minecraft:advance_time false");
            server.runCommand("gamerule minecraft:advance_weather false");
            server.runCommand("time set " + ArrivalAtmosphereTrace.CLOCK);
            server.runCommand("weather " + (ArrivalAtmosphereTrace.WET ? "rain" : "clear"));
            server.runCommand("fillbiome 22 64 -12 53 111 12 minecraft:plains");
            if (ArrivalAtmosphereTrace.WET) {
                // Camera is at z=7, facing +X. Both fixed landmark rays stay
                // beneath this high roof; the outdoor gold target at z>=10
                // remains exposed and provides a disjoint rain witness.
                server.runCommand("fill 39 92 4 46 92 9 minecraft:glass");
            }
        }
        server.runCommand("tp @a 39.5 81 7.5 180 0");
        if (ArrivalAtmosphereTrace.ENABLED)
            context.waitFor(ArrivalAtmosphereTrace::entryControlsReady, 180);
        context.waitFor(client -> client.level != null
                && client.level.getBlockState(new BlockPos(39, 81, 4)).is(Blocks.NETHER_PORTAL), 120);
    }
}
