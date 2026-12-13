package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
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
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import org.joml.Matrix4f;

/** A straight four-aperture sightline over scoped, exact saved Nether links. No production activation. */
@SuppressWarnings("UnstableApiUsage")
public final class PipVerticalTest implements FabricClientGameTest {
    private static final String OW = "execute in minecraft:overworld run ";
    private static final String N = "execute in minecraft:the_nether run ";
    private static final PortalOpening OUTSIDE = ow(-8, 2, 16);
    private static final PortalOpening A0 = nether(-8, 2, 16);
    private static final PortalOpening A1 = nether(-8, 6, 16);
    private static final PortalOpening B0 = ow(-8, 22, 16);
    private static final PortalOpening B1 = ow(-10, 26, 20);
    private static final PortalOpening C0 = nether(-10, 42, 20);
    private static final PortalOpening C1 = new PortalOpening("minecraft:the_nether",
            new BlockPos(-10, 144, 46), Direction.Axis.X, 21, 17);
    private static final PortalOpening D0 = new PortalOpening("minecraft:overworld",
            new BlockPos(-10, 144, 62), Direction.Axis.X, 21, 17);

    @Override public void runTest(ClientGameTestContext context) {
        if (!Boolean.getBoolean("clientSidePortals.testPipVertical")) return;
        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            var cache = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            context.runOnClient(client -> {
                if (client.options.getSoundSourceVolume(SoundSource.MASTER) != 0f)
                    throw new AssertionError("The disposable client was not muted");
                // This phase measures unchanged input; don't introduce an easing
                // FOV animation or camera bob from entering/stopping creative flight.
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
            server.runCommand(OW + "forceload add -16 -16 15 79");
            server.runCommand(N + "forceload add -16 -16 31 63");
            context.waitTicks(42);
            // This is a static-corridor test. Remove unrelated natural fire/lava
            // even in partially visible surrounding sections included by the snapshot.
            for (int bottom = 96; bottom < 168; bottom += 8) {
                server.runCommand(N + "fill -16 " + bottom + " -16 31 " + (bottom + 7) + " 63 minecraft:air");
            }
            for (var portal : new PortalOpening[] {OUTSIDE, A0, A1, B0, B1, C0, C1, D0}) fillPortal(server, portal);
            marker(server, N, "red_concrete", -12, 8, -9);
            marker(server, N, "red_concrete", 8, 8, 11);
            marker(server, OW, "blue_concrete", -14, 28, -11);
            marker(server, OW, "blue_concrete", 10, 28, 13);
            marker(server, N, "yellow_concrete", -14, 48, -11);
            marker(server, N, "yellow_concrete", 11, 48, 14);
            marker(server, OW, "lime_concrete", -9, 68, 9);
            server.runCommand(N + "fill -13 150 7 12 150 7 minecraft:light[level=15]");
            server.runCommand(N + "fill -15 150 47 15 150 47 minecraft:light[level=15]");
            if (Boolean.getBoolean("clientSidePortals.testPipDragonFireball"))
                server.runCommand(OW + "setblock 0 150 29 minecraft:stone");

            capture(context, world.getConnection()::waitForChunksRender, server, cache, OUTSIDE, A0, 4);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, A1, B0, 24);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, B1, C0, 44);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, C1, D0, 64);

