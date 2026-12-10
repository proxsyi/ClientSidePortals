package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import com.versyi.clientsideportals.transition.PortalTransitions;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.HashSet;
import java.util.concurrent.CompletableFuture;

@SuppressWarnings("UnstableApiUsage")
public final class DestinationWeatherTest implements FabricClientGameTest {
    private static final String FOCUSED = "clientSidePortals.testDestinationPrecipitation";
    private static final String NETHER = "execute in minecraft:the_nether run ";
    private static final PortalOpening NETHER_PORTAL = new PortalOpening("minecraft:the_nether",
            new BlockPos(4, 49, 4), Direction.Axis.X, 2, 3);
    private static final Vec3 ORIGIN = new Vec3(0, 80, 0);
    private static final Vec3 EYE = new Vec3(0.5, 2.62, 0.5);
    private static final int W = 192;
    private static final int H = 108;
    private static final Vector4f OPEN = new Vector4f(0, 0, 0, 1);
    private static final Vector4f REJECT = new Vector4f(0, 0, 0, -1);
    private static final List<Vector3fc> APERTURE = List.of(new Vector3f(-0.6f, -0.6f, 0.5f),
            new Vector3f(0.6f, -0.6f, 0.5f), new Vector3f(0.6f, 0.6f, 0.5f),
            new Vector3f(-0.6f, 0.6f, 0.5f));

