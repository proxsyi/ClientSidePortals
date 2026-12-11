package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.transition.PortalTransitions;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.WinScreen;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

@SuppressWarnings("UnstableApiUsage")
public final class EndRouteTest implements FabricClientGameTest {
    private static final String HOLD_ARRIVAL = "clientSidePortals.testHoldCreativeArrivalScene";
    private static final String END_EXECUTE = "execute in minecraft:the_end run ";
    private static final boolean NATURAL_LOADING_WITNESS = Boolean.getBoolean(
            "clientSidePortals.testNaturalEndForegroundWitness");

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")) return;
        if (Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0 && !PortalShowcaseCapture.enabled()) return;
        boolean heldArrival = Boolean.getBoolean("clientSidePortals.testEndHeldArrival");
        if (NATURAL_LOADING_WITNESS && heldArrival)
            throw new AssertionError("Natural End witness cannot be combined with the forced hold fixture");
        int oldDistance = context.computeOnClient(client -> client.options.renderDistance().get());
        boolean oldBob = context.computeOnClient(client -> client.options.bobView().get());
        context.runOnClient(client -> {
            client.options.renderDistance().set(8);
            client.options.bobView().set(false);
            client.gui.hud.toggle();
        });
        try (var game = context.worldBuilder().create()) {
            // Require a playable local scene rather than every Sodium section
            // in the advertised eight-chunk startup radius.
            context.waitFor(client -> client.level != null && client.player != null
                    && client.gui.screen() == null && client.level.hasChunk(0, 0), 240);
            var server = game.getServer();
            context.runOnClient(client -> IrisRouteFixture.verify());
            var dir = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT)
                    .resolve("client-side-portals").resolve("end-routes"));
            server.runCommand("fill 2 79 2 8 79 8 minecraft:stone");
            server.runCommand("forceload add -80 -16 79 111");
            context.waitFor(client -> client.level != null && client.level.hasChunk(-4, 5)
                    && client.level.hasChunk(3, 5), 240);
            // A broad return needs a continuous floor and distant terrain, not just
            // a changed center pixel. Cover more than a small foreground cluster.
            server.runCommand("fill -64 74 0 63 74 95 minecraft:stone");
            server.runCommand("fill -52 75 54 55 96 54 minecraft:lime_concrete");
            server.runCommand("fill -48 75 86 51 105 86 minecraft:red_concrete");
            server.runCommand("tp @a 7.5 80 7.5");
            server.runCommand("spawnpoint @a 7 80 7 0 0");
            server.runCommand("fill 13 80 8 19 84 12 minecraft:stone hollow");
            server.runCommand("setblock 15 81 10 minecraft:glowstone");
            server.runCommand("fillbiome 12 80 8 19 87 12 minecraft:swamp");
            server.runCommand("fill 3 80 3 5 80 5 minecraft:end_portal");
            context.waitFor(client -> client.level != null && client.level.getBlockState(new BlockPos(4, 80, 4))
                    .is(Blocks.END_PORTAL), 300);
            server.runCommand("execute in minecraft:the_end run forceload add 96 -16 111 15");
            context.waitTicks(28);
            server.runCommand("execute in minecraft:the_end run fill 97 49 -4 100 57 4 minecraft:air");
            server.runCommand("execute in minecraft:the_end run fill 96 48 -4 96 53 4 minecraft:red_concrete");
            server.runCommand("execute in minecraft:the_end run fill 96 51 -4 96 53 4 minecraft:lime_concrete");
            server.runCommand("execute in minecraft:the_end run fill 96 48 -4 96 53 -1 minecraft:blue_concrete");
            server.runCommand("fill 6 81 8 10 86 11 minecraft:air");
            server.runCommand("fill 6 80 12 10 86 12 minecraft:cyan_concrete");
            long initialCaptures = EndSnapshotCapture.completedCount();
            long coldCommits = PortalTransitions.endSnapshotCommitCount();
            var entrance = context.computeOnClient(client -> EndPortalPatch.at(client.level, new BlockPos(4, 80, 4)).orElseThrow());
            if (NATURAL_LOADING_WITNESS) EndLoadingWitness.begin(Level.END);
            try {
                server.runCommand("tp @a 4.5 80 4.5 0 -20");
                context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.END), 400);
                context.waitFor(client -> EndSnapshotCapture.completedCount() > initialCaptures, 400);
            } finally {
                if (NATURAL_LOADING_WITNESS) EndLoadingWitness.finish("Cold End entrance control");
            }
            if ((heldArrival || NATURAL_LOADING_WITNESS) && PortalTransitions.endSnapshotCommitCount() != coldCommits)
                throw new AssertionError("An unvisited End entrance retained an invented destination");
            var endRoute = assertRoute(dir, entrance, "minecraft:the_end", 9);
            assertArrivalAim(entrance, endRoute);
            if (endRoute.facingRule() == null || endRoute.facingRule().yawOffset() != null
                    || !Float.valueOf(0f).equals(endRoute.facingRule().pitchOffset())
                    || endRoute.yaw() != 90 || endRoute.pitch() != -20)
                throw new AssertionError("Observed End entrance did not carry native yaw/pitch policy: " + endRoute);
            // A real downward arrival must remain downward; correcting the
            // source-side peek is not license to substitute a horizon camera.
            assertArrivalAim(entrance, new SnapshotRegion.EndArrival(
                    endRoute.region(), endRoute.position(), endRoute.yaw(), 64.5f));
            context.runOnClient(client -> {
                var eye = endRoute.position().add(0, client.player.getEyeHeight(), 0);
                var liveAtmosphere = SnapshotAtmosphere.capture(client.level, eye);
                var liveLighting = SnapshotLighting.capture(client.level, eye);
                var savedAtmosphere = endRoute.region().atmosphere();
                var savedLighting = endRoute.region().lighting();
                var legacyAtmosphere = SnapshotAtmosphere.legacy("minecraft:the_end");
                var legacyLighting = SnapshotLighting.read(new CompoundTag(), "minecraft:the_end");
                if (savedAtmosphere.skybox() != Skybox.END || !sameAtmosphere(savedAtmosphere, liveAtmosphere)
                        || !sameAtmosphere(legacyAtmosphere, liveAtmosphere)) {
                    throw new AssertionError("End destination sky and fog differ from the live vanilla End: saved="
                            + savedAtmosphere + ", legacy=" + legacyAtmosphere + ", live=" + liveAtmosphere);
                }
                if (!sameLighting(liveLighting, savedLighting) || !sameLighting(liveLighting, legacyLighting)) {
                    throw new AssertionError("End destination lightmap differs from the live vanilla End: saved="
                            + savedLighting + ", legacy=" + legacyLighting + ", live=" + liveLighting);
                }
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "End route native sky, world fog and lighting inputs match live Minecraft (fresh and legacy)");
            });
            server.runCommand("gamemode creative @a");
            server.runCommand("execute in minecraft:the_end run forceload add 96 0 111 15");
            server.runCommand("execute in minecraft:the_end run tp @a 107.5 91 6.5");
            context.waitFor(client -> client.player != null && client.player.getX() > 106
                    && client.level.dimension().equals(Level.END) && client.level.hasChunk(6, 0), 240);
            server.runCommand("execute in minecraft:the_end run fill 100 89 0 108 89 7 minecraft:stone");
            server.runCommand("execute in minecraft:the_end run fill 102 90 1 104 90 3 minecraft:end_portal");
            server.runCommand("execute in minecraft:the_end run setblock 103 90 2 minecraft:bedrock");
            context.waitFor(client -> client.level.getBlockState(new BlockPos(103, 90, 2)).is(Blocks.BEDROCK)
                    && client.level.getBlockState(new BlockPos(102, 90, 1)).is(Blocks.END_PORTAL), 200);
            var exit = context.computeOnClient(client -> EndPortalPatch.at(client.level, new BlockPos(102, 90, 1)).orElseThrow());
            if (heldArrival) server.runOnServer(instance -> instance.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
            else context.waitTicks(310); // Let the native arrival cooldown expire.
            long previous = EndSnapshotCapture.completedCount();
            server.runCommand("execute in minecraft:the_end run tp @a 102.5 90 1.5");
            context.waitFor(client -> client.gui.screen() instanceof WinScreen
                    || client.level != null && client.level.dimension().equals(Level.OVERWORLD), 400);
            if ((heldArrival || NATURAL_LOADING_WITNESS) && !context.computeOnClient(client -> client.gui.screen() instanceof WinScreen))
                throw new AssertionError("The first native End exit credits were bypassed");
            context.runOnClient(client -> {
                if (client.gui.screen() instanceof WinScreen credits) credits.onClose();
            });
            context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.OVERWORLD), 400);
            if ((heldArrival || NATURAL_LOADING_WITNESS) && PortalTransitions.endSnapshotCommitCount() != coldCommits)
                throw new AssertionError("The first credits exit should not use an unwitnessed arrival lease");
            context.waitFor(client -> EndSnapshotCapture.completedCount() > previous, 400);
            var returnRoute = assertRoute(dir, exit, "minecraft:overworld", 8);
            assertArrivalAim(exit, returnRoute);
            if (returnRoute.facingRule() == null || returnRoute.facingRule().yawOffset() != null
                    || returnRoute.facingRule().pitchOffset() != null)
                throw new AssertionError("Observed End exit did not carry an absolute spawn orientation");
            if (returnRoute.position().distanceToSqr(7.5, 80.0, 7.5) > 16) {
                throw new AssertionError("End return did not record the new player spawn: " + returnRoute.position());
            }
            assertLightParity(context, returnRoute.region());
            assertTint(context, returnRoute.region());
            // Hit the cached entrance from above without touching or teleporting through it.
            context.runOnClient(client -> {
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            var entranceHeight = centeredPlayerHeight(context, entrance);
            server.runCommand("tp @a 4.5 " + entranceHeight + " 4.5 0 90");
            server.runOnServer(instance -> {
                var player = instance.getPlayerList().getPlayers().getFirst();
                player.getAbilities().flying = true;
                player.onUpdateAbilities();
            });
            context.waitFor(client -> client.player != null && Math.abs(client.player.getY() - entranceHeight) < .03
                    && client.player.getXRot() == 90 && client.player.getAbilities().flying, 160);
            context.waitTicks(6);
            int[] vanilla = sampleCenter(context);
            PortalShowcaseCapture.still(context, "end-stock-original");
            long frames = context.computeOnClient(client -> PreviewSession.endFrameCount());
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            context.waitFor(client -> PreviewSession.isActiveFor(client.level, entrance)
                    && PreviewSession.endFrameCount() > frames + 3, 200);
            int[] cached = sampleCenter(context);
            int changed = 0;
            for (int i = 0; i < vanilla.length; i++) if (vanilla[i] != cached[i]) changed++;
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Automatic End preview changed {} of {} pixel samples in the horizontal aperture", changed, vanilla.length);
            PortalShowcaseCapture.still(context, "end-preview");
            if (System.getProperty("clientSidePortals.expectedIrisPack") != null) {
                PortalShowcaseCapture.still(context, "end-iris-detached-target", client -> PreviewSession.activeTarget().target());
                PortalShowcaseCapture.clip(context, "end-iris-preview-observation", 12, 1);
            }
            if (changed < 90) throw new AssertionError("End preview did not change the in-world portal pixels: " + changed);
            if ("end".equals(System.getProperty("clientSidePortals.irisDiagnostic"))) {
                verifyShaderForegroundAndReload(context, server, entrance);
                return;
            }

            server.runOnServer(instance -> instance.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
            verifyAnchoredCamera(context, server, "", entrance, endRoute, "end-entrance");
            float entrancePitch = NATURAL_LOADING_WITNESS ? 75 : 15;
            var predictedEnd = endRoute.facing(180, entrancePitch, false);
            Runnable entranceCross = NATURAL_LOADING_WITNESS
                    ? descendThroughKnownPortal(context, server, "", entrance, 4.5, 4.5, 180, entrancePitch, Level.END)
                    : () -> server.runCommand("tp @a 4.5 80 4.5 180 15");
            crossWithOptionalHold(context, entranceCross, Level.END, 0, heldArrival, false);
            compareLiveLanding(context, Level.END, endRoute, predictedEnd, NATURAL_LOADING_WITNESS ? -1 : 0);
            PortalShowcaseCapture.still(context, "end-entrance-real-current-pitch");
            server.runCommand("execute in minecraft:overworld run tp @a 4.5 89 4.5 0 90");
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                    && client.gui.screen() == null, 240);
            long beforeBreak = context.computeOnClient(client -> PreviewSession.endFrameCount());
            server.runCommand("fill 3 80 3 5 80 5 minecraft:air");
            context.waitFor(client -> !PreviewSession.isActiveFor(client.level, entrance), 100);
            long stopped = context.computeOnClient(client -> PreviewSession.endFrameCount());
            context.waitTicks(8);
            if (context.computeOnClient(client -> PreviewSession.endFrameCount()) != stopped || stopped < beforeBreak)
                throw new AssertionError("Extinguished End opening continued drawing");

            // View the already-cached return from above. An ordinary dimension change away from a
            // portal is only test navigation and must not create or replace a learned route.
            long routeCount = EndSnapshotCapture.completedCount();
            context.runOnClient(client -> {
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            var returnHeight = centeredPlayerHeight(context, exit);
            // A natural entrance may reset flight on respawn. Establish it on
            // the server before positioning over the End exit; otherwise the
            // next idle tick can fall through and replace the known return route.
            server.runOnServer(instance -> {
                var player = instance.getPlayerList().getPlayers().getFirst();
                player.getAbilities().flying = true;
                player.onUpdateAbilities();
            });
            context.waitFor(client -> client.player.getAbilities().flying, 160);
            server.runCommand("execute in minecraft:the_end run tp @a 102.5 " + returnHeight + " 1.5 0 90");
            context.waitFor(client -> stableReturnSetup(client, exit, returnHeight), 240);
            context.waitTicks(8);
            context.runOnClient(client -> requireReturnSetup(client, exit, returnHeight, routeCount));
            int[] returnVanilla = sampleCenter(context);
            PortalShowcaseCapture.still(context, "end-return-stock-original");
            long returningFrames = context.computeOnClient(client -> PreviewSession.endFrameCount());
            // Make the old End-only path fail deterministically: finishing
            // uploads cannot bypass the shared exact-view coverage barrier.
            try {
                context.runOnClient(client -> {
                    System.setProperty("clientSidePortals.testHoldPortalCoverage", "true");
                    AutomaticPreviews.enable(true);
                });
                try {
                    context.waitFor(client -> {
                        requireReturnSetup(client, exit, returnHeight, routeCount);
                        return PreviewSession.isActiveFor(client.level, exit)
                                && PreviewSession.meshedSectionCount() >= 16;
                    }, 420);
                } catch (AssertionError readiness) {
                    throw new AssertionError("End return readiness: " + context.computeOnClient(
                            client -> returnSetupDetails(client, exit, returnHeight, routeCount)), readiness);
                }
                context.waitTicks(24);
                if (context.computeOnClient(client -> PreviewSession.endFrameCount()) != returningFrames)
                    throw new AssertionError("Cold End return exposed terrain before the coverage barrier");
            } finally {
                context.runOnClient(client -> System.clearProperty("clientSidePortals.testHoldPortalCoverage"));
            }
            context.waitFor(client -> PreviewSession.isActiveFor(client.level, exit)
                    && PreviewSession.endFrameCount() > returningFrames, 460);
            int missingOnReveal = context.computeOnClient(client -> PreviewSession.remainingEndCoverage());
            int residentOnReveal = context.computeOnClient(client -> PreviewSession.meshedSectionCount());
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "End return first visible view: {} resident sections, {} visible captured sections missing",
                    residentOnReveal, missingOnReveal);
            if (missingOnReveal != 0) throw new AssertionError("End return displayed incomplete captured terrain: "
                    + missingOnReveal + " missing sections");
            int[] returnPixels = sampleCenter(context);
            int returnChanged = 0;
            for (int i = 0; i < returnPixels.length; i++) if (returnPixels[i] != returnVanilla[i]) returnChanged++;
            if (returnChanged < 90 || EndSnapshotCapture.completedCount() != routeCount)
                throw new AssertionError("Return preview missing or nonportal teleport recorded: " + returnChanged);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Automatic End return preview changed {} of {} pixel samples without altering the cached route",
                    returnChanged, returnPixels.length);
            PortalShowcaseCapture.still(context, "end-return-preview");

            // A close oblique view must keep drawing the confirmed route and
            // converge to complete captured terrain, without recapturing.
            long previousPoseFrames = context.computeOnClient(client -> PreviewSession.endFrameCount());
            server.runCommand("execute in minecraft:the_end run tp @a 102.5 92 0.5 -27 52");
            context.waitFor(client -> client.player != null && client.player.getZ() < 0.6
                    && Math.abs(client.player.getXRot() - 52) < 0.5, 100);
            context.waitFor(client -> PreviewSession.isActiveFor(client.level, exit)
                    && PreviewSession.endFrameCount() > previousPoseFrames
                    && PreviewSession.remainingEndCoverage() == 0, 460);
            if (EndSnapshotCapture.completedCount() != routeCount)
                throw new AssertionError("Viewing an End portal altered its observed landing");
            PortalShowcaseCapture.still(context, "end-return-oblique-complete");
            server.runOnServer(instance -> instance.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
            verifyAnchoredCamera(context, server, END_EXECUTE, exit, returnRoute, "end-return");
            var predictedReturn = returnRoute.facing(115, 42, false);
            Runnable returnCross = NATURAL_LOADING_WITNESS
                    ? descendThroughKnownPortal(context, server, END_EXECUTE, exit, 102.5, 1.5, 115, 75, Level.OVERWORLD)
                    : () -> server.runCommand(END_EXECUTE + "tp @a 102.5 90 1.5 115 42");
            crossWithOptionalHold(context, returnCross, Level.OVERWORLD, 1, heldArrival, true);
            compareLiveLanding(context, Level.OVERWORLD, returnRoute, predictedReturn, 1);
            PortalShowcaseCapture.still(context, "end-return-real-absolute-spawn");
            if (heldArrival || NATURAL_LOADING_WITNESS) {
                // Place the new spawn beyond the parity room; an obstructed
                // spawn would test vanilla's global fallback instead.
                server.runCommand("fill 23 79 6 29 79 12 minecraft:stone");
                server.runCommand("fill 23 80 6 29 83 12 minecraft:air");
                server.runCommand("spawnpoint @a 26 80 9 27 0");
                server.runCommand(END_EXECUTE + "tp @a 103.5 94 1.5 0 90");
                context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.END)
                        && PreviewSession.isActiveFor(client.level, exit) && PreviewSession.remainingEndCoverage() == 0, 460);
                server.runOnServer(instance -> instance.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
                long commits = PortalTransitions.endSnapshotCommitCount(), drawn = PortalTransitions.endSnapshotFrameCount();
                if (NATURAL_LOADING_WITNESS) EndLoadingWitness.begin(Level.OVERWORLD);
                try {
                    server.runCommand(END_EXECUTE + "tp @a 103.5 90 1.5 115 42");
                    context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD) && client.gui.screen() == null
                            && client.player.position().distanceToSqr(26.5, 80.1, 9.5) < 0.12, 420);
                } finally {
                    if (NATURAL_LOADING_WITNESS) EndLoadingWitness.finish("Changed End return control");
                }
                context.waitTicks(8);
                if (PortalTransitions.endSnapshotCommitCount() != commits || PortalTransitions.endSnapshotFrameCount() != drawn)
                    throw new AssertionError("A changed native respawn held the old End destination");
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Changed native End respawn used vanilla with zero stale held frames");
            }
        } finally {
            System.clearProperty(HOLD_ARRIVAL);
            context.runOnClient(client -> {
                client.options.renderDistance().set(oldDistance);
                client.options.bobView().set(oldBob);
                client.gui.hud.toggle();
            });
        }
    }

    private static void verifyShaderForegroundAndReload(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server, EndPortalPatch entrance) {
        var blocker = new BlockPos(4, 85, 4);
        context.runOnClient(client -> {
            AutomaticPreviews.enable(false);
            PreviewSession.stop();
        });
        server.runCommand("setblock 4 85 4 minecraft:iron_block");
        context.waitFor(c -> c.level.getBlockState(blocker).is(Blocks.IRON_BLOCK), 80);
        context.waitTicks(12);
        int[] first = sampleCenter(context), stock = sampleCenter(context);
        PortalShowcaseCapture.still(context, "iris-end-foreground-stock");
        long frames = context.computeOnClient(c -> PreviewSession.endFrameCount());
        // Discover the physical opening with normal sight first. A center blocker
        // deliberately prevents cold discovery; that is not a compositor failure.
        server.runCommand("setblock 4 85 4 minecraft:air");
        context.waitFor(c -> c.level.getBlockState(blocker).isAir(), 80);
        context.runOnClient(c -> AutomaticPreviews.enable(true));
        context.waitFor(c -> PreviewSession.isActiveFor(c.level, entrance)
                && PreviewSession.endFrameCount() > frames + 3 && PreviewSession.remainingEndCoverage() == 0, 480);
        long beforeBlock = context.computeOnClient(c -> PreviewSession.endFrameCount());
        server.runCommand("setblock 4 85 4 minecraft:iron_block");
        context.waitFor(c -> c.level.getBlockState(blocker).is(Blocks.IRON_BLOCK)
                && c.levelRenderer.isSectionCompiledAndVisible(blocker, 0L)
                && PreviewSession.endFrameCount() > beforeBlock + 5, 160);
        context.waitTicks(12);
        int[] preview = sampleCenter(context);
        PortalShowcaseCapture.still(context, "iris-end-foreground-preview");
        int idle = compatiblePixels(first, stock), covered = compatiblePixels(stock, preview);
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Iris End foreground: {} of {} blocker pixels match stock (idle control {}), active behind blocker",
                covered, stock.length, idle);
        if (idle < 214 || covered < 214) throw new AssertionError("Shader preview leaked in front of iron blocker");
        server.runCommand("setblock 4 85 4 minecraft:air");
        context.waitFor(c -> c.level.getBlockState(blocker).isAir(), 80);
        long beforeReload = context.computeOnClient(c -> PreviewSession.endFrameCount());
        IrisRouteFixture.reload(context, null);
        context.waitFor(c -> PreviewSession.endFrameCount() > beforeReload + 5
                && PreviewSession.remainingEndCoverage() == 0, 480);
        PortalShowcaseCapture.still(context, "iris-end-after-same-pack-reload");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Iris End resumed exact native terrain after reloading the real shader pack");
    }

    private static int compatiblePixels(int[] a, int[] b) {
        int count = 0;
        for (int i = 0; i < a.length; i++) {
            int diff = 0;
            for (int shift = 0; shift <= 16; shift += 8)
                diff = Math.max(diff, Math.abs((a[i] >>> shift & 255) - (b[i] >>> shift & 255)));
            if (diff <= 8) count++;
        }
        return count;
    }

    private static Runnable descendThroughKnownPortal(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server, String prefix,
            EndPortalPatch opening, double x, double z, float yaw, float pitch,
            net.minecraft.resources.ResourceKey<Level> destination) {
        double y = centeredPlayerHeight(context, opening);
        long frames = PreviewSession.endFrameCount();
        server.runCommand(prefix + "tp @a " + x + " " + y + " " + z + " " + yaw + " " + pitch);
        context.waitFor(client -> client.player.position().distanceToSqr(x, y, z) < 1e-4
                && client.player.getAbilities().flying && client.player.getXRot() == pitch, 160);
        awaitEndPreview(context, opening, frames);
        return () -> {
            var input = context.getInput();
            input.holdKey(options -> options.keyShift);
            try {
                context.waitFor(client -> client.level != null && client.level.dimension().equals(destination), 100);
            } finally {
                input.releaseKey(options -> options.keyShift);
            }
        };
    }

    private static void crossWithOptionalHold(ClientGameTestContext context, Runnable cross,
            net.minecraft.resources.ResourceKey<Level> destination, int marker, boolean hold, boolean hideHud) {
        if (NATURAL_LOADING_WITNESS) {
            EndLoadingWitness.begin(destination);
            try {
                cross.run();
                context.waitFor(client -> client.level.dimension().equals(destination)
                        && client.gui.screen() == null, 420);
                context.waitFor(client -> EndLoadingWitness.pixelProofDone(), 100);
            } finally {
                EndLoadingWitness.finish("Natural End crossing to " + destination.identifier(), true);
            }
            return;
        }
        if (!hold) {
            cross.run();
            return;
        }
        boolean previousHud = context.computeOnClient(client -> client.gui.hud.isHidden());
        context.runOnClient(client -> {
            if (hideHud != previousHud) client.gui.hud.toggle();
        });
        try {
            long commits = PortalTransitions.endSnapshotCommitCount();
            long frames = PortalTransitions.endSnapshotFrameCount(), blends = PortalTransitions.endSnapshotBlendCount();
            long peels = PortalTransitions.survivalPixelFadeFrameCount(), finishes = PortalTransitions.completedCount();
            long presents = PortalTransitions.instantPreviewFrameCount();
            try {
                System.setProperty(HOLD_ARRIVAL, "true");
                cross.run();
                context.waitFor(client -> client.level.dimension().equals(destination)
                        && PortalTransitions.endSnapshotCommitCount() == commits + 1
                        && PortalTransitions.endSnapshotFrameCount() >= frames + 3
                        && PortalTransitions.instantPreviewFrameCount() > presents, 240);
                // In the HUD-visible case choose an adjacent region outside
                // Minecraft's centered crosshair, but inside the same landmark.
                assertMarker(sampleCenter(context, hideHud ? 0 : 17), marker,
                        "native End destination while the live renderer is held");
                PortalShowcaseCapture.still(context, "held-end-" + destination.identifier().getPath());
                if (PortalTransitions.endSnapshotBlendCount() != blends)
                    throw new AssertionError("End destination exposed live terrain before readiness released");
            } finally {
                System.clearProperty(HOLD_ARRIVAL);
            }
            context.waitFor(client -> PortalTransitions.endSnapshotBlendCount() > blends
                    && PortalTransitions.completedCount() > finishes, 220);
            if (PortalTransitions.survivalPixelFadeFrameCount() != peels
                    || context.computeOnClient(client -> client.gui.hud.isHidden()) != hideHud)
                throw new AssertionError("End crossing changed the HUD preference or added the timed Nether peel");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native End crossing to {} retained {} destination frames and blended live with HUD {} and no timed peel",
                    destination.identifier(), PortalTransitions.endSnapshotFrameCount() - frames,
                    hideHud ? "hidden" : "visible");
        } finally {
            context.runOnClient(client -> {
                if (client.gui.hud.isHidden() != previousHud) client.gui.hud.toggle();
            });
        }
    }

    private static boolean stableReturnSetup(Minecraft client, EndPortalPatch exit, double height) {
        if (client.player == null || client.level == null || !client.level.dimension().equals(Level.END)
                || client.gui.screen() != null || !client.player.getAbilities().flying
                || client.player.position().distanceToSqr(102.5, height, 1.5) >= .03 * .03
                || client.player.getYRot() != 0 || client.player.getXRot() != 90) return false;
        return EndPortalPatch.at(client.level, exit.tiles().getFirst()).filter(exit::equals).isPresent();
    }

    private static void requireReturnSetup(Minecraft client, EndPortalPatch exit, double height, long routeCount) {
        if (!stableReturnSetup(client, exit, height) || EndSnapshotCapture.completedCount() != routeCount)
            throw new AssertionError("End return setup moved or captured an unintended portal crossing: "
                    + returnSetupDetails(client, exit, height, routeCount));
    }

    private static String returnSetupDetails(Minecraft client, EndPortalPatch exit, double height, long routeCount) {
        return "level=" + (client.level == null ? null : client.level.dimension().identifier())
                + ", screen=" + client.gui.screen() + ", pose=" + (client.player == null ? null : client.player.position())
                + ", flying=" + (client.player != null && client.player.getAbilities().flying)
                + ", targetHeight=" + height + ", exactSetup=" + stableReturnSetup(client, exit, height)
                + ", exactPreviewActive=" + (client.level != null && PreviewSession.isActiveFor(client.level, exit))
                + ", residentMeshes=" + PreviewSession.meshedSectionCount()
                + ", remainingCoverage=" + PreviewSession.remainingEndCoverage()
                + ", capturedRoutesDelta=" + (EndSnapshotCapture.completedCount() - routeCount);
    }

    private static double centeredPlayerHeight(ClientGameTestContext context, EndPortalPatch opening) {
        var aperture = EndViewTransform.Aperture.of(opening);
        return context.computeOnClient(client -> aperture.planeY() + EndApertureCamera.referenceHeight(
                aperture, client.options.fov().get()) - client.player.getEyeHeight());
    }

    private static void verifyAnchoredCamera(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server, String prefix,
            EndPortalPatch opening, SnapshotRegion.EndArrival arrival, String label) {
        var aperture = EndViewTransform.Aperture.of(opening);
        double x = aperture.minX() + aperture.columns() * .5;
        double z = aperture.minZ() + aperture.rows() * .5;
        double y = centeredPlayerHeight(context, opening);
        long captured = EndSnapshotCapture.completedCount();
        server.runOnServer(instance -> {
            var player = instance.getPlayerList().getPlayers().getFirst();
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
        });
        long frames = PreviewSession.endFrameCount();
        server.runCommand(prefix + "tp @a " + x + " " + y + " " + z + " 0 90");
        context.waitFor(client -> client.player.position().distanceToSqr(x, y, z) < 1e-4
                && client.player.getXRot() == 90 && client.player.getAbilities().flying, 160);
        awaitEndPreview(context, opening, frames);
        var centeredEye = context.computeOnClient(client -> client.gameRenderer.mainCamera().position());
        var frame = context.computeOnClient(client -> new EndViewTransform(opening, arrival).preview(
                centeredEye, arrival, client.options.fov().get(), 128).orElseThrow());
        if (frame.eye().distanceToSqr(arrival.position().add(0, 1.62, 0)) > 1e-3
                || !frame.facing().equals(new TextCameraAngles(arrival.yaw(), arrival.pitch())))
            throw new AssertionError(label + ": fixture did not reach the recorded native centered camera");
        int[] steady = sampleEndTarget(context);
        int[] repeat = sampleEndTarget(context);
        PortalShowcaseCapture.still(context, label + "-anchored-centered");
        PortalShowcaseCapture.still(context, label + "-anchored-centered-target", c -> PreviewSession.activeTarget().target());

        frames = PreviewSession.endFrameCount();
        server.runCommand(prefix + "tp @a " + x + " " + y + " " + z + " 0 75");
        context.waitFor(client -> client.player.position().distanceToSqr(x, y, z) < 1e-4
                && client.player.getXRot() == 75 && client.gameRenderer.mainCamera().position()
                        .distanceToSqr(centeredEye) < 1e-4, 160);
        awaitEndPreview(context, opening, frames);
        int[] tilted = sampleEndTarget(context);
        int noise = changedPixels(steady, repeat);
        int tilt = changedPixels(steady, tilted);
        if (tilt > Math.max(5, noise * 2 + 3))
            throw new AssertionError(label + ": pitch-only move changed destination pixels " + tilt + " (idle " + noise + ")");
        PortalShowcaseCapture.still(context, label + "-anchored-head-tilt");
        PortalShowcaseCapture.still(context, label + "-anchored-head-tilt-target", c -> PreviewSession.activeTarget().target());

        var input = context.getInput();
        frames = PreviewSession.endFrameCount();
        input.holdKey(options -> options.keyLeft);
        try {
            context.waitFor(client -> Math.abs(client.player.getX() - x) >= .32, 28);
        } finally {
            input.releaseKey(options -> options.keyLeft);
        }
        context.waitFor(client -> Math.abs(client.player.getX() - x) >= .32
                && Math.abs(client.player.getY() - y) < .03 && client.player.getXRot() == 75
                && client.player.getDeltaMovement().horizontalDistanceSqr() < .0025, 85);
        awaitEndPreview(context, opening, frames);
        int motion = changedPixels(tilted, sampleEndTarget(context));
        if (motion < Math.max(8, Math.max(noise, tilt) + 5))
            throw new AssertionError(label + ": real lateral input left a frozen target (" + motion + " changed pixels)");
        if (EndSnapshotCapture.completedCount() != captured)
            throw new AssertionError(label + ": camera movement rewrote the observed route");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "{} rendered exact known aperture: idle drift {}, pitch-only {}, physical strafe {} target pixels",
                label, noise, tilt, motion);
        PortalShowcaseCapture.still(context, label + "-anchored-physical-strafe");
        PortalShowcaseCapture.still(context, label + "-anchored-physical-strafe-target", c -> PreviewSession.activeTarget().target());
    }

    private static void awaitEndPreview(ClientGameTestContext context, EndPortalPatch opening, long before) {
        context.waitFor(client -> PreviewSession.isActiveFor(client.level, opening)
                && PreviewSession.remainingEndCoverage() == 0 && PreviewSession.endFrameCount() > before + 3, 460);
    }

    private static int[] sampleEndTarget(ClientGameTestContext context) {
        var result = new CompletableFuture<int[]>();
        context.runOnClient(client -> Screenshot.takeScreenshot(PreviewSession.activeTarget().target(), image -> {
            try (image) {
                int[] pixels = new int[21 * 21];
                for (int y = 0; y < 21; y++) for (int x = 0; x < 21; x++) {
                    int px = Math.clamp(Math.round(image.getWidth() * (.16f + x * .034f)), 0, image.getWidth() - 1);
                    int py = Math.clamp(Math.round(image.getHeight() * (.16f + y * .034f)), 0, image.getHeight() - 1);
                    pixels[y * 21 + x] = image.getPixel(px, py);
                }
                result.complete(pixels);
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static int changedPixels(int[] before, int[] after) {
        int result = 0;
        for (int i = 0; i < before.length; i++) {
            int a = before[i], b = after[i];
            for (int shift : new int[]{0, 8, 16}) {
                if (Math.abs((a >>> shift & 255) - (b >>> shift & 255)) > 18) {
                    result++;
                    break;
                }
            }
        }
        return result;
    }

    private static void compareLiveLanding(ClientGameTestContext context, net.minecraft.resources.ResourceKey<Level> dim,
            SnapshotRegion.EndArrival known, TextCameraAngles predicted, int channel) {
        context.waitFor(client -> client.gui.screen() instanceof WinScreen
                || client.level.dimension().equals(dim), 360);
        context.runOnClient(client -> {
            if (client.gui.screen() instanceof WinScreen credits) credits.onClose();
        });
        context.waitFor(client -> client.level.dimension().equals(dim)
                && client.gui.screen() == null && client.level.hasChunk(
                        client.player.chunkPosition().x(), client.player.chunkPosition().z()), 360);
        var live = context.computeOnClient(client -> new TextCameraAngles(client.player.getYRot(), client.player.getXRot()));
        var livePos = context.computeOnClient(client -> client.player.position());
        if (Math.abs(net.minecraft.util.Mth.wrapDegrees(predicted.yaw() - live.yaw())) > 0.01
                || Math.abs(predicted.pitch() - live.pitch()) > 0.01 || livePos.distanceToSqr(known.position()) > 0.03)
            throw new AssertionError("Preview did not predict first playable vanilla view: expected " + predicted
                    + " at " + known.position() + ", got " + live + " at " + livePos);
        if (channel >= 0) assertMarker(sampleCenter(context), channel, "first playable vanilla landing in " + dim.identifier());
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Observed route and first playable {} matched at yaw {}, pitch {}, position {}, marker channel {}",
                dim.identifier(), live.yaw(), live.pitch(), livePos, channel);
    }

    private static void assertMarker(int[] pixels, int channel, String where) {
        long matching = 0;
        for (int pixel : pixels) {
            // NativeImage samples are ARGB. Cyan requires both green and blue
            // above red; lime never passes the blue test used for side landmarks.
            int r = pixel >>> 16 & 255, g = pixel >>> 8 & 255, b = pixel & 255;
            if (switch (channel) {
                case 0 -> r > g + 16 && r > b + 16;
                case 1 -> Math.min(g, b) > r + 12;
                default -> b > r + 16 && b > g + 16;
            }) matching++;
        }
        if (matching < 105) throw new AssertionError(where + ": expected marker " + channel + ", got " + matching
                + " / " + pixels.length + " (center ARGB " + Integer.toHexString(pixels[pixels.length / 2]) + ")");
    }

    private static void assertArrivalAim(EndPortalPatch portal, SnapshotRegion.EndArrival arrival) {
        var mapping = new EndViewTransform(portal, arrival);
        var look = Vec3.directionFromRotation(arrival.pitch(), arrival.yaw());
        var eye = arrival.position().add(0, 1.62, 0);
        if (mapping.landingEye().distanceToSqr(eye) > 1.0e-12)
            throw new AssertionError("Preview substituted a synthetic landing location");
        var clip = new org.joml.Vector4f((float) look.x, (float) look.y, (float) look.z, 1)
                .mul(mapping.view(new TextCameraAngles(arrival.yaw(), arrival.pitch()), 70, 128));
        if (Math.abs(clip.x / clip.w) > 1e-4 || Math.abs(clip.y / clip.w) > 1e-4)
            throw new AssertionError("The fixed preview no longer aims along its landing view: " + clip);
    }

    private static void assertTint(ClientGameTestContext context, SnapshotRegion saved) {
        var point = new BlockPos(16, 82, 10);
        var expected = net.minecraft.resources.Identifier.withDefaultNamespace("swamp");
        if (!expected.equals(saved.biomeAt(point))) {
            throw new AssertionError("End route did not retain the modified destination biome: " + saved.biomeAt(point));
        }
        var light = SnapshotBlockLight.rebuild(saved);
        int result = context.computeOnClient(client -> {
            var world = client.level;
            var fresh = world.getNoiseBiome(4, 20, 2);
            if (!fresh.unwrapKey().orElseThrow().identifier().equals(expected))
                throw new AssertionError("Live fixture biome is not swamp");
            var resolver = BiomeColors.WATER_COLOR_RESOLVER;
            int live = world.calculateBlockTint(point, resolver);
            int detached = new DetachedSectionRegion(world, saved, light).getBlockTint(point, resolver);
            if (live != detached || detached == -1) throw new AssertionError("Destination water tint did not round-trip");
            return detached;
        });
        LoggerFactory.getLogger("client_side_portals_test").info("Detached snapshot resolved captured swamp water tint {}", result);
    }

    private static void assertLightParity(ClientGameTestContext context, SnapshotRegion returned) {
        var roof = new BlockPos(16, 85, 10);
        var under = new BlockPos(16, 81, 10);
        var far = new BlockPos(18, 82, 10);
        var probes = List.of(roof, under, far);
        var expected = List.of(0, 15, 14, 0, 11, 0);
        var live = context.computeOnClient(client -> {
            var light = client.level.getLightEngine();
            return probes.stream().flatMap(pos -> java.util.stream.Stream.of(
                    light.getLayerListener(LightLayer.BLOCK).getLightValue(pos),
                    light.getLayerListener(LightLayer.SKY).getLightValue(pos))).toList();
        });
        var detached = SnapshotBlockLight.rebuild(returned);
        var rebuilt = probes.stream().flatMap(pos -> java.util.stream.Stream.of(
                detached.at(pos, LightLayer.BLOCK).orElse(-1), detached.at(pos, LightLayer.SKY).orElse(-1))).toList();
        if (!live.equals(rebuilt) || !live.equals(expected)) {
            throw new AssertionError("Rebuilt light diverged from native light: live=" + live + ", rebuilt=" + rebuilt);
        }
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Detached block and sky light match live Minecraft above a roof and across a sealed chunk boundary: {}", rebuilt);
    }

    private static int[] sampleCenter(ClientGameTestContext context) {
        return sampleCenter(context, 0);
    }

    private static int[] sampleCenter(ClientGameTestContext context, int offset) {
        var result = new CompletableFuture<int[]>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int cx = image.getWidth() / 2 + offset, cy = image.getHeight() / 2 + offset;
                int[] pixels = new int[225];
                int i = 0;
                for (int y = cy - 7; y <= cy + 7; y++) {
                    for (int x = cx - 7; x <= cx + 7; x++) pixels[i++] = image.getPixel(x, y);
                }
                result.complete(pixels);
            } catch (RuntimeException ex) {
                result.completeExceptionally(ex);
            }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static boolean sameAtmosphere(SnapshotAtmosphere left, SnapshotAtmosphere right) {
        return left.skybox() == right.skybox() && left.skyColor().equals(right.skyColor(), 0.0001f)
                && left.fogColor().equals(right.fogColor(), 0.0001f)
                && Math.abs(left.fogStart() - right.fogStart()) < 0.001f
                && Math.abs(left.fogEnd() - right.fogEnd()) < 0.001f;
    }

    private static boolean sameLighting(SnapshotLighting left, SnapshotLighting right) {
        return right != null && Math.abs(left.skyFactor() - right.skyFactor()) < 0.0001f
                && left.blockTint().equals(right.blockTint(), 0.0001f)
                && left.skyColor().equals(right.skyColor(), 0.0001f)
                && left.ambientColor().equals(right.ambientColor(), 0.0001f);
    }

    private static SnapshotRegion.EndArrival assertRoute(Path dir, EndPortalPatch viewer, String target, int tileCount) {
        Path file = NetherSnapshots.fileFor(dir, viewer.key());
        var codec = PalettedContainer.codecRW(BlockState.CODEC,
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
        try {
            var arrival = SnapshotRegion.readEnd(file, viewer, codec);
            if (!arrival.region().destinationDimension().equals(target) || viewer.tiles().size() != tileCount
                    || arrival.region().sectionCount() == 0) throw new AssertionError("Incomplete End route");
            try {
                SnapshotRegion.readEnd(file, new EndPortalPatch(viewer.dimension(), List.of()), codec);
                throw new AssertionError("An unrelated opening accepted the saved destination");
            } catch (IOException expected) {
                // Exact tile identity is required for replay.
            }
            LoggerFactory.getLogger("client_side_portals_test")
                    .info("End route saved {} exact portal tiles and native terrain from {} to {} at {} yaw {} pitch {}",
                            tileCount, viewer.dimension(), target, arrival.position(), arrival.yaw(), arrival.pitch());
            return arrival;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
