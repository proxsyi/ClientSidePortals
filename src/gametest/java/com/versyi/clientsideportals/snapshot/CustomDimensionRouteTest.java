package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.dimension.DimensionVisualRegistry;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.WinScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.flat.FlatLayerInfo;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** A synthetic custom dimension using only Minecraft's stock registries and actual End transfers. */
@SuppressWarnings("UnstableApiUsage")
public final class CustomDimensionRouteTest implements FabricClientGameTest {
    private static final Identifier ID = Identifier.fromNamespaceAndPath("csp_fixture", "amber_vault");
    private static final ResourceKey<Level> DIMENSION = ResourceKey.create(Registries.DIMENSION, ID);
    private static final ResourceKey<LevelStem> STEM = ResourceKey.create(Registries.LEVEL_STEM, ID);
    private static final Identifier SKY_ID = Identifier.fromNamespaceAndPath("csp_fixture", "sky_meadow");
    private static final ResourceKey<Level> SKY = ResourceKey.create(Registries.DIMENSION, SKY_ID);
    private static final ResourceKey<LevelStem> SKY_STEM = ResourceKey.create(Registries.LEVEL_STEM, SKY_ID);
    private static final String CUSTOM = "execute in " + ID + " run ";
    private static final String SKY_EXEC = "execute in " + SKY_ID + " run ";
    private static final String END = "execute in minecraft:the_end run ";
    private static final BlockPos ENTRY = new BlockPos(4, 80, 4);
    private static final BlockPos EXIT = new BlockPos(103, 90, 2);
    private static final BlockPos MARKER = new BlockPos(7, 82, 11);

    @Override public void runTest(ClientGameTestContext context) {
        if (!Boolean.getBoolean("clientSidePortals.testCustomDimension")) return;
        int oldDistance = context.computeOnClient(client -> client.options.renderDistance().get());
        boolean oldBob = context.computeOnClient(client -> client.options.bobView().get());
        context.runOnClient(client -> {
            client.options.renderDistance().set(6);
            client.options.bobView().set(false);
            client.gui.hud.toggle();
        });
        try (var game = context.worldBuilder().adjustSettings(ui -> ui.updateDimensions((registries, dimensions) -> {
            var stems = new HashMap<>(dimensions.dimensions());
            var biomes = registries.lookupOrThrow(Registries.BIOME);
            stems.put(STEM, new LevelStem(stems.get(LevelStem.NETHER).type(), flat(biomes.getOrThrow(Biomes.WARPED_FOREST))));
            stems.put(SKY_STEM, new LevelStem(stems.get(LevelStem.OVERWORLD).type(), flat(biomes.getOrThrow(Biomes.PLAINS))));
            return new WorldDimensions(stems);
        })).create()) {
            var server = game.getServer();
            var dir = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT)
                    .resolve("client-side-portals").resolve("end-routes"));
            server.runCommand(CUSTOM + "forceload add 0 0 15 15");
            server.runOnServer(instance -> java.util.Objects.requireNonNull(instance.getLevel(DIMENSION)).getChunk(0, 0));
            server.runCommand(CUSTOM + "fill 2 79 2 11 79 13 minecraft:stone");
            // The spawn camera faces south (+Z). Fill its center with a known orange wall.
            server.runCommand(CUSTOM + "fill 4 80 11 10 87 11 minecraft:orange_concrete");
            server.runCommand(CUSTOM + "setblock 5 81 10 minecraft:glowstone");
            server.runCommand(CUSTOM + "setblock 9 81 10 minecraft:glowstone");
            server.runCommand(CUSTOM + "fill 3 80 3 5 80 5 minecraft:end_portal");
            server.runCommand("gamemode creative @a");
            server.runOnServer(instance -> {
                var player = instance.getPlayerList().getPlayers().getFirst();
                player.getAbilities().flying = true;
                player.onUpdateAbilities();
            });
            server.runCommand(CUSTOM + "spawnpoint @a 7 80 7 0 0");
            server.runCommand(CUSTOM + "tp @a 4.5 85 4.5 0 90");
            waitForLevel(context, DIMENSION, ENTRY);
            context.waitFor(client -> client.level.getBlockState(ENTRY).is(Blocks.END_PORTAL), 140);
            var entry = context.computeOnClient(client -> EndPortalPatch.at(client.level, ENTRY).orElseThrow());

            // Confirm a totally fresh route doesn't create meshes or choose the stock Overworld/End
            // just because the type and location are identifiable in the source level.
            context.waitTicks(45);
            PortalShowcaseCapture.still(context, "custom-unvisited-vanilla");
            context.runOnClient(client -> {
                if (PreviewSession.isActiveFor(client.level, entry))
                    throw new AssertionError("Unvisited custom portal unexpectedly presented destination data");
            });
            if (java.nio.file.Files.exists(NetherSnapshots.fileFor(dir, entry.key())))
                throw new AssertionError("Fresh custom portal wrote a cache before a confirmed crossing");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Fresh custom route retained vanilla before any remote terrain was observed");