    @Override
    public void runTest(ClientGameTestContext context) {
        boolean focused = Boolean.getBoolean(FOCUSED);
        if (!focused && !SnapshotWeather.developmentOverride()) return;
        if (focused && !context.computeOnClient(client -> SnapshotWeather.enabled()
                && !SnapshotWeather.developmentOverride())) {
            throw new AssertionError("The isolated weather fixture must use the ordinary on-by-default setting");
        }
        try (var game = context.worldBuilder().create()) {
            var server = game.getServer();
            var connection = game.getConnection();
            connection.waitForChunksRender();
            context.runOnClient(c -> IrisRouteFixture.verify());
            server.runCommand("forceload add -16 -16 16 16");
            context.waitTicks(32);
            server.runCommand("gamerule minecraft:advance_time false");
            server.runCommand("time set noon");
            server.runCommand("weather clear");
            server.runCommand("fill -14 80 -14 14 80 14 minecraft:stone");
            server.runCommand("fill -3 93 3 -1 93 5 minecraft:stone");
            server.runCommand("fillbiome -14 64 -14 -1 111 14 minecraft:plains");
            server.runCommand("fillbiome 0 64 -14 14 111 14 minecraft:snowy_plains");
            server.runCommand("tp @a 0.5 81 0.5 0 0");
            context.waitFor(client -> client.player.getY() >= 81 && client.level.getRainLevel(1) == 0
                    && client.levelRenderer.hasRenderedAllSections(), 120);
            var dryObservation = context.computeOnClient(DestinationWeatherTest::capture);
            if (dryObservation.wet()) throw new AssertionError("Clear Overworld captured weather");

            server.runCommand("weather rain");
            context.waitFor(client -> client.level.getRainLevel(1) > 0.9f, 180);
            var observed = context.computeOnClient(DestinationWeatherTest::capture);
            var rain = observed.columns().stream().filter(c -> !c.snow()).toList();
            var snow = observed.columns().stream().filter(SnapshotWeather.Column::snow).toList();
            if (rain.isEmpty() || snow.isEmpty() || rain.stream().noneMatch(c -> c.x() == -2 && c.z() == 4
                    && c.topOfOccluder() == 94))
                throw new AssertionError("Live Overworld did not capture mixed precipitation and roof occlusion");

            int oldRadius = context.computeOnClient(client -> client.options.weatherRadius().get());
            try {
                context.runOnClient(client -> client.options.weatherRadius().set(10));
                saveNative(context, "native-mixed");
                int[] dry = render(context, dryObservation, OPEN, 0, "preview-dry");
                int[] absent = render(context, SnapshotWeather.DRY, OPEN, 0);
                int[] wet = render(context, observed, OPEN, 0, "preview-mixed");
                int[] moving = render(context, observed, OPEN, 350_000_000L, "preview-mixed-later");
                int[] clipped = render(context, observed, REJECT, 0);
                int[] occluded = render(context, observed, OPEN, 0, true);
                int[] rainOnly = render(context, subset(observed, rain), OPEN, 0, "preview-rain");
                int[] snowOnly = render(context, subset(observed, snow), OPEN, 0, "preview-snow");
                if (!java.util.Arrays.equals(dry, absent) || !java.util.Arrays.equals(dry, clipped)
                        || !java.util.Arrays.equals(dry, occluded))
                    throw new AssertionError("A dry/unknown, exit-clipped, or depth-occluded sample changed destination daylight");
                int rainPixels = changedInside(dry, rainOnly), snowPixels = changedInside(dry, snowOnly);
                int movingPixels = changedInside(wet, moving);
                if (rainPixels < 25 || snowPixels < 25 || movingPixels < 25)
                    throw new AssertionError("Native precipitation did not draw/animate: rain " + rainPixels
                            + ", snow " + snowPixels + ", moving " + movingPixels);
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Destination weather passed: {} rain and {} snow pixels, {} animated; dry, daylight and exit clip unchanged",
                        rainPixels, snowPixels, movingPixels);
                if (focused) verifyWetReturnPreview(context, server);
            } finally {
                context.runOnClient(client -> client.options.weatherRadius().set(oldRadius));
            }
        }
    }

    private static void verifyWetReturnPreview(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server) {
        server.runCommand("forceload add 16 -16 64 16");
        server.runCommand(NETHER + "forceload add -16 -16 16 16");
        context.waitTicks(32);
        server.runCommand("fill 28 81 -12 50 89 12 minecraft:air");
        server.runCommand("fill 28 80 -12 50 80 12 minecraft:stone");
        server.runCommand("fillbiome 28 64 -12 50 111 12 minecraft:plains");
        server.runCommand("fill 38 80 4 41 84 4 minecraft:obsidian");
        server.runCommand("fill 39 81 4 40 83 4 minecraft:air");
        server.runCommand("setblock 39 81 4 minecraft:fire");
        server.runCommand(NETHER + "fill 0 49 -3 11 56 9 minecraft:air");
        server.runCommand(NETHER + "fill 0 48 -3 11 48 9 minecraft:obsidian");
        server.runCommand(NETHER + "fill 3 48 4 6 52 4 minecraft:obsidian");
        server.runCommand(NETHER + "fill 4 49 4 5 51 4 minecraft:air");
        server.runCommand(NETHER + "setblock 4 49 4 minecraft:fire");
        server.runCommand("gamemode creative @a");
        server.runCommand("tp @a 39.5 81 7.5 180 0");
        context.waitFor(client -> client.player != null && client.player.getX() > 39
                && client.level.getRainLevel(1) > 0.9f
                && client.level.getBlockState(new BlockPos(39, 81, 4)).is(Blocks.NETHER_PORTAL), 120);
        var localClock = context.computeOnClient(client -> PassiveDestinationUpdates.current(client).overworldClock(false));
        Float observedRain = context.computeOnClient(client -> PassiveDestinationUpdates.current(client).rain());
        if (localClock == null || observedRain == null || observedRain < 0.9f)
            throw new AssertionError("Ordinary Overworld clock/weather packets were not observed");
        long before = context.computeOnClient(client -> PortalWeather.renderedPasses());
        server.runCommand("tp @a 39.5 81 4.5 180 0");
        context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.NETHER)
                && client.player != null && client.gui.screen() == null
                && client.level.getBlockState(NETHER_PORTAL.corner()).is(Blocks.NETHER_PORTAL), 240);
        server.runCommand(NETHER + "tp @a 4.5 49 7.5 180 0");
        context.waitFor(client -> PreviewSession.isPreparedFor(client.level, NETHER_PORTAL)
                && PreviewSession.activeTarget() != null && PortalWeather.renderedPasses() > before, 240);
        context.waitFor(client -> {
            var state = PassiveDestinationUpdates.current(client);
            var latest = state.overworldClock(true);
            return latest != null && !latest.fromOverworld();
        }, 120);
        context.runOnClient(client -> {
            var observation = PassiveDestinationUpdates.current(client);
            if (!localClock.equals(observation.overworldClock(false)) || !observedRain.equals(observation.rain()))
                throw new AssertionError("Dimension transfer overwrote confirmed Overworld observations");
            var nightSample = new SnapshotCelestials(-17f, -17f, -17f,
                    net.minecraft.world.level.MoonPhase.FULL_MOON, 1f, 0f, new Vector4f());
            var saved = new SnapshotAtmosphere(net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD,
                    new Vector3f(), new Vector3f(), 0, 100, nightSample);
            if (new PassiveOverworldSky().sample(client, saved, observation.rain()).celestials().sunDegrees() == -17f)
                throw new AssertionError("Ordinary named clock did not update detached native timeline");
        });
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Real Nether return aperture drew captured weather and received a named Overworld clock outside its dimension");
        if (Boolean.getBoolean(IrisNetherSurfaceProbe.GATE)
                && System.getProperty("clientSidePortals.expectedIrisPack") != null)
            verifyVisibleIrisRain(context);
        // Expire the actual portal cooldown while keeping the wet route visible and prepared.
        context.waitTicks(320);
        if (Boolean.getBoolean("clientSidePortals.testTimedWetArrival")) {
            verifyTimedWetArrival(context, server);
            return;
        }
        server.runCommand(NETHER + "tp @a 4.5 49 5.075 180 0");
        context.waitFor(client -> client.player != null && client.player.getZ() > 5.03
                && client.player.getZ() < 5.1, 30);
        long arrivalWeather = context.computeOnClient(client -> PreviewSession.arrivalWeatherPassCount());
        long heldFrames = context.computeOnClient(client -> PortalTransitions.instantPreviewFrameCount());
        long blends = context.computeOnClient(client -> PortalTransitions.instantPreviewBlendCount());
        String hold = "clientSidePortals.testHoldCreativeArrivalScene";
        System.setProperty(hold, "true");
        try {
            context.getInput().holdKeyFor(options -> options.keyUp, 6);
            context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.OVERWORLD)
                    && client.gui.screen() == null
                    && PortalTransitions.instantPreviewFrameCount() > heldFrames
                    && PreviewSession.arrivalWeatherPassCount() >= arrivalWeather + 2, 120);
            if (context.computeOnClient(client -> PortalTransitions.instantPreviewBlendCount()) != blends)
                throw new AssertionError("Precipitation first appeared after the held snapshot had started fading");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Wet Overworld snapshot drew precipitation before the live terrain was revealed");
        } finally {
            System.clearProperty(hold);
        }
        context.waitFor(client -> PortalTransitions.instantPreviewBlendCount() > blends, 120);
    }

    private static void verifyVisibleIrisRain(ClientGameTestContext context) {
        boolean enabled = context.computeOnClient(c ->
                com.versyi.clientsideportals.config.PortalSettings.destinationPrecipitation());
        boolean restoreHud = context.computeOnClient(c -> {
            if (c.gui.hud.isHidden()) return false;
            c.gui.hud.toggle();
            return true;
        });
        try {
            long first = IrisNetherSurfaceProbe.lateFrames(context);
            context.waitFor(c -> IrisEndResolve.lateNetherFrameCount() > first + 2, 120);
            var wet = IrisNetherSurfaceProbe.capture(context, false, 22);
            PortalShowcaseCapture.still(context, "iris-nether-rain-after-resolve");
            context.runOnClient(c ->
                    com.versyi.clientsideportals.config.WeatherTestSetting.set(false));
            long wetFrames = IrisNetherSurfaceProbe.lateFrames(context);
            context.waitFor(c -> IrisEndResolve.lateNetherFrameCount() > wetFrames + 6, 120);
            var dry = IrisNetherSurfaceProbe.capture(context, false, 22);
            var idle = IrisNetherSurfaceProbe.capture(context, false, 22);
            PortalShowcaseCapture.still(context, "iris-nether-rain-precipitation-disabled-control");
            int changed = wet.length - IrisNetherSurfaceProbe.rgbMatching(wet, dry);
            int noise = wet.length - IrisNetherSurfaceProbe.rgbMatching(dry, idle);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Real Iris late Nether aperture weather pixels: {} changed, precipitation-disabled idle control {}",
                    changed, noise);
            if (changed < 16 || changed <= noise * 2)
                throw new AssertionError("No visible saved rain in the resolved Nether aperture above idle drift");
        } finally {
            context.runOnClient(c -> {
                com.versyi.clientsideportals.config.WeatherTestSetting.set(enabled);
                if (restoreHud && c.gui.hud.isHidden()) c.gui.hud.toggle();
            });
        }
    }

    private static void verifyTimedWetArrival(ClientGameTestContext context,
            net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext server) {
        server.runCommand(NETHER + "gamemode survival @a");
        server.runCommand("gamerule minecraft:players_nether_portal_default_delay 20");
        server.runCommand(NETHER + "tp @a 4.5 49 5.075 180 0");
        context.waitFor(c -> c.player != null && !c.player.isCreative()
                && c.player.getZ() > 5.03 && c.player.getZ() < 5.1, 50);
        long beforeContact = context.computeOnClient(c -> PortalWeather.renderedPasses());
        context.waitFor(c -> PortalWeather.renderedPasses() > beforeContact, 30);
        long arrival = context.computeOnClient(c -> PreviewSession.arrivalWeatherPassCount());
        long loads = context.computeOnClient(c -> PortalTransitions.survivalSnapshotLoadingFrameCount());
        long peels = context.computeOnClient(c -> PortalTransitions.survivalPixelFadeFrameCount());
        long blends = context.computeOnClient(c -> PortalTransitions.survivalTerrainBlendFrameCount());
        long completed = context.computeOnClient(c -> PortalTransitions.completedCount());
        String hold = "clientSidePortals.testHoldCreativeArrivalScene";
        String loading = "clientSidePortals.testHoldLevelReadiness";
        System.setProperty(hold, "true");
        System.setProperty(loading, "true");
        try {
            context.getInput().holdKeyFor(options -> options.keyUp, 6);
            context.waitFor(c -> c.level.dimension().equals(Level.OVERWORLD)
                    && c.gui.screen() instanceof net.minecraft.client.gui.screens.LevelLoadingScreen
                    && PortalTransitions.survivalSnapshotLoadingFrameCount() > loads
                    && PortalTransitions.survivalPixelFadeFrameCount() > peels, 120);
            context.waitFor(c -> PreviewSession.arrivalWeatherPassCount() >= arrival + 2, 50);
            long loadingRain = context.computeOnClient(c -> PreviewSession.arrivalWeatherPassCount());
            PortalShowcaseCapture.still(context, "timed-wet-loading");
            System.clearProperty(loading);
            context.waitFor(c -> c.gui.screen() == null && PreviewSession.arrivalWeatherPassCount() > loadingRain, 90);
            var held = context.computeOnClient(c -> new long[] {
                    PortalTransitions.snapshotFrameCount(), PreviewSession.arrivalWeatherPassCount()
            });
            context.waitTicks(8);
            var next = context.computeOnClient(c -> new long[] {
                    PortalTransitions.snapshotFrameCount(), PreviewSession.arrivalWeatherPassCount()
            });
            long heldFrames = next[0] - held[0];
            if (heldFrames < 2 || next[1] - held[1] != heldFrames
                    || context.computeOnClient(c -> PortalTransitions.survivalTerrainBlendFrameCount()) != blends
                    || context.computeOnClient(c -> PortalTransitions.completedCount()) != completed)
                throw new AssertionError("Wet timed snapshot paused or blended while the live scene was still held");
            PortalShowcaseCapture.still(context, "timed-wet-held");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Timed wet crossing: rain rendered through the aperture before contact, during the loading veil, and on every one of {} sampled held frames before any live blend", heldFrames);
        } finally {
            System.clearProperty(hold);
            System.clearProperty(loading);
        }
        context.waitFor(c -> PortalTransitions.survivalTerrainBlendFrameCount() > blends
                && PortalTransitions.completedCount() == completed + 1
                && c.level.getRainLevel(1) > 0.9f, 120);
        PortalShowcaseCapture.still(context, "timed-wet-live");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "Timed wet crossing blended into live Overworld with actual rain strength above 0.9");
    }

    private static SnapshotWeather capture(Minecraft client) {
        var known = new HashSet<ChunkPos>();
        for (int z = -1; z <= 0; z++) for (int x = -1; x <= 0; x++)
            if (client.level.hasChunk(x, z)) known.add(new ChunkPos(x, z));
        return SnapshotWeather.capture(client.level, ORIGIN.add(EYE), known);
    }

    private static SnapshotWeather subset(SnapshotWeather observed, List<SnapshotWeather.Column> selected) {
        return new SnapshotWeather(observed.strength(), observed.centerX(), observed.eyeY(), observed.centerZ(), selected);
    }

    private static int[] render(ClientGameTestContext context, SnapshotWeather weather, Vector4f plane, long phase) {
        return render(context, weather, plane, phase, false, null);
    }

    private static int[] render(ClientGameTestContext context, SnapshotWeather weather, Vector4f plane, long phase,
                                boolean occluder) {
        return render(context, weather, plane, phase, occluder, null);
    }

    private static int[] render(ClientGameTestContext context, SnapshotWeather weather, Vector4f plane, long phase,
                                String still) {
        return render(context, weather, plane, phase, false, still);
    }

    private static int[] render(ClientGameTestContext context, SnapshotWeather weather, Vector4f plane, long phase,
                                boolean occluder, String still) {
        var result = new CompletableFuture<int[]>();
        context.runOnClient(client -> {
            var projection = new Matrix4f().perspective((float) Math.toRadians(62), (float) W / H, 128, 0.1f, true)
                    .lookAt((float) EYE.x, (float) EYE.y, (float) EYE.z,
                            (float) EYE.x, (float) EYE.y, (float) EYE.z + 1, 0f, 1f, 0f);
            // Hold the same destination lighting/daylight across ALL controls, including the weather-off samples.
            var sky = SnapshotAtmosphere.legacy("minecraft:overworld");
            var lighting = SnapshotLighting.capture(client.level, ORIGIN.add(EYE));
            var preview = new PreviewTarget(W, H, lighting);
            var host = new PreviewTarget(W, H);
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            preview.drawUploaded(client, encoder, List.of(), projection, OPEN, EYE, null, sky);
            if (occluder) encoder.clearDepthTexture(preview.target().getDepthTexture(), 1.0);
            PortalWeather.draw(client, encoder, preview, weather, sky, ORIGIN, EYE, projection, plane, null, phase);
            encoder.clearColorAndDepthTextures(host.target().getColorTexture(), new Vector4f(0.12f, 0.17f, 0.23f, 1),
                    host.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            PortalComposite.drawTiles(encoder, preview.target(), host.target(), new Matrix4f(), List.of(APERTURE), 0);
            encoder.submit();
            Screenshot.takeScreenshot(host.target(), image -> {
                try (image) {
                    if (still != null) save(image, still);
                    int[] pixels = new int[W * H];
                    for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) pixels[y * W + x] = image.getPixel(x, y);
                    result.complete(pixels);
                } finally {
                    host.close();
                    preview.close();
                }
            });
        });
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void saveNative(ClientGameTestContext context, String name) {
        var result = new CompletableFuture<Void>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                save(image, name);
                result.complete(null);
            }
        }));
        context.waitFor(client -> result.isDone(), 100);
    }

    private static void save(com.mojang.blaze3d.platform.NativeImage image, String name) {
        try {
            var directory = Path.of("portal-weather-stills");
            Files.createDirectories(directory);
            image.writeToFile(directory.resolve(name + ".png"));
        } catch (IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }

    private static int changedInside(int[] before, int[] after) {
        int changed = 0;
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            int index = y * W + x;
            if (before[index] == after[index]) continue;
            if (x < W / 5 - 1 || x > W * 4 / 5 + 1 || y < H / 5 - 1 || y > H * 4 / 5 + 1)
                throw new AssertionError("Detached precipitation leaked past the portal aperture");
            changed++;
        }
        return changed;
    }
}