            position(server, OW, -1.5, 0);
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                    && client.gui.screen() == null && Math.abs(client.player.getZ() + 1.5) < .03, 240);
            var size = context.computeOnClient(client -> new int[] {
                    client.gameRenderer.mainRenderTarget().width, client.gameRenderer.mainRenderTarget().height});
            long loaded = context.computeOnClient(client -> PreviewSession.pipIndexedLinkCount());
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            try {
                context.waitFor(client -> PreviewSession.isPreparedFor(client.level, OUTSIDE), 180);
                context.waitFor(client -> PreviewSession.pipLastDraw().size() >= 4, 360);
            } catch (AssertionError timeout) {
                throw new AssertionError(context.computeOnClient(client -> "eye=" + client.player.getEyePosition()
                        + ", yaw/pitch=" + client.player.getYRot() + "/" + client.player.getXRot()
                        + ", active=" + PreviewSession.isActiveFor(client.level, OUTSIDE)
                        + ", visible=" + PreviewSession.pipStageSummary()), timeout);
            }
            var extents = context.computeOnClient(client -> PreviewSession.pipLastDraw());
            if (extents.size() != 4 || extents.get(0).width() != size[0] || extents.get(0).height() != size[1]
                    || extents.get(1).width() != size[0] || extents.get(1).height() != size[1]
                    || extents.get(2).width() >= size[0] || extents.get(2).height() >= size[1]
                    || extents.get(3).width() >= extents.get(2).width()
                    || extents.get(3).height() >= extents.get(2).height())
                throw new AssertionError("Expected native-density depths 1–2 and lower target extents at 3–4: " + extents);
            long allocatedPixels = extents.stream().mapToLong(depth -> (long) depth.width() * depth.height()).sum();
            long pixelBudget = 4L * size[0] * size[1];
            if (allocatedPixels > pixelBudget)
                throw new AssertionError("Four-level PIP target allocation exceeded its 4x framebuffer budget: "
                        + allocatedPixels + " > " + pixelBudget);
            var counts = colors(context);
            if (Arrays.stream(counts).anyMatch(pixels -> pixels < 20))
                throw new AssertionError("Expected red / blue / yellow / lime terrain at all four depths: " + Arrays.toString(counts));
            if (context.computeOnClient(client -> PreviewSession.pipIndexedLinkCount()) != loaded + 3)
                throw new AssertionError("Expected the three exact child links to be indexed once each");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP accepted four native/reduced depth targets {}; red/blue/yellow/lime pixels {}; three child links indexed",
                    extents, Arrays.toString(counts));
            if (Boolean.getBoolean("clientSidePortals.testPipDragonFireball")) {
                verifyNestedDragonFireball(context, server);
                return;
            }
            // A stationary camera can still contain animated portal films; allow
            // those visible layers to refresh, then verify offscreen children stop.
            long animated = context.computeOnClient(client -> PreviewSession.pipDrawCount());
            long visibleFrameDraws = context.computeOnClient(client -> PreviewSession.pipFrameDrawCallCount());
            long visibleComposites = context.computeOnClient(client -> PreviewSession.pipCompositeCallCount());
            long childReuseBefore = context.computeOnClient(client -> PreviewSession.pipChildUpdateTerrainReuseCount());
            context.waitTicks(6);
            if (context.computeOnClient(client -> PreviewSession.pipDrawCount()) <= animated
                    || context.computeOnClient(client -> PreviewSession.pipFrameDrawCallCount()) <= visibleFrameDraws
                    || context.computeOnClient(client -> PreviewSession.pipCompositeCallCount()) <= visibleComposites)
                throw new AssertionError("Visible nested PIP failed to refresh and compose its animated portal film");
            long childReuseAfter = context.computeOnClient(client -> PreviewSession.pipChildUpdateTerrainReuseCount());
            if (childReuseAfter <= childReuseBefore)
                throw new AssertionError("Child-only PIP updates did not reuse unchanged terrain: "
                        + childReuseBefore + "→" + childReuseAfter);
            position(server, OW, -1.5, 180);
            context.waitFor(client -> Math.abs(client.player.getYRot()) > 170, 80);
            try {
                context.waitFor(client -> rootPortalPixels(client) == 0, 80);
            } catch (AssertionError timeout) {
                throw new AssertionError(context.computeOnClient(client ->
                        "The complete root aperture still covers " + rootPortalPixels(client) + " screen pixels"), timeout);
            }
            long far = context.computeOnClient(client -> PreviewSession.pipDrawCount());
            long frameDrawsBeforeAway = context.computeOnClient(client -> PreviewSession.pipFrameDrawCallCount());
            long compositesBeforeAway = context.computeOnClient(client -> PreviewSession.pipCompositeCallCount());
            context.waitTicks(8);
            long frameDrawsAfterAway = context.computeOnClient(client -> PreviewSession.pipFrameDrawCallCount());
            long compositesAfterAway = context.computeOnClient(client -> PreviewSession.pipCompositeCallCount());
            if (context.computeOnClient(client -> PreviewSession.pipDrawCount()) != far
                    || frameDrawsAfterAway != frameDrawsBeforeAway
                    || compositesAfterAway != compositesBeforeAway)
                throw new AssertionError("Turning away still drew or composited PIP children: frames "
                        + frameDrawsBeforeAway + "→" + frameDrawsAfterAway + ", composites "
                        + compositesBeforeAway + "→" + compositesAfterAway);
            position(server, OW, -1.5, 0);
            context.waitFor(client -> client.player.getYRot() == 0, 80);
            context.waitTicks(6);
            var returning = colors(context);
            if (Arrays.stream(returning).anyMatch(pixels -> pixels < 20)
                    || context.computeOnClient(client -> PreviewSession.pipIndexedLinkCount()) != loaded + 3)
                throw new AssertionError("Returning view lost pixels or reopened its links: " + Arrays.toString(returning));
            assertForeground(context, server);
            long terrainReuseBefore = context.computeOnClient(client -> PreviewSession.reusedTerrainFrameCount());
            context.computeOnClient(client -> PreviewTiming.startOrRead());
            var pacingOn = FramePacing.measureSample(context);
            var portalCpu = context.computeOnClient(client -> PreviewTiming.startOrRead());
            long terrainReuseAfter = context.computeOnClient(client -> PreviewSession.reusedTerrainFrameCount());
            var lastDirty = context.computeOnClient(client -> PreviewSession.pipLastDirty());
            long pipFramesOffStart = context.computeOnClient(client -> PreviewSession.pipDrawCount());
            long frameDrawsOffStart = context.computeOnClient(client -> PreviewSession.pipFrameDrawCallCount());
            long compositesOffStart = context.computeOnClient(client -> PreviewSession.pipCompositeCallCount());
            context.runOnClient(client -> {
                AutomaticPreviews.enable(false);
                PreviewSession.stop();
            });
            context.computeOnClient(client -> PreviewTiming.startOrRead());
            context.waitTicks(8);
            var pacingOff = FramePacing.measureSample(context);
            var portalCpuOff = context.computeOnClient(client -> PreviewTiming.startOrRead());
            long pipFramesOffEnd = context.computeOnClient(client -> PreviewSession.pipDrawCount());
            long frameDrawsOffEnd = context.computeOnClient(client -> PreviewSession.pipFrameDrawCallCount());
            long compositesOffEnd = context.computeOnClient(client -> PreviewSession.pipCompositeCallCount());
            if (pipFramesOffEnd != pipFramesOffStart || frameDrawsOffEnd != frameDrawsOffStart
                    || compositesOffEnd != compositesOffStart)
                throw new AssertionError("Disabled PIP still drew during off pacing sample: PIP "
                        + pipFramesOffStart + "→" + pipFramesOffEnd + ", frame draws "
                        + frameDrawsOffStart + "→" + frameDrawsOffEnd + ", composites "
                        + compositesOffStart + "→" + compositesOffEnd);
            long beforePipResumes = context.computeOnClient(client -> PreviewSession.pipDrawCount());
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            context.waitFor(client -> PreviewSession.pipDrawCount() > beforePipResumes
                    && PreviewSession.pipLastDraw().size() >= 4, 180);
            var pacingOnAgain = FramePacing.measureSample(context);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Four-level PIP CPU timing visible/off: {} / {}; terrain-cache hits during visible sample {}; child-only update terrain reuses {}; PIP/frame/composite deltas while off {}/{}/{}; last branch dirty {}; wall-frame pacing on/off/on (80 intervals each): {} / {} / {}",
                    portalCpu, portalCpuOff, terrainReuseAfter - terrainReuseBefore, childReuseAfter - childReuseBefore,
                    pipFramesOffEnd - pipFramesOffStart, frameDrawsOffEnd - frameDrawsOffStart,
                    compositesOffEnd - compositesOffStart, lastDirty,
                    pacingOn.report(), pacingOff.report(), pacingOnAgain.report());
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP four actual aperture levels (red/blue/yellow/lime) pixels={}, target extents={}, returned pixels={}, exactly three indexed links",
                    Arrays.toString(counts), extents, Arrays.toString(returning));
        }
    }

    private static void verifyNestedDragonFireball(ClientGameTestContext context, TestServerContext server) {
        // This same-level Overworld return is the inner B1 -> C0 view. Keep one
        // real vanilla projectile in the client level while its render-only cue
        // crosses that inner opening into the depth-three Nether target.
        var staged = new net.minecraft.world.phys.Vec3(0.5, 150.5, 25.35);
        var uuid = new java.util.UUID(0, 63019);
        int id = server.computeOnServer(instance -> {
            var world = instance.overworld();
            var type = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE
                    .getValue(net.minecraft.resources.Identifier.withDefaultNamespace("dragon_fireball"));
            if (!(type.create(world, net.minecraft.world.entity.EntitySpawnReason.COMMAND)
                    instanceof net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile projectile))
                throw new AssertionError("minecraft:dragon_fireball did not create a stock projectile");
            projectile.setPos(staged);
            projectile.setUUID(uuid);
            projectile.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
            projectile.accelerationPower = 0;
            projectile.setNoGravity(true);
            projectile.setPortalCooldown(200);
            projectile.addTag("csp_nested_dragon_fireball");
            if (!world.addFreshEntity(projectile)) throw new AssertionError("Could not stage stock dragon fireball");
            return projectile.getId();
        });
        try {
            server.runCommand(OW + "fill " + (B1.corner().getX()) + " " + B1.corner().getY() + " " + B1.corner().getZ()
                    + " " + (B1.corner().getX() + B1.width() - 1) + " "
                    + (B1.corner().getY() + B1.height() - 1) + " " + B1.corner().getZ() + " minecraft:air");
            context.waitFor(client -> client.level.getBlockState(B1.corner()).isAir(), 60);
            context.waitFor(client -> PreviewSession.pipLastDraw().size() == 4
                    && PreviewSession.pipLastMasks().size() == 4, 60);
            context.waitFor(client -> client.level.getEntity(id)
                    instanceof net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile p
                    && p.position().distanceToSqr(staged) < .1, 50);
            var extentsBefore = context.computeOnClient(client -> PreviewSession.pipLastDraw());
            var masks = context.computeOnClient(client -> PreviewSession.pipLastMasks());
            if (extentsBefore.size() != 4 || masks.size() != 4)
                throw new AssertionError("Expected four live PIP depths and four nested screen masks before launch: sizes="
                        + extentsBefore + ", masks=" + masks.size());
            var targets = context.computeOnClient(client ->
                    java.util.List.of(client.gameRenderer.mainRenderTarget()));
            var baseline = captureTargets(context, targets);
            long customBefore = context.computeOnClient(client -> PortalProjectiles.customDrawCount());
            long drawBefore = context.computeOnClient(client -> PortalProjectiles.drawCount());
            double innerPlane = B1.corner().getZ() + 0.5;
            server.computeOnServer(instance -> {
                var projectile = instance.overworld().getEntity(id);
                if (!(projectile instanceof net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile p))
                    throw new AssertionError("Staged dragon fireball disappeared before launch");
                p.setDeltaMovement(0, 0, 0.98);
                p.needsSync = true;
                return true;
            });
            var observedZ = new java.util.ArrayList<Double>();
            observedZ.add(staged.z);
            try {
                context.waitFor(client -> {
                    var projectile = client.level.getEntity(id);
                    if (projectile != null) observedZ.add(projectile.getZ());
                    return projectile != null && projectile.getZ() > innerPlane
                            && PortalProjectiles.customDrawCount() > customBefore
                            && PortalProjectiles.drawCount() > drawBefore;
                }, 60);
                context.waitFor(client -> !client.level.getEntitiesOfClass(
                                net.minecraft.world.entity.AreaEffectCloud.class,
                                new net.minecraft.world.phys.AABB(-16, 145, 26, 16, 160, 40),
                                cloud -> cloud.getParticle().getType()
                                        == net.minecraft.core.particles.ParticleTypes.DRAGON_BREATH).isEmpty(),
                        60);
            } catch (AssertionError failure) {
                var serverState = server.computeOnServer(instance -> {
                    var report = new java.util.ArrayList<String>();
                    var area = new net.minecraft.world.phys.AABB(-32, 140, 16, 32, 165, 48);
                    for (var level : java.util.List.of(instance.overworld(), instance.getLevel(Level.NETHER))) {
                        var fireballs = level.getEntitiesOfClass(
                                net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile.class, area).stream()
                                .map(projectile -> projectile.getType() + "@" + projectile.position()).toList();
                        var clouds = level.getEntitiesOfClass(net.minecraft.world.entity.AreaEffectCloud.class, area).stream()
                                .map(cloud -> cloud.position() + "/" + cloud.getParticle()).toList();
                        int portalBlocks = 0;
                        for (int x = B1.corner().getX(); x < B1.corner().getX() + B1.width(); x++)
                            for (int y = B1.corner().getY(); y < B1.corner().getY() + B1.height(); y++)
                                if (level.getBlockState(new BlockPos(x, y, B1.corner().getZ()))
                                        .is(net.minecraft.world.level.block.Blocks.NETHER_PORTAL)) portalBlocks++;
                        report.add(level.dimension().identifier() + ":fireballs=" + fireballs + ", clouds=" + clouds
                                + ", B1 live portal blocks=" + portalBlocks);
                    }
                    return report.toString();
                });
                throw new AssertionError("Nested dragon-fireball motion, shared custom-quad draw, or vanilla impact cloud missing; z="
                        + observedZ + ", server=" + serverState + ", PIP=" + PreviewSession.pipStageSummary(), failure);
            }
            if (observedZ.stream().noneMatch(z -> z <= innerPlane)
                    || observedZ.stream().noneMatch(z -> z > innerPlane))
                throw new AssertionError("The stock fireball did not visibly cross the inner portal plane: " + observedZ);
            var after = captureTargets(context, targets);
            var masksAfter = context.computeOnClient(client -> PreviewSession.pipLastMasks());
            var extentsAfter = context.computeOnClient(client -> PreviewSession.pipLastDraw());
            int outerPixels = changedPixels(baseline.get(0), after.get(0), masks.get(0), targets.get(0).width);
            int innerPortalPixels = changedPixels(baseline.get(0), after.get(0), masks.get(2), targets.get(0).width);
            if (!masks.equals(masksAfter) || !extentsBefore.equals(extentsAfter)
                    || outerPixels == 0 || innerPortalPixels == 0)
                throw new AssertionError("Nested fireball/impact raster witness failed: stable masks/extents="
                        + masks.equals(masksAfter) + "/" + extentsBefore.equals(extentsAfter)
                        + ", outer-portal changed pixels=" + outerPixels
                        + ", inner-portal changed pixels=" + innerPortalPixels);
            saveScreenshot(context, targets.get(0), java.nio.file.Path.of("csp-nested-dragon-fireball.png"));
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Stock dragon fireball crossed inner plane {} with observed z {}; shared custom-quad draw delta {}; vanilla dragon-breath cloud present; outer/inner-portal changed pixels {}/{}; capture csp-nested-dragon-fireball.png",
                    innerPlane, observedZ, PortalProjectiles.customDrawCount() - customBefore,
                    outerPixels, innerPortalPixels);
        } finally {
            server.runCommand(OW + "kill @e[tag=csp_nested_dragon_fireball]");
            server.runCommand(N + "kill @e[tag=csp_nested_dragon_fireball]");
            server.runCommand(OW + "setblock 0 150 29 minecraft:air");
            fillPortal(server, B1);
        }
    }

    private static java.util.List<int[]> captureTargets(ClientGameTestContext context,
            java.util.List<com.mojang.blaze3d.pipeline.RenderTarget> targets) {
        var captures = new java.util.ArrayList<CompletableFuture<int[]>>(targets.size());
        for (int i = 0; i < targets.size(); i++) captures.add(new CompletableFuture<>());
        context.runOnClient(client -> {
            for (int i = 0; i < targets.size(); i++) {
                var result = captures.get(i);
                net.minecraft.client.Screenshot.takeScreenshot(targets.get(i), image -> {
                    try (image) {
                        var pixels = new int[image.getWidth() * image.getHeight()];
                        int at = 0;
                        for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++)
                            pixels[at++] = image.getPixel(x, y);
                        result.complete(pixels);
                    } catch (RuntimeException failure) { result.completeExceptionally(failure); }
                });
            }
        });
        context.waitFor(client -> captures.stream().allMatch(CompletableFuture::isDone), 40);
        return captures.stream().map(CompletableFuture::join).toList();
    }

    private static int changedPixels(int[] before, int[] after, PipScreenMask mask, int width) {
        if (before.length != after.length) return 0;
        int changed = 0;
        for (int i = 0; i < before.length; i++) {
            int x = i % width, y = i / width;
            if (!mask.containsPixel(x, y)) continue;
            int a = before[i], b = after[i];
            if (Math.abs((a >>> 16 & 255) - (b >>> 16 & 255))
                    + Math.abs((a >>> 8 & 255) - (b >>> 8 & 255))
                    + Math.abs((a & 255) - (b & 255)) >= 24) changed++;
        }
        return changed;
    }

    private static void saveScreenshot(ClientGameTestContext context,
            com.mojang.blaze3d.pipeline.RenderTarget target, java.nio.file.Path path) {
        var result = new CompletableFuture<Void>();
        context.runOnClient(client -> net.minecraft.client.Screenshot.takeScreenshot(target, image -> {
            try (image) {
                image.writeToFile(path);
                result.complete(null);
            } catch (IOException failure) { result.completeExceptionally(failure); }
        }));
        context.waitFor(client -> result.isDone(), 40);
        result.join();
    }

    private static void capture(ClientGameTestContext context, Runnable waitForChunks, TestServerContext server, Path cache,
                                PortalOpening viewer, PortalOpening destination, int z) {
        position(server, destination.dimension().equals("minecraft:overworld") ? OW : N, z, 0);
        context.waitFor(client -> client.level.dimension().identifier().toString().equals(destination.dimension())
                && client.gui.screen() == null && Math.abs(client.player.getZ() - z) < .03
                && PortalOpening.at(client.level, destination.corner()).filter(destination::equals).isPresent(), 240);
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

    private static double rootPortalPixels(Minecraft client) {
        var camera = client.gameRenderer.mainCamera();
        var target = client.gameRenderer.mainRenderTarget();
        if (camera == null || target == null) return Double.NaN;
        var mask = PipScreenMask.project(camera.getViewRotationProjectionMatrix(new Matrix4f()),
                PreviewSession.mask(OUTSIDE, camera.position(), 0),
                new com.versyi.clientsideportals.pip.PortalPixelPolicy.Framebuffer(target.width, target.height), null);
        return mask == null ? Double.NaN : mask.coverage().coveredPixels();
    }

    private static void position(TestServerContext server, String dimension, double z, float yaw) {
        server.runCommand(dimension + "tp @a 0.0 151 " + z + " " + yaw + " 0");
        server.runOnServer(instance -> {
            var player = instance.getPlayerList().getPlayers().getFirst();
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
        });
    }

    private static void marker(TestServerContext server, String dimension, String block, int x0, int z, int x1) {
        server.runCommand(dimension + "fill " + x0 + " 145 " + z + " " + x1 + " 158 " + z + " minecraft:" + block);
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

    private static void assertForeground(ClientGameTestContext context, TestServerContext server) {
        boolean alreadyHidden = context.computeOnClient(client -> client.gui.hud.isHidden());
        if (!alreadyHidden) context.runOnClient(client -> client.gui.hud.toggle());
        try {
            var before = awaitCenter(context, pixels -> pixels.lime >= 75,
                    "Expected the deepest green landmark in the control");
            server.runCommand(OW + "fill -1 151 0 1 153 0 minecraft:snow_block");
            context.waitFor(client -> client.level.getBlockState(new BlockPos(0, 152, 0))
                    .is(net.minecraft.world.level.block.Blocks.SNOW_BLOCK), 100);
            var blocked = awaitCenter(context, pixels -> pixels.white >= 75 && pixels.portalPalette == 0,
                    "Deep PIP pixels covered opaque nearer host terrain");
            server.runCommand(OW + "fill -1 151 0 1 153 0 minecraft:air");
            context.waitFor(client -> client.level.getBlockState(new BlockPos(0, 152, 0)).isAir(), 90);
            var revealed = awaitCenter(context, pixels -> pixels.lime >= 75,
                    "Deep PIP did not resume after removing near terrain");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP host depth witness: {} deepest pixels before, {} opaque host pixels with {} leaked palette pixels, {} deepest pixels restored",
                    before.lime, blocked.white, blocked.portalPalette, revealed.lime);
        } finally {
            if (!alreadyHidden) context.runOnClient(client -> client.gui.hud.toggle());
        }
    }

    private static CenterPixels awaitCenter(ClientGameTestContext context, Predicate<CenterPixels> expected,
                                            String failure) {
        CenterPixels latest = null;
        for (int frame = 0; frame < 30; frame++) {
            latest = sampleCenter(context);
            if (expected.test(latest)) return latest;
            context.waitTicks(1);
        }
        throw new AssertionError(failure + ": " + latest);
    }

    private record CenterPixels(int white, int lime, int portalPalette) {}

    private static CenterPixels sampleCenter(ClientGameTestContext context) {
        var result = new CompletableFuture<CenterPixels>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int white = 0, lime = 0, colored = 0;
                int x0 = image.getWidth() / 2, y0 = image.getHeight() / 2;
                for (int y = y0 - 4; y <= y0 + 4; y++) for (int x = x0 - 4; x <= x0 + 4; x++) {
                    int rgb = image.getPixel(x, y);
                    int r = rgb >>> 16 & 255, g = rgb >>> 8 & 255, b = rgb & 255;
                    if (r > 100 && Math.abs(r - g) < 15 && Math.abs(g - b) < 15) white++;
                    if (g >= 75 && g > r * 1.4 && g > b * 1.7) lime++;
                    if (r >= 75 && r > g * 1.9 && r > b * 1.8
                            || b >= 75 && b > r * 1.7 && b > g * 1.65
                            || r >= 75 && g >= 61 && r > b * 1.8 && g > b * 1.65 && r > g * .87
                            || g >= 75 && g > r * 1.4 && g > b * 1.7) colored++;
                }
                result.complete(new CenterPixels(white, lime, colored));
            } catch (RuntimeException failure) { result.completeExceptionally(failure); }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static int[] colors(ClientGameTestContext context) {
        var result = new CompletableFuture<int[]>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int[] colors = new int[4];
                for (int y = image.getHeight() / 8; y < image.getHeight() * 7 / 8; y++)
                    for (int x = image.getWidth() / 12; x < image.getWidth() * 11 / 12; x++) {
                        int pixel = image.getPixel(x, y);
                        int r = pixel >>> 16 & 255, g = pixel >>> 8 & 255, b = pixel & 255;
                        if (r >= 75 && r > g * 1.9 && r > b * 1.8) colors[0]++;
                        else if (b >= 75 && b > r * 1.7 && b > g * 1.65) colors[1]++;
                        else if (r >= 75 && g >= 61 && r > b * 1.8 && g > b * 1.65 && r > g * .87) colors[2]++;
                        else if (g >= 75 && g > r * 1.4 && g > b * 1.7) colors[3]++;
                    }
                result.complete(colors);
            } catch (RuntimeException error) { result.completeExceptionally(error); }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }
}
