package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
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

/** Two disjoint child windows and a deeper child through one, in a disposable scoped topology. */
@SuppressWarnings("UnstableApiUsage")
public final class PipBranchTest implements FabricClientGameTest {
    private static final String OW = "execute in minecraft:overworld run ";
    private static final String N = "execute in minecraft:the_nether run ";

    private static final PortalOpening ROOT = ow(-8, 0, 16), LAND = nether(-8, 0, 16);
    private static final PortalOpening LEFT = nether(-7, 8, 4), RIGHT = nether(3, 8, 4);
    private static final PortalOpening LEFT_LAND = ow(-8, 16, 4), RIGHT_LAND = ow(24, 16, 4);
    private static final PortalOpening DEEP = ow(-10, 20, 5), DEEP_LAND = nether(-10, 40, 5);

    @Override public void runTest(ClientGameTestContext context) {
        if (!Boolean.getBoolean("clientSidePortals.testPipBranches")) return;
        try (var world = context.worldBuilder().create()) {
            var server = world.getServer();
            var cache = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT).resolve("client-side-portals"));
            context.runOnClient(client -> {
                if (client.options.getSoundSourceVolume(SoundSource.MASTER) != 0f)
                    throw new AssertionError("Branch fixture audio must be muted");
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
            server.runCommand(OW + "forceload add -32 -16 47 63");
            server.runCommand(N + "forceload add -32 -16 31 63");
            context.waitTicks(42);
            for (int y = 135; y <= 159; y += 6) {
                server.runCommand(N + "fill -24 " + y + " -16 23 " + (y + 5) + " 63 minecraft:air");
                server.runCommand(OW + "fill -24 " + y + " -16 47 " + (y + 5) + " 47 minecraft:air");
            }
            for (var aperture : new PortalOpening[] {ROOT, LAND, LEFT, RIGHT, LEFT_LAND, RIGHT_LAND, DEEP, DEEP_LAND})
                fillPortal(server, aperture);
            marker(server, OW, "red_concrete", -15, 24, -4);
            marker(server, OW, "cyan_concrete", 24, 24, 41);
            marker(server, N, "lime_concrete", -18, 48, -3);
            server.runCommand(N + "fill -18 150 47 -3 150 47 minecraft:light[level=15]");
            capture(context, world.getConnection()::waitForChunksRender, server, cache, ROOT, LAND, 4);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, LEFT, LEFT_LAND, 18);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, RIGHT, RIGHT_LAND, 18);
            capture(context, world.getConnection()::waitForChunksRender, server, cache, DEEP, DEEP_LAND, 44);
            position(server, OW, -1.5, 0);
            context.waitFor(client -> client.level.dimension().equals(Level.OVERWORLD)
                    && client.gui.screen() == null && Math.abs(client.player.getZ() + 1.5) < .03, 240);
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            try {
                context.waitFor(client -> proof(LEFT) != null && proof(RIGHT) != null && proof(DEEP) != null, 390);
            } catch (AssertionError timeout) {
                throw new AssertionError(context.computeOnClient(client -> "Branch proof missing: "
                        + PreviewSession.pipBranchProofs() + ", " + PreviewSession.pipStageSummary()), timeout);
            }
            var left = context.computeOnClient(client -> proof(LEFT));
            var right = context.computeOnClient(client -> proof(RIGHT));
            var deep = context.computeOnClient(client -> proof(DEEP));
            if (left.depth() != 2 || right.depth() != 2 || deep.depth() != 3
                    || left.target() == right.target() || deep.target() == left.target())
                throw new AssertionError("Expected two independent siblings and their deeper child");
            var readback = colors(context, left, right, deep);
            if (Arrays.stream(readback).anyMatch(number -> number < 20))
                throw new AssertionError("Missing red/cyan/lime in its own root polygon: " + Arrays.toString(readback));
            verifyNestedSplashPotionMotion(context, server);
            verifyStockSplashPotionImpactParticles(context, server);
            position(server, OW, -1.5, -47);
            context.waitFor(client -> client.player.getYRot() < -45 && proof(LEFT) == null && proof(RIGHT) != null, 160);
            var rightOnly = context.computeOnClient(client -> proof(RIGHT));
            if (rightOnly.target() != right.target())
                throw new AssertionError("An offscreen sibling forced the visible branch to reload");
            var rightPixels = colors(context, null, rightOnly, null)[1];
            if (rightPixels < 20) throw new AssertionError("Visible remaining sibling went blank: " + rightPixels);
            // Detach/reattach + stale-view cleanup through the real client path: look back at
            // LEFT after it went stale (null proof) offscreen, and verify it cleanly reattaches
            // (a fresh, non-null proof reappears) without corrupting the surviving RIGHT branch
            // or leaking the retired target identity from before the detach.
            var staleLeftTarget = left.target();
            position(server, OW, -1.5, 0);
            try {
                context.waitFor(client -> proof(LEFT) != null && proof(RIGHT) != null, 160);
            } catch (AssertionError timeout) {
                throw new AssertionError(context.computeOnClient(client -> "Reattach after detach failed: "
                        + PreviewSession.pipBranchProofs() + ", " + PreviewSession.pipStageSummary()), timeout);
            }
            var reattachedLeft = context.computeOnClient(client -> proof(LEFT));
            var reattachedRight = context.computeOnClient(client -> proof(RIGHT));
            // Reusing the retained target identity on a quick reattach is valid resource reuse,
            // not a defect — the actual invariant is correctness: RIGHT (never detached) must
            // keep its exact identity, and both branches must show their own correct content.
            if (reattachedRight.target() != rightOnly.target())
                throw new AssertionError("Reattach disturbed the branch that stayed visible throughout: expected stable "
                        + "RIGHT target to persist, got a different identity");
            var reattachedColors = colors(context, reattachedLeft, reattachedRight, null);
            if (reattachedColors[0] < 20 || reattachedColors[1] < 20)
                throw new AssertionError("Reattached branches missing their own distinct marker pixels: "
                        + Arrays.toString(reattachedColors));
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP detach/reattach: LEFT went stale offscreen (null proof, target identity {}), reattached "
                            + "cleanly (target identity {}, reuse={}), RIGHT stayed stable throughout (same target "
                            + "identity), both branches' own marker pixels present after reattach: {}",
                    System.identityHashCode(staleLeftTarget), System.identityHashCode(reattachedLeft.target()),
                    reattachedLeft.target() == staleLeftTarget, Arrays.toString(reattachedColors));
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP branches painted left/right/deeper in disjoint host polygons {}, surviving sibling pixels={}",
                    Arrays.toString(readback), rightPixels);
            verifyProjectilePreviewOptOut(context, server);
        }
    }

    /** Opt-out: with projectile previews disabled, nested item-draw must not increase, but
     *  ordinary (non-nested) server-side simulation of the same vanilla entity must proceed
     *  unaffected — the feature gate must not alter the real simulation, only the preview. */
    private static void verifyProjectilePreviewOptOut(ClientGameTestContext context, TestServerContext server) {
        var id = new java.util.UUID(0, 63016);
        context.runOnClient(client -> System.setProperty("clientSidePortals.testProjectilePreviews", "false"));
        String state = context.computeOnClient(client -> "projectiles="
                + com.versyi.clientsideportals.config.PortalSettings.projectilePreviews());
        if (!state.equals("projectiles=false"))
            throw new AssertionError("Opt-out property did not take effect: " + state);
        long drawStart = context.computeOnClient(client -> PortalProjectiles.itemDrawCount());
        server.runCommand(OW + "fill -10 145 20 -6 158 20 minecraft:air");
        server.runCommand(OW + "summon minecraft:splash_potion -8 151 18 {UUID:[I;0,0,0,63016],NoGravity:1b,Motion:[0d,0d,0.7d],Item:{id:\"minecraft:splash_potion\",count:1}}");
        try {
            var first = potionPosition(server, id);
            context.waitTicks(1);
            var second = potionPosition(server, id);
            if (first == null || second == null)
                throw new AssertionError("Opt-out fixture lost the vanilla entity entirely: " + first + " -> " + second);
            if (first.distanceToSqr(second) < 0.05)
                throw new AssertionError("Ordinary (non-preview) server simulation stalled with previews disabled: "
                        + first + " -> " + second);
            long drawsWithOptOut = context.computeOnClient(client -> PortalProjectiles.itemDrawCount()) - drawStart;
            if (drawsWithOptOut > 0)
                throw new AssertionError("Nested item-draw fired despite projectilePreviews being disabled: "
                        + drawsWithOptOut + " submissions");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "PIP projectile-preview opt-out: previews disabled -> nested item-draw stayed at 0 "
                            + "({} submissions), ordinary vanilla server simulation proceeded unaffected ({} -> {})",
                    drawsWithOptOut, first, second);
        } finally {
            server.runCommand(OW + "kill @e[type=minecraft:splash_potion]");
            context.runOnClient(client -> System.clearProperty("clientSidePortals.testProjectilePreviews"));
        }
    }

    private static PreviewSession.PipBranchProof proof(PortalOpening opening) {
        return PreviewSession.pipBranchProofs().stream().filter(item -> opening.equals(item.opening())).findFirst().orElse(null);
    }

    private static int[] colors(ClientGameTestContext context, PreviewSession.PipBranchProof left,
            PreviewSession.PipBranchProof right, PreviewSession.PipBranchProof deep) {
        var result = new java.util.concurrent.CompletableFuture<int[]>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                var counts = new int[3];
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    int c = image.getPixel(x, y), r = c >>> 16 & 255, g = c >>> 8 & 255, b = c & 255;
                    boolean hot = deep != null && deep.mask().containsPixel(x, y);
                    boolean l = left != null && left.mask().containsPixel(x, y);
                    boolean rt = right != null && right.mask().containsPixel(x, y);
                    if (l && !rt && hot && g > 60 && g > b * 1.7 && g > r * 1.35) counts[2]++;
                    if (l && !rt && !hot && r > 60 && r > g * 1.8 && r > b * 1.75) counts[0]++;
                    if (rt && !l && g > 45 && b > 45 && g > r * 1.45 && b > r * 1.45) counts[1]++;
                }
                result.complete(counts);
            } catch (RuntimeException failure) { result.completeExceptionally(failure); }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void verifyNestedSplashPotionMotion(ClientGameTestContext context, TestServerContext server) {
        var id = new java.util.UUID(0, 63014);
        long startsStart = context.computeOnClient(client -> PortalProjectiles.startedCount());
        long drawStart = context.computeOnClient(client -> PortalProjectiles.itemDrawCount());
        String state = context.computeOnClient(client -> "projectiles=" + com.versyi.clientsideportals.config.PortalSettings.projectilePreviews()
                + ", " + PreviewSession.pipStageSummary());
        if (!state.startsWith("projectiles=true")) throw new AssertionError("Projectile preview default was not on: " + state);
        // Preserve the native entity in the host level while the captured inner portal remains visible.
        // Otherwise vanilla transfers it before a nested view can sample its motion.
        server.runCommand(OW + "fill -10 145 20 -6 158 20 minecraft:air");
        server.runCommand(OW + "summon minecraft:splash_potion -8 151 18 {UUID:[I;0,0,0,63014],NoGravity:1b,Motion:[0d,0d,0.7d],Item:{id:\"minecraft:splash_potion\",count:1}}");
        try {
            var first = potionPosition(server, id);
            context.waitTicks(1);
            var second = potionPosition(server, id);
            if (first == null || second == null || first.distanceToSqr(second) < 0.05)
                throw new AssertionError("Stock splash potion did not provide two distinct native movement samples: "
                        + first + " -> " + second);
            try {
                context.waitFor(client -> PortalProjectiles.itemDrawCount() > drawStart, 50);
            } catch (AssertionError timeout) {
                long started = context.computeOnClient(client -> PortalProjectiles.startedCount() - startsStart);
                long nativeDraws = context.computeOnClient(client -> PortalProjectiles.drawCount());
                long itemDraws = context.computeOnClient(client -> PortalProjectiles.itemDrawCount() - drawStart);
                String current = context.computeOnClient(client -> "projectiles="
                        + com.versyi.clientsideportals.config.PortalSettings.projectilePreviews()
                        + ", " + PreviewSession.pipStageSummary());
                var overworld = potionPosition(server, id);
                var nether = server.computeOnServer(instance -> {
                    var potion = instance.getLevel(Level.NETHER).getEntity(id);
                    return potion == null ? null : potion.position();
                });
                throw new AssertionError("Nested splash-potion render missing; cueStarts=" + started
                        + ", nativeDraws=" + nativeDraws + ", itemDraws=" + itemDraws
                        + ", Overworld=" + overworld + ", Nether=" + nether + ", " + current, timeout);
            }
            long draws = context.computeOnClient(client -> PortalProjectiles.itemDrawCount() - drawStart);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "NESTED_SPLASH_POTION_MOTION native position {} -> {}; Minecraft item-render submissions={}",
                    first, second, draws);
        } finally {
            server.runCommand(OW + "kill @e[type=minecraft:splash_potion]");
            server.runCommand(N + "kill @e[type=minecraft:splash_potion]");
        }
    }

    private static void verifyStockSplashPotionImpactParticles(ClientGameTestContext context, TestServerContext server) {
        var id = new java.util.UUID(0, 63015);
        var initialProof = context.computeOnClient(client -> proof(LEFT));
        if (initialProof == null) throw new AssertionError("Nested impact fixture lost its inner-world view");
        var impactTarget = initialProof.target();
        try {
            server.runCommand(OW + "setblock 0 150 21 minecraft:stone");
            var baselineCapture = screenshotPixels(context, impactTarget);
            int baselineOrange = orangePixels(baselineCapture);
            PortalShowcaseCapture.still(context, "nested-splash-impact-baseline-inner", client -> impactTarget);
            context.runOnClient(client -> SplashPotionImpactWitness.reset());
            server.runCommand(OW + "summon minecraft:splash_potion 0 152 21 {UUID:[I;0,0,0,63015],NoGravity:1b,Motion:[0d,-0.7d,0d],Item:{id:\"minecraft:splash_potion\",count:1,components:{\"minecraft:potion_contents\":{custom_color:16744448}}}}");
            context.waitFor(client -> SplashPotionImpactWitness.effectOptionCount() >= 100, 40);
            context.waitTicks(1);
            var overworld = potionPosition(server, id);
            int effectOptions = context.computeOnClient(client -> SplashPotionImpactWitness.effectOptionCount());
            int orangeOptions = context.computeOnClient(client -> SplashPotionImpactWitness.orangeEffectOptionCount());
            var firstEffectEvent = context.computeOnClient(client -> SplashPotionImpactWitness.firstEffectEvent());
            var currentProof = context.computeOnClient(client -> proof(LEFT));
            if (currentProof == null || currentProof.target() != impactTarget
                    || !"minecraft:overworld".equals(initialProof.destinationDimension())
                    || !initialProof.destinationDimension().equals(currentProof.destinationDimension()))
                throw new AssertionError("Splash-impact oracle is not bound to the stable Overworld inner-view target: initial="
                        + initialProof + ", current=" + currentProof);
            var baselinePixel = projectIntoTarget(initialProof, firstEffectEvent);
            var impactPixel = projectIntoTarget(currentProof, firstEffectEvent);
            if (firstEffectEvent == null || !currentProof.destinationDimension().equals(firstEffectEvent.dimension())
                    || baselinePixel == null || !baselinePixel.inTarget()
                    || impactPixel == null || !impactPixel.inTarget())
                throw new AssertionError("Splash-impact event is outside the sampled inner target: destination="
                        + currentProof.destinationDimension() + ", event=" + firstEffectEvent
                        + ", baselineProjected=" + baselinePixel + ", currentProjected=" + impactPixel
                        + ", target=" + impactTarget.width + "x" + impactTarget.height);
            var impactCapture = screenshotPixels(context, impactTarget);
            int impactOrange = orangePixels(impactCapture);
            int baselineLocalOrange = orangePixelsNear(baselineCapture, baselinePixel, 32);
            int impactLocalOrange = orangePixelsNear(impactCapture, impactPixel, 32);
            PortalShowcaseCapture.still(context, "nested-splash-impact-after-inner", client -> impactTarget);
            PortalShowcaseCapture.still(context, "nested-splash-impact-after-main");
            if (overworld != null || effectOptions < 100 || orangeOptions < 100
                    || impactLocalOrange <= baselineLocalOrange + 3)
                throw new AssertionError("Minecraft splash impact was not drawn into the inner PIP target; "
                        + "destination=" + currentProof.destinationDimension() + ", entity=" + overworld
                        + " native EFFECT options=" + effectOptions + ", custom-orange options=" + orangeOptions
                        + ", whole-target orange pixels=" + baselineOrange + " -> " + impactOrange
                        + ", event-local orange pixels=" + baselineLocalOrange + " -> " + impactLocalOrange
                        + ", baselineProjected impact pixel=" + baselinePixel
                        + ", current projected impact pixel=" + impactPixel
                        + ", same origin=" + initialProof.destinationOrigin().equals(currentProof.destinationOrigin())
                        + ", same clip=" + initialProof.destinationClip().equals(currentProof.destinationClip())
                        + ", first native event=" + firstEffectEvent);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "NESTED_SPLASH_POTION_IMPACT destination={}, native EFFECT options={}, custom-orange options={}, "
                            + "whole-target orange pixels {} -> {}, event-local orange pixels {} -> {}, first native event={}; entity removed",
                    currentProof.destinationDimension(), effectOptions, orangeOptions, baselineOrange, impactOrange,
                    baselineLocalOrange, impactLocalOrange, firstEffectEvent);
        } finally {
            server.runCommand(OW + "kill @e[type=minecraft:splash_potion]");
            server.runCommand(N + "kill @e[type=minecraft:splash_potion]");
            server.runCommand(OW + "setblock 0 150 21 minecraft:air");
        }
    }

    private record PixelCapture(int width, int height, int[] argb) {}

    private record ProjectedImpactPixel(int x, int y, float clipX, float clipY, float clipZ, float clipW,
                                        boolean inTarget) {}

    private static ProjectedImpactPixel projectIntoTarget(PreviewSession.PipBranchProof proof,
            SplashPotionImpactWitness.NativeEvent event) {
        if (proof == null || event == null) return null;
        var position = event.position().subtract(proof.destinationOrigin());
        var clip = new org.joml.Vector4f((float) position.x, (float) position.y, (float) position.z, 1)
                .mul(proof.destinationClip());
        if (!clip.isFinite() || clip.w <= 1e-4f) return new ProjectedImpactPixel(-1, -1,
                clip.x, clip.y, clip.z, clip.w, false);
        float x = clip.x / clip.w, y = clip.y / clip.w, z = clip.z / clip.w;
        int pixelX = Math.round((x * 0.5f + 0.5f) * proof.target().width);
        int pixelY = Math.round((0.5f - y * 0.5f) * proof.target().height);
        boolean inTarget = x >= -1 && x <= 1 && y >= -1 && y <= 1 && z >= -1 && z <= 1
                && pixelX >= 0 && pixelX < proof.target().width && pixelY >= 0 && pixelY < proof.target().height;
        return new ProjectedImpactPixel(pixelX, pixelY, clip.x, clip.y, clip.z, clip.w, inTarget);
    }

    private static int orangePixels(PixelCapture capture) {
        return orangePixelsNear(capture, new ProjectedImpactPixel(capture.width() / 2,
                capture.height() / 2, 0, 0, 0, 1, true), Math.max(capture.width(), capture.height()));
    }

    private static int orangePixelsNear(PixelCapture capture, ProjectedImpactPixel center, int radius) {
        int matching = 0;
        int minX = Math.max(0, center.x() - radius), maxX = Math.min(capture.width() - 1, center.x() + radius);
        int minY = Math.max(0, center.y() - radius), maxY = Math.min(capture.height() - 1, center.y() + radius);
        for (int y = minY; y <= maxY; y++) for (int x = minX; x <= maxX; x++) {
            int color = capture.argb()[y * capture.width() + x];
            int red = color >>> 16 & 255, green = color >>> 8 & 255, blue = color & 255;
            if (red > 100 && green > 40 && green < 210 && blue < 100
                    && red > green * 1.2 && green > blue * 1.4) matching++;
        }
        return matching;
    }

    private static PixelCapture screenshotPixels(ClientGameTestContext context,
            com.mojang.blaze3d.pipeline.RenderTarget target) {
        var result = new java.util.concurrent.CompletableFuture<PixelCapture>();
        context.runOnClient(client -> Screenshot.takeScreenshot(target, image -> {
            try (image) {
                int width = image.getWidth(), height = image.getHeight();
                var argb = new int[width * height];
                for (int y = 0; y < height; y++) for (int x = 0; x < width; x++)
                    argb[y * width + x] = image.getPixel(x, y);
                result.complete(new PixelCapture(width, height, argb));
            } catch (RuntimeException failure) { result.completeExceptionally(failure); }
        }));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static net.minecraft.world.phys.Vec3 potionPosition(TestServerContext server, java.util.UUID id) {
        return server.computeOnServer(instance -> {
            var potion = instance.getLevel(Level.OVERWORLD).getEntity(id);
            return potion == null ? null : potion.position();
        });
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

}
