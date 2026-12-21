package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.pip.PortalGraphFeature;
import com.versyi.clientsideportals.dimension.DimensionVisualRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.level.Level;

import com.mojang.serialization.Codec;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class SnapshotCheck {
    private static void checkVerifiedCacheSurvivesRejectedReplacement(
            PortalOpening viewer, PortalOpening destination, Codec<PalettedContainer<BlockState>> codec,
            Strategy<BlockState> strategy, PalettedContainer<BlockState> states) throws Exception {
        Path worldRoot = Files.createTempDirectory("portal-cache-replacement-check");
        Path gameDirectory = worldRoot.resolve("game");
        Path saveRoot = worldRoot.resolve("save");
        Files.createDirectories(saveRoot);
        Path directory = PortalCacheScope.localWorldDirectory(gameDirectory, saveRoot);
        var writer = NetherSnapshots.class.getDeclaredMethod(
                "write", Path.class, PortalOpening.class, PortalOpening.class, NetherSnapshots.Capture.class);
        writer.setAccessible(true);
        try {
            var valid = cacheCapture(destination, codec, states);
            Path file = (Path) writer.invoke(null, directory, destination, viewer, valid);
            var reopened = new PortalCacheScope(new Object(),
                    PortalCacheScope.localWorldDirectory(gameDirectory, saveRoot));
            require(CachedPortalRoute.NETHER.prepare(reopened.directory(), viewer, codec) != null,
                    "a valid same-save cached view warms after a new local session");
            var otherWorld = new PortalCacheScope(new Object(),
                    PortalCacheScope.localWorldDirectory(gameDirectory, worldRoot.resolve("different-world")));
            require(CachedPortalRoute.NETHER.prepare(otherWorld.directory(), viewer, codec) == null,
                    "a different world with no verifiable cache stays on vanilla");
            require(directory.startsWith(gameDirectory.resolve("clientsideportals")),
                    "local snapshot data lives under the shared game-directory cache root");
            byte[] previous = Files.readAllBytes(file);
            var changedViewer = new PortalOpening(viewer.dimension(), viewer.corner().above(),
                    viewer.axis(), viewer.width(), viewer.height());
            boolean wrongOpeningRejected = false;
            try {
                SnapshotRegion.read(file, changedViewer, codec);
            } catch (IOException expected) {
                wrongOpeningRejected = true;
            }
            require(wrongOpeningRejected && java.util.Arrays.equals(previous, Files.readAllBytes(file)),
                    "a changed portal opening cannot adopt or overwrite the prior cached route");
            var missingPortal = cacheCapture(destination, codec,
                    new PalettedContainer<>(Blocks.AIR.defaultBlockState(), strategy));
            try {
                writer.invoke(null, directory, destination, viewer, missingPortal);
                throw new AssertionError("Invalid replacement unexpectedly written");
            } catch (java.lang.reflect.InvocationTargetException expected) {
                if (!(expected.getCause() instanceof IOException)) throw expected;
            }
            require(java.util.Arrays.equals(previous, Files.readAllBytes(file)),
                    "rejected replacement leaves verified cache intact");
            Path lockFile = file.resolveSibling(file.getFileName().toString() + ".lock");
            try (var entries = Files.list(directory)) {
                var actual = entries.toList();
                require(actual.size() == 2 && actual.contains(file) && actual.contains(lockFile),
                        "rejected replacement cleans staged file and keeps only its snapshot lock");
            }
        } finally {
            try (var entries = Files.walk(worldRoot)) {
                for (Path path : entries.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static NetherSnapshots.Capture cacheCapture(PortalOpening destination,
            Codec<PalettedContainer<BlockState>> codec, PalettedContainer<BlockState> states) {
        return new NetherSnapshots.Capture(java.util.List.of(new ChunkPos(-1, -1)),
                java.util.List.of(new NetherSnapshots.Section(-1, 3, -1, states, null)), java.util.List.of(),
                new ListTag(), new ListTag(), new ListTag(), new ListTag(), 0, 16, codec,
                SnapshotAtmosphere.read(new CompoundTag(), destination.dimension()),
                SnapshotLighting.read(new CompoundTag(), destination.dimension(), false), false,
                net.minecraft.world.level.CardinalLighting.Type.NETHER, SnapshotWeather.DRY);
    }

    private static void verifyEndRouteReplacementDuringRead(
            EndPortalPatch viewer, CompoundTag root, Codec<PalettedContainer<BlockState>> codec) throws Exception {
        Path directory = Files.createTempDirectory("portal-end-route-replacement-check");
        Path file = NetherSnapshots.fileFor(directory.resolve("end-routes"), viewer.key());
        Files.createDirectories(file.getParent());
        Path replacement = Files.createTempFile(file.getParent(), "end-replacement-", ".tmp");
        try {
            NbtIo.writeCompressed(root, file);
            var replacementRoot = root.copy();
            replacementRoot.putString("replacement-marker", "replacement-" + "x".repeat(256));
            NbtIo.writeCompressed(replacementRoot, replacement);
            CachedPortalRoute.EndSnapshotReader reader = (readingFile, expectedViewer, selectedCodec) -> {
                var arrival = SnapshotRegion.readEnd(readingFile, expectedViewer, selectedCodec);
                Files.move(replacement, readingFile, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                return arrival;
            };
            var prepared = new CachedPortalRoute.End().prepareNested(directory, viewer, codec, reader);
            require(prepared == null, "End nested route rejects a cache file replaced during its read");
            System.out.println("End nested cache replacement during read rejected");
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void verifyNetherRouteReplacementDuringRead(
            PortalOpening viewer, CompoundTag root, Codec<PalettedContainer<BlockState>> codec) throws Exception {
        Path directory = Files.createTempDirectory("portal-nether-route-replacement-check");
        Path file = NetherSnapshots.fileFor(directory, viewer);
        Files.createDirectories(file.getParent());
        Path replacement = Files.createTempFile(file.getParent(), "nether-replacement-", ".tmp");
        try {
            NbtIo.writeCompressed(root, file);
            var replacementRoot = root.copy();
            replacementRoot.putString("replacement-marker", "replacement-" + "x".repeat(256));
            NbtIo.writeCompressed(replacementRoot, replacement);
            CachedPortalRoute.NetherSnapshotReader reader = (readingFile, expectedViewer, selectedCodec) -> {
                var region = SnapshotRegion.read(readingFile, expectedViewer, selectedCodec);
                Files.move(replacement, readingFile, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                return region;
            };
            var prepared = new CachedPortalRoute.Nether().prepareNested(directory, viewer, codec, reader);
            require(prepared == null, "Nether nested route rejects a cache file replaced during its read");
            System.out.println("Nether nested cache replacement during read rejected");
        } finally {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void checkVisualText() {
        var component = net.minecraft.network.chat.Component.literal("Read ").append(
                net.minecraft.network.chat.Component.literal("this").withStyle(style ->
                        style.withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/say not saved"))));
        require(SnapshotTexts.literalVisual(component).equals("Read this"),
                "text snapshot flattens components without click action");
        var pos = new net.minecraft.world.phys.Vec3(-3.5, 50, -2.5);
        var fixture = new SnapshotTexts(pos, "Read this", 100, 137, 0x60000000, (byte) 0,
                net.minecraft.world.entity.Display.BillboardConstraints.CENTER, 0, 0, 1, 240,
                new org.joml.Matrix4f().translate(0, 1, 0));
        var valid = fixture.toTag();
        require(!valid.toString().contains("not saved") && !valid.contains("text") && !valid.contains("clickEvent"),
                "encoded visual text has no component or behavior payload");
        var malicious = valid.copy();
        malicious.putString("label", "a".repeat(257));
        var huge = valid.copy();
        huge.getListOrEmpty("matrix").set(12, net.minecraft.nbt.FloatTag.valueOf(9999));
        var outside = valid.copy();
        outside.putDouble("x", 1_000_000);
        var entries = new ListTag();
        entries.add(valid);
        entries.add(malicious);
        entries.add(huge);
        entries.add(outside);
        var root = new CompoundTag();
        root.put("texts", entries);
        var records = SnapshotDecor.read(root, 0, 8, java.util.Set.of(ChunkPos.pack(-1, -1))).texts();
        require(records.size() == 1 && records.getFirst().text().equals("Read this")
                && records.getFirst().transform().m31() == 1 && records.getFirst().opacity() == 137,
                "text snapshot keeps valid labels and rejects oversized transforms, labels and foreign columns");
    }

    private static void checkMaximumOpening() {
        int width = net.minecraft.world.level.portal.PortalShape.MAX_WIDTH;
        int height = net.minecraft.world.level.portal.PortalShape.MAX_HEIGHT;
        String dimension = "minecraft:overworld";
        for (var axis : new Direction.Axis[]{Direction.Axis.X, Direction.Axis.Z}) {
            var opening = new PortalOpening(dimension, new BlockPos(-19, 76, -19), axis, width, height);
            BlockState portal = Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS, axis);
            java.util.function.Function<BlockPos, java.util.Optional<BlockState>> blocks = pos ->
                    java.util.Optional.of(opening.contains(pos) ? portal : Blocks.OBSIDIAN.defaultBlockState());
            for (int x : new int[]{0, width / 2, width - 1}) {
                for (int y : new int[]{0, height / 2, height - 1}) {
                    var tile = opening.corner().offset(axis == Direction.Axis.X ? x : 0, y,
                            axis == Direction.Axis.Z ? x : 0);
                    require(PortalOpening.at(dimension, tile, blocks, true).filter(opening::equals).isPresent(),
                            "maximum vanilla opening is stable across corner, center and edge seeds: " + axis + " " + tile);
                }
            }
            var missingEdge = opening.corner().offset(axis == Direction.Axis.X ? width : 0, height - 1,
                    axis == Direction.Axis.Z ? width : 0);
            require(PortalOpening.at(dimension, opening.corner(), pos -> pos.equals(missingEdge)
                    ? java.util.Optional.empty() : blocks.apply(pos), true).isEmpty(),
                    "maximum opening recovery must not invent unresolved frame-edge chunks");
        }
        System.out.println("Verified maximum vanilla Nether aperture " + width + "x" + height + " on both axes");
    }

    private static void checkChestPosePayload() {
        var marker = new CompoundTag();
        require(PreviewChests.read(marker) == null, "legacy chest has no synthetic pose");
        var visual = new CompoundTag();
        marker.put("chestVisual", visual);
        visual.putString("material", "COPPER_OXIDIZED");
        visual.putFloat("lid", 0.65f);
        require(PreviewChests.read(marker).lid() == 0.65f, "keep observed normalized chest pose");
        visual.putFloat("lid", Float.POSITIVE_INFINITY);
        require(PreviewChests.read(marker).lid() == 0, "non-finite lid draws closed");
        visual.putFloat("lid", 12f);
        require(PreviewChests.read(marker).lid() == 1, "out-of-range lid is bounded");
        visual.putString("material", "not_a_native_material");
        require(PreviewChests.read(marker) == null, "unrecognized native material cannot select an atlas path");
    }

    private static void checkWeatherPayload() {
        var origin = new BlockPos(-1, 81, -1);
        int light = net.minecraft.util.LightCoordsUtil.pack(0, 15);
        var wet = new SnapshotWeather(0.8f, -1, 81, -1, java.util.List.of(
                new SnapshotWeather.Column(-1, -1, 81, false, light),
                new SnapshotWeather.Column(-2, -1, 92, true, light)));
        var known = java.util.Set.of(ChunkPos.pack(-1, -1));
        var weather = wet.toTag();
        String overworld = "minecraft:overworld";
        require(SnapshotWeather.read(weather, overworld, origin, -64, 320, known).equals(wet),
                "optional rain/snow preserves captured type, height, light and intensity");
        require(!SnapshotWeather.read(new CompoundTag(), overworld, origin, -64, 320, known).wet()
                && !SnapshotWeather.read(weather, "minecraft:the_nether", origin, -64, 320, known).wet()
                && !SnapshotWeather.read(weather, "minecraft:the_end", origin, -64, 320, known).wet()
                && !SnapshotWeather.read(weather, overworld, origin, -64, 320, java.util.Set.of()).wet(),
                "absent, foreign-dimension and unobserved columns are dry");
        var bad = weather.copy();
        bad.putFloat("strength", Float.NaN);
        require(!SnapshotWeather.read(bad, overworld, origin, -64, 320, known).wet(), "nonfinite weather is dry");
        bad = weather.copy();
        bad.putIntArray("cells", new int[]{-1, -1, 91, 1, light, -1, -1, 91, 2, light});
        require(!SnapshotWeather.read(bad, overworld, origin, -64, 320, known).wet(), "duplicate weather columns are dry");
        bad.putIntArray("cells", new int[]{-1, -1, 321, 1, light});
        require(!SnapshotWeather.read(bad, overworld, origin, -64, 320, known).wet(), "invalid weather height is dry");
        bad.putIntArray("cells", new int[]{-1, -1, 81, 1, -1});
        require(!SnapshotWeather.read(bad, overworld, origin, -64, 320, known).wet(), "invalid weather light is dry");
        var custom = DimensionVisualRegistry.parse("fixture:wet_valley").orElseThrow();
        var copied = new SnapshotWeather(0, wet.centerX(), wet.eyeY(), wet.centerZ(), wet.columns(), custom);
        var customTag = encodeWeatherRegion(copied).getCompoundOrEmpty("weather");
        var oldDry = encodeWeatherRegion(SnapshotWeather.DRY).getCompoundOrEmpty("weather");
        require(oldDry.isEmpty() && SnapshotWeather.read(oldDry, overworld, origin, -64, 320, known)
                        .equals(SnapshotWeather.DRY),
                "stock dry without loaded weather fields stays omitted and dry");
        require(SnapshotWeather.read(customTag, custom.identifier().toString(), origin, -64, 320, known).equals(copied)
                        && !copied.wet() && copied.withObservedStrength(0.75f).wet(),
                "exact custom loaded weather columns can be reused only with observed strength");
        require(SnapshotWeather.read(customTag, "fixture:other_world", origin, -64, 320, known).columns().isEmpty(),
                "saved custom weather columns cannot migrate to another registry dimension");
        customTag.putFloat("strength", 1);
        require(SnapshotWeather.read(customTag, custom.identifier().toString(), origin, -64, 320, known).columns().isEmpty(),
                "custom snapshot cannot self-authorize detached weather strength");
        var oldStock = wet.toTag();
        oldStock.remove("sourceDimension");
        require(SnapshotWeather.read(oldStock, overworld, origin, -64, 320, known).equals(wet),
                "stock weather format without new provenance field is preserved");
    }

    private static CompoundTag encodeWeatherRegion(SnapshotWeather weather) {
        // No sections: exercise the optional weather fields of the real shared writer without a world.
        return NetherSnapshots.encodeRegion(new NetherSnapshots.Capture(
                java.util.List.of(new ChunkPos(-1, -1)), java.util.List.of(), java.util.List.of(),
                new ListTag(), new ListTag(), new ListTag(), new ListTag(), -4, 20, null,
                SnapshotAtmosphere.legacy("minecraft:overworld"),
                SnapshotLighting.read(new CompoundTag(), "minecraft:overworld"), true,
                net.minecraft.world.level.CardinalLighting.Type.DEFAULT, weather));
    }

    private static void checkPassiveDestinationClimate() {
        var state = new PassiveDestinationUpdates.Observations();
        var clockType = new net.minecraft.world.clock.WorldClock();
        var clock = net.minecraft.core.Holder.direct(clockType);
        var local = new net.minecraft.world.clock.ClockNetworkState(17230, 0.5f, 1);
        var elsewhere = new net.minecraft.world.clock.ClockNetworkState(9100, 0, 1);
        var official = java.util.Optional.of(WorldClocks.OVERWORLD);
        var overworld = DimensionVisualRegistry.fromNativeFacts(Level.OVERWORLD, official, true);
        var nether = DimensionVisualRegistry.fromNativeFacts(Level.NETHER, official, true);
        var end = DimensionVisualRegistry.fromNativeFacts(Level.END, official, true);
        var customKey = DimensionVisualRegistry.parse("fixture:wet_valley").orElseThrow();
        var customClock = ResourceKey.create(Registries.WORLD_CLOCK, net.minecraft.resources.Identifier.parse("fixture:valley_clock"));
        var custom = DimensionVisualRegistry.fromNativeFacts(customKey, java.util.Optional.of(customClock), true);
        require(overworld.timeScope() == DimensionVisualRegistry.TimeScope.STOCK_SHARED_NAMED
                        && overworld.weatherScope() == DimensionVisualRegistry.WeatherScope.STOCK_OVERWORLD_PACKET
                        && !nether.hasTime() && !nether.hasWeather() && !end.hasTime() && !end.hasWeather()
                        && custom.timeScope() == DimensionVisualRegistry.TimeScope.SOURCE_DIMENSION
                        && custom.weatherScope() == DimensionVisualRegistry.WeatherScope.OBSERVED_DESTINATION,
                "typed stock policies and a configured registry-named custom profile");
        require(DimensionVisualRegistry.parse("overworld").isEmpty() && DimensionVisualRegistry.parse("bad:two words").isEmpty()
                        && !DimensionVisualRegistry.fromNativeFacts(customKey, java.util.Optional.empty(), false).hasTime(),
                "unknown or unconfigured visual capability does not get a clock");

        state.visit(overworld, null, 42);
        state.visit(nether, null, 42);
        state.visit(custom, null, 51);
        require(state.rain(Level.OVERWORLD) == null && state.rain(customKey) == null, "unobserved rain stays unknown");
        var events = PassiveDestinationUpdates.WeatherEvent.RAIN;
        state.weather(Level.OVERWORLD, events, 0.6f);
        state.weather(Level.OVERWORLD, PassiveDestinationUpdates.WeatherEvent.THUNDER, 0.8f);
        state.weather(customKey, events, 0.1f);
        state.weather(Level.OVERWORLD, events, Float.NaN);
        state.weather(Level.OVERWORLD, PassiveDestinationUpdates.WeatherEvent.STOP, 0);
        require(state.rain(Level.OVERWORLD) == 0.6f && state.thunder(Level.OVERWORLD) == 0.8f
                        && state.rain(customKey) == null,
                "unscoped, invalid and interpolation events cannot overwrite observed weather");
        require(state.unscoped().value() == 0.1f, "unscoped custom weather retained separately as a hint");
        state.clock(Level.OVERWORLD, WorldClocks.OVERWORLD, clock, local);
        state.clock(Level.NETHER, WorldClocks.OVERWORLD, clock, elsewhere);
        require(state.clockFor(Level.OVERWORLD, true).state().equals(elsewhere),
                "named shared stock clock may update outside Overworld");
        require(state.clockFor(Level.OVERWORLD, false).state().equals(local),
                "unknown server keeps last Overworld clock");
        state.clock(Level.NETHER, customClock, clock, elsewhere);
        state.clock(customKey, WorldClocks.OVERWORLD, clock, elsewhere);
        require(state.clockFor(customKey, true) == null,
                "custom clock cannot come from another dimension or mismatched named clock");
        state.clock(customKey, customClock, clock, local);
        state.clock(Level.OVERWORLD, customClock, clock, elsewhere);
        require(state.clockFor(customKey, true).state().equals(local)
                        && state.clockFor(customKey, true).source().equals(customKey),
                "only exact native custom source and clock advance its observations");
        require(DimensionVisualRegistry.sharesStockNamedClock("vanilla")
                && DimensionVisualRegistry.sharesStockNamedClock("fabric")
                && !DimensionVisualRegistry.sharesStockNamedClock("Paper")
                && !DimensionVisualRegistry.sharesStockNamedClock(null), "only stock names allow shared clock hints");
        state.visit(overworld, null, 42);
        require(state.rain(Level.OVERWORLD) == 0.6f, "same-world return keeps confirmed observation");
        state.visit(custom, null, 52);
        require(state.clockFor(customKey, true) == null, "custom world identity change clears same-named clock");
        state.visit(overworld, null, 123);
        require(state.rain(Level.OVERWORLD) == null && state.thunder(Level.OVERWORLD) == null && state.unscoped() == null
                && state.clockFor(Level.OVERWORLD, true) == null, "different stock destination identity clears observations");
    }

    private static void checkPortalTextCamera() {
        var x = new PortalOpening("minecraft:overworld", BlockPos.ZERO,
                net.minecraft.core.Direction.Axis.X, 2, 3);
        var z = new PortalOpening("minecraft:the_nether", BlockPos.ZERO,
                net.minecraft.core.Direction.Axis.Z, 2, 3);
        var mapped = new NetherViewTransform(x, z).mapTextCamera(179f, -35f);
        require(net.minecraft.util.Mth.wrapDegrees(mapped.yaw()) == -91f && mapped.pitch() == -35f,
                "rotated text camera preserves pitch and yaw relative to the destination");
        var reverse = new NetherViewTransform(z, x).mapTextCamera(mapped.yaw(), mapped.pitch());
        require(reverse.yaw() == 179f && reverse.pitch() == -35f, "rotated text camera round trip");
        var forward = net.minecraft.world.phys.Vec3.directionFromRotation(22f, -73f);
        var right = net.minecraft.world.phys.Vec3.directionFromRotation(0f, 17f);
        var ordinary = TextCameraAngles.fromBasis(forward, right);
        require(Math.abs(ordinary.yaw() + 73) < 0.02 && Math.abs(ordinary.pitch() - 22) < 0.02,
                "world orientation independent of camera position and projection");
        var vertical = TextCameraAngles.fromBasis(new net.minecraft.world.phys.Vec3(0, -1, 0), right);
        require(Math.abs(vertical.yaw() + 73) < 0.02 && vertical.pitch() == 90,
                "vertical portal view keeps the camera yaw from its right vector");
        var center = net.minecraft.world.phys.Vec3.ZERO;
        var arrival = new SnapshotRegion.EndArrival(null, center, 90f, 64.5f,
                new SnapshotRegion.EndFacingRule(null, 0f));
        var end = new EndViewTransform(new EndPortalPatch("minecraft:overworld", java.util.List.of(BlockPos.ZERO)), arrival);
        var facing = arrival.facing(-73f, 15f, false);
        var ray = net.minecraft.world.phys.Vec3.directionFromRotation(15f, 90f);
        var clip = new org.joml.Vector4f((float) ray.x, (float) ray.y, (float) ray.z, 1)
                .mul(end.view(facing, 70f, 160));
        require(facing.yaw() == 90f && facing.pitch() == 15f
                && Math.abs(clip.x / clip.w) < 1.0e-4 && Math.abs(clip.y / clip.w) < 1.0e-4,
                "End camera centers fixed destination yaw and current native relative pitch");
        var absolute = new SnapshotRegion.EndArrival(null, center, 90f, 64.5f,
                new SnapshotRegion.EndFacingRule(null, null));
        require(absolute.facing(-73f, 15f, false).pitch() == 64.5f,
                "absolute End destinations ignore source angle");
    }

    private static void checkNestedHandoffFileIdentity() throws IOException {
        var directory = Files.createTempDirectory("nested-link-identity");
        var link = directory.resolve("link.nbt");
        var replacement = directory.resolve("replacement.nbt");
        try {
            Files.writeString(link, "one authoritative destination");
            var retained = CachedPortalRoute.CacheStamp.read(link);
            if (retained.identity() != null) require(retained.current(), "unchanged nested link can carry over");
            Files.writeString(replacement, "new authoritative destination");
            // Keep the old timestamp on purpose so file identity, not just modified time, detects replacement.
            Files.setLastModifiedTime(replacement, retained.modified());
            Files.move(replacement, link, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            require(!retained.current(), "same-size, same-time replaced link cannot inherit a nested preview");
            Files.delete(link);
            require(!retained.current(), "removed link cannot inherit nested preview resources");
        } finally {
            Files.deleteIfExists(link);
            Files.deleteIfExists(replacement);
            Files.deleteIfExists(directory);
        }
    }

    private static void checkPipClip() {
        var frame = new com.versyi.clientsideportals.pip.PortalPixelPolicy.Framebuffer(100, 100);
        var matrix = new org.joml.Matrix4f();
        var diamond = PipScreenMask.project(matrix, java.util.List.of(
                new org.joml.Vector3f(0, -.8f, .5f), new org.joml.Vector3f(.8f, 0, .5f),
                new org.joml.Vector3f(0, .8f, .5f), new org.joml.Vector3f(-.8f, 0, .5f)), frame, null);
        var rectangle = java.util.List.of(new org.joml.Vector3f(.3f, .3f, .5f),
                new org.joml.Vector3f(.7f, .3f, .5f), new org.joml.Vector3f(.7f, .7f, .5f),
                new org.joml.Vector3f(.3f, .7f, .5f));
        var unclipped = PipScreenMask.project(matrix, rectangle, frame, null).coverage();
        var clipped = PipScreenMask.project(matrix, rectangle, frame, diamond).coverage();
        require(clipped.coveredPixels() > 40 && clipped.coveredPixels() < unclipped.coveredPixels() / 2,
                "PIP polygon intersection, not its bounding rectangle, gates candidate pixels");
        var behind = PipScreenMask.project(matrix, java.util.List.of(
                new org.joml.Vector3f(0, 0, 2), new org.joml.Vector3f(.9f, 0, 2),
                new org.joml.Vector3f(.9f, .9f, 2), new org.joml.Vector3f(0, .9f, 2)), frame, diamond);
        require(!behind.coverage().onScreen(), "PIP clips rejected homogenous depth before dividing");
        var signed = PipScreenMask.project(matrix, rectangle.stream().map(v -> new org.joml.Vector3f(v.x, v.y, -.9f))
                .toList(), frame, diamond);
        require(signed.coverage().equals(clipped), "signed host depth must not be mistaken for invisible geometry");
    }

    private static void checkPipFilmInputs() {
        var exit = new PortalOpening("minecraft:the_nether", new BlockPos(0, 80, 1), Direction.Axis.X, 2, 3);
        var child = new PortalOpening("minecraft:the_nether", new BlockPos(0, 80, 6), Direction.Axis.X, 2, 3);
        BlockPos childTile = new BlockPos(1, 81, 6);
        require(!PipFilmPolicy.uncovered(exit, child, exit.corner())
                && !PipFilmPolicy.uncovered(exit, child, childTile),
                "the already masked exit and exact drawn child do not dirty paint from native film");
        require(PipFilmPolicy.uncovered(exit, null, childTile)
                && PipFilmPolicy.uncovered(exit, child, new BlockPos(1, 81, 9)),
                "a missing child or repeated different portal still uses native animated film");
        require(!PipFilmPolicy.animated(false, false, false, false, false, false)
                && PipFilmPolicy.animated(false, false, false, false, false, true)
                && PipFilmPolicy.animated(false, true, false, false, false, false)
                && PipFilmPolicy.animated(false, false, true, false, false, false)
                && PipFilmPolicy.animated(true, false, false, false, false, false),
                "native particles, other atlas sprites, weather and uncovered film dirty PIP; irrelevant film doesn't");
    }

    private static void checkJoinPreviewWindow() {
        var window = new JoinPreviewWindow();
        var connection = new Object();
        var world = new Object();
        var replacement = new Object();
        require(!window.claimScan(connection, world, 99), "no implicit join");
        window.open(connection, world, 100);
        require(!window.claimScan(connection, world, 100), "wait for authoritative position");
        require(!window.acceptInitialPosition(replacement, world, 100)
                && !window.acceptInitialPosition(connection, replacement, 100), "ignore other connection or world");
        require(window.acceptInitialPosition(connection, world, 101), "initial position arms cache scan");
        require(!window.acceptInitialPosition(connection, world, 102), "respawn corrections cannot rearm");
        require(window.claimScan(connection, world, 101) && !window.claimScan(connection, world, 101)
                && !window.claimScan(connection, world, 104), "packet bursts cannot cause repeated scans");
        require(window.claimScan(connection, world, 105) && window.claimScan(connection, world, 109)
                && window.claimScan(connection, world, 113) && !window.claimScan(connection, world, 117),
                "join is capped at four scans even before deadline");
        window.open(connection, replacement, 120);
        require(!window.claimScan(connection, world, 120) && !window.claimScan(connection, replacement, 120),
                "next login replaces old window and needs its own position");
        require(window.acceptInitialPosition(connection, replacement, 139)
                && !window.claimScan(connection, replacement, 140), "late loads cannot hold the join lane open");
        window.clear();
        require(!window.acceptInitialPosition(connection, replacement, 139), "cleared join ignores later packets");
    }

    private static void checkDefaultEndBranchOwnership() {
        String end = "minecraft:the_end", world = "minecraft:overworld";
        var graph = PortalGraphFeature.select(
                true, true, "0.9.4+mc26.3", false, "OpenGL");
        var legacy = PortalGraphFeature.select(
                true, true, "0.9.4+mc26.3", true, "OpenGL");
        var off = PortalGraphFeature.select(
                false, true, "0.9.4+mc26.3", false, "OpenGL");
        var remote = PortalGraphFeature.select(
                true, false, "0.9.4+mc26.3", false, "OpenGL");
        var unsupported = PortalGraphFeature.select(
                true, true, "0.9.3+mc26.3", false, "OpenGL");
        boolean eligible = PortalGraphFeature.defaultEndHandoff(graph, true, end, world);
        require(eligible && PortalGraphFeature.ownBranchResources(-1, eligible, false),
                "eligible ordinary End root owns branch scenes and matching targets without fixture flags");
        require(!PortalGraphFeature.ownBranchResources(0, eligible, false),
                "non-branch resources never inherit this gate");
        for (var mode : java.util.List.of(legacy, off, remote, unsupported))
            require(!PortalGraphFeature.ownBranchResources(-1,
                    PortalGraphFeature.defaultEndHandoff(mode, true, end, world), false),
                    "legacy, disabled, remote and unsupported roots do not acquire normal branch owners");
        require(!PortalGraphFeature.defaultEndHandoff(graph, true, end, null)
                        && !PortalGraphFeature.defaultEndHandoff(graph, true, world, end)
                        && !PortalGraphFeature.defaultEndHandoff(graph, false, end, world)
                        && !PortalGraphFeature.defaultEndHandoff(graph, true, end, "fixture:matching"),
                "unknown, reversed, nonhorizontal and custom routes gain no default End lease");
        require(PortalGraphFeature.ownBranchResources(-1, false, true),
                "existing isolated handoff fixture can still exercise the same resource fences");
    }

    public static void main(String[] args) throws Exception {
        RememberedEndOpeningsCheck.run();
        PortalCacheScopeCheck.verify();
        checkJoinPreviewWindow();
        EndApertureCameraCheck.run();
        checkDefaultEndBranchOwnership();
        checkPipClip();
        PipProjectiveCheck.verify();
        com.versyi.clientsideportals.pip.PortalCrossingResourcesCheck.verify();
        checkPipFilmInputs();
        checkNestedHandoffFileIdentity();
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        PipApertureIndexCheck.verify();
        PipRetainFilesCheck.verify();
        com.versyi.clientsideportals.render.PortalDrawRequestCheck.verify();
        com.versyi.clientsideportals.compat.iris.IrisOptionalAdapterCheck.verify();
        com.versyi.clientsideportals.transition.NativeArrivalAtmosphereCheck.verify();
        com.versyi.clientsideportals.transition.EndLoadingForegroundCheck.verify();
        com.versyi.clientsideportals.compat.sodium.SodiumAtlasAdapterCheck.verify();
        checkMaximumOpening();
        checkVisualText();
        checkChestPosePayload();
        checkPortalTextCamera();
        checkWeatherPayload();
        checkPassiveDestinationClimate();
        DeferredSnapshotWritesCheck.verify();
        com.versyi.clientsideportals.config.PortalSettingsCheck.verify();
        Strategy<BlockState> strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        BlockState air = Blocks.AIR.defaultBlockState();
        Codec<PalettedContainer<BlockState>> codec = PalettedContainer.codecRW(BlockState.CODEC, strategy, air);
        PortalOpening viewer = new PortalOpening("minecraft:overworld", new BlockPos(0, 281, 2), Direction.Axis.X, 2, 3);
        PortalOpening dest = new PortalOpening("minecraft:the_nether", new BlockPos(-4, 49, -3), Direction.Axis.X, 2, 3);
        PalettedContainer<BlockState> data = new PalettedContainer<>(air, strategy);
        BlockState portal = Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS, Direction.Axis.X);
        for (int y = 49; y < 52; y++) {
            for (int x = -4; x < -2; x++) {
                data.set(x & 15, y & 15, -3 & 15, portal);
            }
        }

        data.set(15, 4, 12, Blocks.GLOWSTONE.defaultBlockState());
        checkVerifiedCacheSurvivesRejectedReplacement(viewer, dest, codec, strategy, data);
        SnapshotFileLockCheck.verify();
        CompoundTag section = new CompoundTag();
        section.putInt("x", -1);
        section.putInt("y", 3);
        section.putInt("z", -1);
        section.put("states", codec.encodeStart(NbtOps.INSTANCE, data).getOrThrow());
        ListTag sections = new ListTag();
        sections.add(section);
        CompoundTag root = new CompoundTag();
        root.putInt("schema", SnapshotRegion.SCHEMA);
        root.putInt("dataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        root.put("viewer", viewer.toTag());
        root.put("destination", dest.toTag());
        root.putInt("minSectionY", 0);
        root.putInt("maxSectionY", 16);
        root.putLongArray("loadedColumns", new long[]{ChunkPos.pack(-1, -1), ChunkPos.pack(0, -1)});
        root.put("sections", sections);
        verifyNetherRouteReplacementDuringRead(viewer, root, codec);

        Path file = Files.createTempFile("client-side-portals-test-", ".nbt");
        try {
            NbtIo.writeCompressed(root, file);
            SnapshotRegion region = SnapshotRegion.read(file, viewer, codec);
            require(region.sectionCount() == 1 && region.destination().equals(dest), "metadata round trip");
            require(region.blockState(dest.corner()).orElseThrow().equals(portal), "negative-coordinate palette lookup");
            require(region.blockState(new BlockPos(-1, 75, -1)).orElseThrow().isAir(), "captured empty section is air");
            require(region.blockState(new BlockPos(0, 75, 0)).isEmpty(), "uncaptured chunk is not air");
            SnapshotBlockLight light = SnapshotBlockLight.rebuild(region);
            require(light.at(new BlockPos(-1, 52, -4)).orElseThrow() == 15, "light source level");
            require(light.at(new BlockPos(0, 52, -4)).orElseThrow() == 14, "light across a captured chunk boundary");
            require(light.at(new BlockPos(0, 75, 0)).isEmpty(), "discard light outside captured chunks");
            // Rebuild the same saved column as Overworld terrain with a solid roof.
            var skyView = new PortalOpening("minecraft:the_nether", viewer.corner(), viewer.axis(), 2, 3);
            var skyDest = new PortalOpening("minecraft:overworld", dest.corner(), dest.axis(), 2, 3);
            var skyRoot = root.copy();
            skyRoot.put("viewer", skyView.toTag());
            skyRoot.put("destination", skyDest.toTag());
            var roof = data.copy();
            for (int x = 2; x < 8; x++) {
                for (int z = 2; z < 8; z++) roof.set(x, 10, z, Blocks.STONE.defaultBlockState());
            }
            skyRoot.getListOrEmpty("sections").getCompoundOrEmpty(0)
                    .put("states", codec.encodeStart(NbtOps.INSTANCE, roof).getOrThrow());
            NbtIo.writeCompressed(skyRoot, file);
            var sun = SnapshotBlockLight.rebuild(SnapshotRegion.read(file, skyView, codec));
            var skyLayer = net.minecraft.world.level.LightLayer.SKY;
            require(sun.at(new BlockPos(-12, 60, -12), skyLayer).orElseThrow() == 15, "open sky above roof");
            require(sun.at(new BlockPos(-12, 57, -12), skyLayer).orElseThrow() < 15, "skylight under a solid roof");
            var endViewer = new EndPortalPatch("minecraft:the_end", java.util.List.of(viewer.corner()));
            skyRoot.putString("route", "end_portal");
            skyRoot.put("viewer", endViewer.toTag());
            var arrival = new CompoundTag();
            arrival.putString("dimension", "example:dark_skybox");
            arrival.putDouble("x", dest.corner().getX());
            arrival.putDouble("y", dest.corner().getY());
            arrival.putDouble("z", dest.corner().getZ());
            arrival.putFloat("yaw", 0);
            arrival.putFloat("pitch", 0);
            skyRoot.put("arrival", arrival);
            skyRoot.putBoolean("skyLight", true);
            skyRoot.putString("cardinalLight", net.minecraft.world.level.CardinalLighting.Type.NETHER.getSerializedName());
            skyRoot.put("atmosphere", SnapshotAtmosphere.NEUTRAL.toTag());
            var white = new org.joml.Vector3f(1, 1, 1);
            skyRoot.put("lighting", new SnapshotLighting(1, white, white, new org.joml.Vector3f()).toTag());
            NbtIo.writeCompressed(skyRoot, file);
            verifyEndRouteReplacementDuringRead(endViewer, skyRoot, codec);
            PortalCacheScopeCheck.verifyEndRoute(endViewer, skyRoot, codec);
            var custom = SnapshotRegion.readEnd(file, endViewer, codec).region();
            require(custom.hasSkyLight() && custom.lighting().skyFactor() == 1.0f,
                    "saved dimension skylight is independent of its identifier and skybox");
            require(SnapshotBlockLight.rebuild(custom).at(new BlockPos(-12, 60, -12), skyLayer).orElseThrow() == 15,
                    "custom dimension skylight is reconstructed");
            require(custom.cardinalLightType() == net.minecraft.world.level.CardinalLighting.Type.NETHER,
                    "saved destination cardinal light is independent of its identifier");
            for (String field : java.util.List.of("skyLight", "cardinalLight", "atmosphere", "lighting")) {
                var omitted = skyRoot.copy();
                omitted.remove(field);
                NbtIo.writeCompressed(omitted, file);
                rejected(() -> SnapshotRegion.readEnd(file, endViewer, codec),
                        "custom destination lacks a captured " + field);
            }
            var corrupt = skyRoot.copy();
            corrupt.getCompoundOrEmpty("atmosphere").putFloat("fogR", Float.NaN);
            NbtIo.writeCompressed(corrupt, file);
            rejected(() -> SnapshotRegion.readEnd(file, endViewer, codec), "invalid custom fog attribute");
            var stock = skyRoot.copy();
            stock.getCompoundOrEmpty("arrival").putString("dimension", "minecraft:overworld");
            for (String field : java.util.List.of("skyLight", "cardinalLight", "atmosphere", "lighting")) stock.remove(field);
            NbtIo.writeCompressed(stock, file);
            var oldStock = SnapshotRegion.readEnd(file, endViewer, codec).region();
            require(oldStock.hasSkyLight() && oldStock.atmosphere().skybox()
                            == net.minecraft.world.level.dimension.DimensionType.Skybox.OVERWORLD
                            && oldStock.lighting().skyFactor() == 1.0f,
                    "stock legacy End return still uses its matching known defaults");
            NbtIo.writeCompressed(root, file);
            rejected(() -> SnapshotRegion.read(file, dest, codec), "mismatched source portal");

            sections.add(section.copy());
            NbtIo.writeCompressed(root, file);
            rejected(() -> SnapshotRegion.read(file, viewer, codec), "duplicate section");
            sections.remove(1);

            section.putInt("y", 16);
            NbtIo.writeCompressed(root, file);
            rejected(() -> SnapshotRegion.read(file, viewer, codec), "out-of-range section");
            section.putInt("y", 3);

            root.putInt("schema", 99);
            NbtIo.writeCompressed(root, file);
            rejected(() -> SnapshotRegion.read(file, viewer, codec), "incompatible schema");
        } finally {
            Files.deleteIfExists(file);
        }
        var traversal = new ApertureTraversal();
        require(traversal.sample(1.5).entrySide() == 1, "remember the first approach side");
        float across = traversal.sample(-0.38).reveal();
        require(across > 0 && across < 1, "physical crossing dissolves the preview");
        require(traversal.sample(-0.23).reveal() < across, "backtracking reverses the dissolve");
        require(traversal.sample(0.25).reveal() == 0, "returning to entry restores the preview");
        require(traversal.sample(-1.25).reveal() == 1, "clearing the aperture ends the traversal");
        require(traversal.sample(-1.4).entrySide() == -1, "re-entry can use the new side");
        System.out.println("Portal snapshot checks passed.");

        if (args.length == 1) {
            try (var files = Files.list(Path.of(args[0]))) {
                int count = 0;
                for (Path path : files.filter(p -> p.getFileName().toString().endsWith(".nbt")).sorted().toList()) {
                    CompoundTag tag = NbtIo.readCompressed(path, NbtAccounter.create(96L * 1024 * 1024));
                    CompoundTag from = tag.getCompound("viewer").orElseThrow();
                    int[] pos = from.getIntArray("corner").orElseThrow();
                    var key = new PortalOpening(from.getString("dimension").orElseThrow(),
                            new BlockPos(pos[0], pos[1], pos[2]),
                            from.getStringOr("axis", "").equals("x") ? Direction.Axis.X : Direction.Axis.Z,
                            from.getInt("width").orElseThrow(), from.getInt("height").orElseThrow());
                    SnapshotRegion read = SnapshotRegion.read(path, key, codec);
                    long start = System.nanoTime();
                    var rebuilt = SnapshotBlockLight.rebuild(read);
                    require(rebuilt.at(read.destination().corner()).isPresent(), "live snapshot portal light");
                    System.out.printf("Decoded %s -> %s (%d sections), rebuilt lighting in %d ms%n", key.dimension(),
                            read.destination().dimension(), read.sectionCount(), (System.nanoTime() - start) / 1_000_000L);
                    count++;
                }
                require(count > 0, "live cache directory contains at least one snapshot");
            }
        }
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static void rejected(CheckedRead step, String reason) throws Exception {
        try {
            step.run();
            throw new AssertionError("Reader accepted " + reason);
        } catch (IOException expected) {
            // Correct failure mode.
        }
    }

    private interface CheckedRead {
        void run() throws Exception;
    }
}