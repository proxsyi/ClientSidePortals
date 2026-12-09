package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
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
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

@SuppressWarnings("UnstableApiUsage")
public final class EndRouteTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.irisNetherFixtureOnly")) return;
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")
                && !Boolean.getBoolean("clientSidePortals.requireIrisShader")) return;
        if (Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0 && !PortalShowcaseCapture.enabled()) return;
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            var server = game.getServer();
            var dir = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT)
                    .resolve("client-side-portals").resolve("end-routes"));
            server.runCommand("fill 2 79 2 8 79 8 minecraft:stone");
            server.runCommand("tp @a 7.5 80 7.5");
            server.runCommand("spawnpoint @a 7 80 7");
            server.runCommand("fill 13 80 8 19 84 12 minecraft:stone hollow");
            server.runCommand("setblock 15 81 10 minecraft:glowstone");
            server.runCommand("fillbiome 12 80 8 19 87 12 minecraft:swamp");
            server.runCommand("fill 3 80 3 5 80 5 minecraft:end_portal");
            context.waitFor(client -> client.level != null && client.level.getBlockState(new BlockPos(4, 80, 4))
                    .is(Blocks.END_PORTAL), 300);
            long initialCaptures = EndSnapshotCapture.completedCount();
            var entrance = context.computeOnClient(client -> EndPortalPatch.at(client.level, new BlockPos(4, 80, 4)).orElseThrow());
            server.runCommand("tp @a 4.5 80 4.5");
            context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.END), 400);
            context.waitFor(client -> EndSnapshotCapture.completedCount() > initialCaptures, 400);
            var endRoute = assertRoute(dir, entrance, "minecraft:the_end", 9);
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
            context.waitTicks(310); // Let the native arrival cooldown expire.
            long previous = EndSnapshotCapture.completedCount();
            server.runCommand("execute in minecraft:the_end run tp @a 102.5 90 1.5");
            context.waitFor(client -> client.gui.screen() instanceof WinScreen
                    || client.level != null && client.level.dimension().equals(Level.OVERWORLD), 400);
            context.runOnClient(client -> {
                if (client.gui.screen() instanceof WinScreen credits) credits.onClose();
            });
            context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.OVERWORLD), 400);
            context.waitFor(client -> EndSnapshotCapture.completedCount() > previous, 400);
            var returnRoute = assertRoute(dir, exit, "minecraft:overworld", 8);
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
            server.runCommand("tp @a 4.5 89 4.5 0 90");
            server.runOnServer(instance -> {
                var player = instance.getPlayerList().getPlayers().getFirst();
                player.getAbilities().flying = true;
                player.onUpdateAbilities();
            });
            context.waitFor(client -> client.player != null && client.player.getY() > 88.5
                    && client.player.getXRot() == 90 && client.player.getAbilities().flying, 160);
            context.waitTicks(6);
            int[] vanilla = sampleCenter(context);
            long frames = context.computeOnClient(client -> PreviewSession.endFrameCount());
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            context.waitFor(client -> PreviewSession.isActiveFor(client.level, entrance)
                    && PreviewSession.endFrameCount() > frames + 3, 200);
            int[] cached = sampleCenter(context);
            int changed = 0;
            for (int i = 0; i < vanilla.length; i++) if (vanilla[i] != cached[i]) changed++;
            if (changed < 90) throw new AssertionError("End preview did not change the in-world portal pixels: " + changed);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Automatic End preview changed {} of {} pixel samples in the horizontal aperture", changed, vanilla.length);
            if (Boolean.getBoolean("clientSidePortals.requireIrisShader")) {
                IrisShaderActivationTest.verifyIsolatedSurface(context, "End-bound");
                verifyIrisEndForeground(context, server, entrance);
            }
            PortalShowcaseCapture.still(context, "end-preview");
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
            server.runCommand("execute in minecraft:the_end run tp @a 102.5 98 1.5 0 90");
            context.waitFor(client -> client.level.dimension().equals(Level.END)
                    && client.player.getY() > 97.5 && client.player.getXRot() == 90
                    && client.level.getBlockState(new BlockPos(102, 90, 1)).is(Blocks.END_PORTAL), 240);
            context.waitTicks(8);
            int[] returnVanilla = sampleCenter(context);
            long returningFrames = context.computeOnClient(client -> PreviewSession.endFrameCount());
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            context.waitFor(client -> PreviewSession.isActiveFor(client.level, exit)
                    && PreviewSession.endFrameCount() > returningFrames + 3, 200);
            int[] returnPixels = sampleCenter(context);
            int returnChanged = 0;
            for (int i = 0; i < returnPixels.length; i++) if (returnPixels[i] != returnVanilla[i]) returnChanged++;
            if (returnChanged < 90 || EndSnapshotCapture.completedCount() != routeCount)
                throw new AssertionError("Return preview missing or nonportal teleport recorded: " + returnChanged);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Automatic End return preview changed {} of {} pixel samples without altering the cached route",
                    returnChanged, returnPixels.length);
            PortalShowcaseCapture.still(context, "end-return-preview");
        }
    }

    private static void verifyIrisEndForeground(ClientGameTestContext context,
                                                 net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server,
                                                 EndPortalPatch entrance) {
        var blocker = new BlockPos(4, 81, 4);
        context.runOnClient(client -> {
            AutomaticPreviews.enable(false);
            PreviewSession.stop();
        });
        // At the closer altitude the center ray is blocked, while a side ray
        // still sees the surrounding aperture and keeps a real preview active.
        server.runCommand("tp @a 4.5 83.5 4.5 0 90");
        server.runCommand("setblock 4 81 4 minecraft:white_concrete");
        try {
            context.waitFor(client -> Math.abs(client.player.getY() - 83.5) < 0.1
                    && client.level.getBlockState(blocker).is(Blocks.CONCRETE.white()), 100);
            context.waitTicks(10);
            int[] foreground = sampleCenter(context);
            context.waitTicks(8);
            int[] control = sampleCenter(context); // Unchanged scene, temporal shader history may still drift.
            long frames = context.computeOnClient(client -> PreviewSession.endFrameCount());
            context.runOnClient(client -> AutomaticPreviews.enable(true));
            context.waitFor(client -> PreviewSession.isActiveFor(client.level, entrance)
                    && PreviewSession.endFrameCount() > frames + 3, 200);
            int[] withPreview = sampleCenter(context);
            int exact = 0, withinControl = 0, maxDrift = 0;
            for (int i = 0; i < foreground.length; i++) {
                int idleDrift = irisColorDistance(foreground[i], control[i]);
                int activeDrift = irisColorDistance(control[i], withPreview[i]);
                maxDrift = Math.max(maxDrift, idleDrift);
                if (activeDrift == 0) exact++;
                // A small rounding or temporal shader change cannot hide a surface overdraw.
                // Bound the per-pixel control so an unstable pack cannot mask a real change.
                if (activeDrift <= Math.clamp(idleDrift + 1, 2, 7)) withinControl++;
            }
            int stable = IrisShaderActivationTest.usesSyntheticPack() ? exact : withinControl;
            if (stable < foreground.length * 0.97)
                throw new AssertionError("Iris End preview changed its opaque foreground beyond measured drift: "
                        + stable + "/" + foreground.length + ", exact=" + exact + ", max idle=" + maxDrift);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Iris End foreground remained in front of the composed portal: {}/{} preserved, {} exact, max idle RGB drift {}",
                    stable, foreground.length, exact, maxDrift);
            PortalShowcaseCapture.still(context, "iris-end-foreground");
        } finally {
            server.runCommand("setblock 4 81 4 minecraft:air");
            server.runCommand("tp @a 4.5 89 4.5 0 90");
            context.runOnClient(client -> AutomaticPreviews.enable(true));
        }
        context.waitFor(client -> client.level.getBlockState(blocker).isAir()
                && client.player.getY() > 88.5, 100);
        context.waitTicks(10);
    }

    private static int irisColorDistance(int left, int right) {
        int distance = 0;
        for (int shift = 0; shift <= 16; shift += 8)
            distance = Math.max(distance, Math.abs(((left >>> shift) & 255) - ((right >>> shift) & 255)));
        return distance;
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
            int live = resolver.getColor(fresh.value(), point.getX(), point.getZ());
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
        var result = new CompletableFuture<int[]>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int cx = image.getWidth() / 2, cy = image.getHeight() / 2;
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
                    .info("End route saved {} exact portal tiles and native terrain from {} to {}",
                            tileCount, viewer.dimension(), target);
            return arrival;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