            server.runOnServer(instance -> instance.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
            server.runCommand(CUSTOM + "tp @a 4.5 80 4.5 0 10");
            waitForLevel(context, Level.END, new BlockPos(100, 49, 0));
            var entryArrival = awaitArrival(context, dir, entry, Level.END);
            if (entryArrival.yaw() != 90 || entryArrival.pitch() != 10
                    || entryArrival.facingRule() == null || !Float.valueOf(0).equals(entryArrival.facingRule().pitchOffset()))
                throw new AssertionError("Custom-dimension stock entrance lost the native arrival policy");
            server.runCommand(END + "forceload add 96 0 111 15");
            server.runCommand(END + "fill 100 89 0 108 89 7 minecraft:stone");
            server.runCommand(END + "fill 102 90 1 104 90 3 minecraft:end_portal");
            server.runCommand(END + "tp @a 103.5 95 2.5 0 90");
            context.waitFor(client -> client.level.getBlockState(EXIT).is(Blocks.END_PORTAL), 140);
            var exit = context.computeOnClient(client -> EndPortalPatch.at(client.level, EXIT).orElseThrow());
            server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
            server.runCommand(END + "tp @a 103.5 90 2.5 47 30");
            waitForLevel(context, DIMENSION, MARKER);
            var returned = awaitArrival(context, dir, exit, DIMENSION);
            context.runOnClient(client -> {
                var saved = returned.region();
                var eye = returned.position().add(0, client.player.getEyeHeight(), 0);
                var actual = SnapshotAtmosphere.capture(client.level, eye);
                if (!saved.blockState(MARKER).orElseThrow().is(BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace("orange_concrete")))
                        || !saved.biomeAt(MARKER).equals(Biomes.WARPED_FOREST.identifier())
                        || saved.hasSkyLight() || actual.skybox() != Skybox.NONE
                        || saved.atmosphere().skybox() != actual.skybox()
                        || !saved.atmosphere().fogColor().equals(actual.fogColor(), 1e-4f)
                        || returned.position().distanceToSqr(client.player.position()) > 0.04
                        || returned.yaw() != client.player.getYRot() || returned.pitch() != client.player.getXRot())
                    throw new AssertionError("Custom stock destination pose, captured biome or atmosphere was lost");
            });
            // Navigate outside portal contact; re-use the actual cached route from the End.
            server.runCommand(END + "tp @a 103.5 92.6 2.5 0 90");
            waitForLevel(context, Level.END, EXIT);
            server.runOnServer(s -> {
                var player = s.getPlayerList().getPlayers().getFirst();
                player.getAbilities().flying = true;
                player.onUpdateAbilities();
            });
            context.waitFor(client -> PreviewSession.isActiveFor(client.level, exit)
                    && PreviewSession.remainingEndCoverage() == 0 && PreviewSession.activeTarget() != null, 440);
            context.waitTicks(8);
            PortalShowcaseCapture.still(context, "custom-observed-return");
            PortalShowcaseCapture.still(context, "custom-observed-return-target",
                    client -> PreviewSession.activeTarget().target());
            var pixels = new CompletableFuture<Integer>();
            context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
                try (image) {
                    int cx = image.getWidth() / 2, cy = image.getHeight() / 2;
                    int orange = 0;
                    for (int y = cy - 7; y <= cy + 7; y++) {
                        for (int x = cx - 7; x <= cx + 7; x++) {
                            int p = image.getPixel(x, y), r = p >>> 16 & 255, g = p >>> 8 & 255, b = p & 255;
                            if (r > g + 8 && g > b + 8 && r > 25) orange++;
                        }
                    }
                    pixels.complete(orange);
                } catch (RuntimeException failure) {
                    pixels.completeExceptionally(failure);
                }
            }));
            context.waitFor(client -> pixels.isDone(), 100);
            if (pixels.join() < 105)
                throw new AssertionError("Expected custom destination's orange wall through real aperture, got " + pixels.join() + "/225");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Stock End route for {} passed actual transfer, biome/fog/skylight, landing pose, and {} orange aperture pixels",
                    ID, pixels.join());
            checkCustomClimate(context, server, dir, exit);
        } finally {
            context.runOnClient(client -> {
                client.options.renderDistance().set(oldDistance);
                client.options.bobView().set(oldBob);
                client.gui.hud.toggle();
            });
        }
    }

    private static FlatLevelSource flat(net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> biome) {
        var settings = new FlatLevelGeneratorSettings(Optional.empty(), biome, List.of()).withBiomeAndLayers(
                List.of(new FlatLayerInfo(1, Blocks.BEDROCK), new FlatLayerInfo(2, Blocks.STONE)), Optional.empty(), biome);
        settings.updateLayers();
        return new FlatLevelSource(settings);
    }

    private static void checkCustomClimate(ClientGameTestContext context, TestServerContext server,
                                            Path dir, EndPortalPatch exit) {
        server.runCommand(SKY_EXEC + "forceload add -16 -16 31 31");
        server.runOnServer(instance -> java.util.Objects.requireNonNull(instance.getLevel(SKY)).getChunk(0, 0));
        server.runCommand(SKY_EXEC + "fill 1 79 1 13 79 13 minecraft:stone");
        server.runCommand(SKY_EXEC + "spawnpoint @a 7 80 7 0 0");
        server.runCommand(SKY_EXEC + "time set noon");
        server.runOnServer(instance -> instance.getPlayerList().getPlayers().getFirst().setPortalCooldown(0));
        long captures = EndSnapshotCapture.completedCount();
        server.runCommand(END + "tp @a 103.5 90 2.5");
        waitForLevel(context, SKY, MARKER);
        context.waitFor(client -> EndSnapshotCapture.completedCount() > captures, 300);
        var drySnapshot = awaitArrival(context, dir, exit, SKY).region();
        if (drySnapshot.weather().columns().isEmpty() || drySnapshot.weather().wet()
                || !SKY.equals(drySnapshot.weather().observedDimension()))
            throw new AssertionError("The custom snapshot did not capture dry geometry under its registered identity");

        // Change the actual fourth/fifth world's inputs after its departure. An
        // unrelated current host must not supply either the clock or its rain.
        server.runCommand(END + "tp @a 103.5 92.6 2.5 0 90");
        waitForLevel(context, Level.END, EXIT);
        server.runCommand(SKY_EXEC + "time set midnight");
        server.runOnServer(instance -> {
            var destination = instance.getLevel(SKY);
            var profile = DimensionVisualRegistry.observed(destination);
            if (!profile.hasTime() || profile.weatherScope() != DimensionVisualRegistry.WeatherScope.OBSERVED_DESTINATION
                    || !profile.dimension().equals(SKY)) throw new AssertionError("Custom level did not supply native capabilities");
            destination.getWeatherData().setRaining(true);
            destination.setRainLevel(1);
            instance.getLevel(Level.END).setRainLevel(0);
        });
        long before = PortalWeather.renderedPasses();
        context.waitFor(client -> {
            var reading = PreviewSession.renderedOverworld();
            return client.level.dimension().equals(Level.END) && !client.level.canHaveWeather()
                    && PreviewSession.isActiveFor(client.level, exit) && reading != null
                    && reading.observedRain() != null && reading.observedRain() > 0.99f
                    && Math.abs(Math.floorMod(reading.clockTime(), 24000) - 18000) < 80
                    && PortalWeather.renderedPasses() > before;
        }, 460);
        PortalShowcaseCapture.still(context, "custom-observed-climate-return");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Custom End return used the real {} native midnight and rendered its actual rain from a dry, unrelated End host",
                SKY_ID);
    }

    private static void waitForLevel(ClientGameTestContext context, ResourceKey<Level> dimension, BlockPos pos) {
        context.waitFor(client -> client.gui.screen() instanceof WinScreen || client.level != null
                && client.level.dimension().equals(dimension), 420);
        context.runOnClient(client -> {
            if (client.gui.screen() instanceof WinScreen credits) credits.onClose();
        });
        context.waitFor(client -> client.gui.screen() == null && client.player != null && client.level != null
                && client.level.dimension().equals(dimension) && client.level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4), 420);
    }

    private static SnapshotRegion.EndArrival awaitArrival(ClientGameTestContext context, Path dir,
                                                            EndPortalPatch source, ResourceKey<Level> dimension) {
        Path file = NetherSnapshots.fileFor(dir, source.key());
        context.waitFor(client -> java.nio.file.Files.isRegularFile(file), 420);
        var codec = PalettedContainer.codecRW(BlockState.CODEC, Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY),
                Blocks.AIR.defaultBlockState());
        try {
            var arrival = SnapshotRegion.readEnd(file, source, codec);
            if (!arrival.region().destinationDimension().equals(dimension.identifier().toString()))
                throw new AssertionError("Unexpected real route destination " + arrival.region().destinationDimension());
            // Exact position alone is not sufficient: the same tiles in another
            // dimension must not reuse this confirmed route.
            var wrong = new EndPortalPatch("csp_fixture:unrelated", source.tiles());
            try {
                SnapshotRegion.readEnd(file, wrong, codec);
                throw new AssertionError("End snapshot was accepted under another source dimension");
            } catch (IOException expected) {
                // Required foreign route rejection.
            }
            return arrival;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
