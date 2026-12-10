package com.versyi.clientsideportals.snapshot;

import com.mojang.serialization.Codec;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.portal.PortalShape;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Read-only source for a preview; never attaches snapshots to the active client level. */
final class SnapshotRegion {
    static final int SCHEMA = 1;
    static final int MAX_SECTIONS = 32_768;
    static final int MAX_AIR_BIOME_SECTIONS = MAX_SECTIONS;
    private static final int MAX_COLUMNS = 65 * 65;
    private static final int MAX_VERTICAL_SECTIONS = 256;
    private static final long MAX_BYTES = 96L * 1024 * 1024;
    private final PortalOpening destination;
    private final String destinationDimension;
    private final BlockPos destinationAnchor;
    private final int minY;
    private final int maxY;
    private final Set<Long> columns;
    private final Map<SectionKey, PalettedContainer<BlockState>> blocks;
    private final Map<SectionKey, SnapshotBiomes> biomes;
    private final SnapshotDecor decor;
    private final SnapshotAtmosphere atmosphere;
    private final SnapshotLighting lighting;
    private final boolean skyLight;
    private final CardinalLighting.Type cardinalLight;
    private final SnapshotWeather weather;

    private SnapshotRegion(PortalOpening destination, String dimension, BlockPos anchor, int minY, int maxY, Set<Long> columns,
                           Map<SectionKey, PalettedContainer<BlockState>> blocks, Map<SectionKey, SnapshotBiomes> biomes, SnapshotDecor decor,
                           SnapshotAtmosphere atmosphere, SnapshotLighting lighting, boolean skyLight,
                           CardinalLighting.Type cardinalLight, SnapshotWeather weather) {
        this.destination = destination;
        this.destinationDimension = dimension;
        this.destinationAnchor = anchor;
        this.minY = minY;
        this.maxY = maxY;
        this.columns = Set.copyOf(columns);
        this.blocks = Map.copyOf(blocks);
        this.biomes = Map.copyOf(biomes);
        this.decor = decor;
        this.atmosphere = atmosphere;
        this.lighting = java.util.Objects.requireNonNull(lighting);
        this.skyLight = skyLight;
        this.cardinalLight = java.util.Objects.requireNonNull(cardinalLight);
        this.weather = weather;
    }

    static SnapshotRegion read(Path file, PortalOpening expectedViewer,
                               Codec<PalettedContainer<BlockState>> codec) throws IOException {
        if (Files.size(file) > MAX_BYTES) throw new IOException("Compressed portal snapshot exceeds limit");
        CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.create(MAX_BYTES));
        if (requireInt(root, "schema") != SCHEMA
                || requireInt(root, "dataVersion") != SharedConstants.getCurrentVersion().dataVersion().version()) {
            throw new IOException("Unsupported portal snapshot version");
        }
        PortalOpening viewer = readOpening(root.getCompoundOrEmpty("viewer"));
        PortalOpening destination = readOpening(root.getCompoundOrEmpty("destination"));
        if (!viewer.equals(expectedViewer) || viewer.dimension().equals(destination.dimension())) {
            throw new IOException("Portal snapshot belongs to a different opening");
        }

        SnapshotRegion result = readTerrain(root, destination, destination.dimension(), destination.corner(), codec);
        result.validateDestinationOpening();
        return result;
    }

    /** Use copied palettes from a confirmed local crossing without a disk or codec roundtrip. */
    static SnapshotRegion fromCapture(PortalOpening destination, NetherSnapshots.Capture data) throws IOException {
        Set<Long> columns = new HashSet<>(data.columns().size());
        for (ChunkPos column : data.columns()) columns.add(column.pack());
        Map<SectionKey, PalettedContainer<BlockState>> states = new HashMap<>(data.sections().size());
        Map<SectionKey, SnapshotBiomes> biomes = new HashMap<>();
        for (var section : data.sections()) {
            var key = new SectionKey(section.x(), section.y(), section.z());
            states.put(key, section.states());
            if (section.biomes() != null) biomes.put(key, section.biomes());
        }
        for (var section : data.airBiomes()) {
            biomes.put(new SectionKey(section.x(), section.y(), section.z()), section.biomes());
        }
        var visual = new CompoundTag();
        visual.put("blockEntities", data.blockEntities());
        visual.put("items", data.items());
        visual.put("boats", data.boats());
        visual.put("texts", data.texts());
        var result = new SnapshotRegion(destination, destination.dimension(), destination.corner(), data.minSectionY(),
                data.maxSectionY(), columns, states, biomes,
                SnapshotDecor.read(visual, data.minSectionY(), data.maxSectionY(), columns),
                data.atmosphere(), data.lighting(), data.skyLight(), data.cardinalLight(), data.weather());
        result.validateDestinationOpening();
        return result;
    }

    /** A detached, bounded input for light propagation only; never a render region. */
    SnapshotRegion lightGuard(int radius) {
        int cx = destinationAnchor.getX() >> 4, cz = destinationAnchor.getZ() >> 4;
        Set<Long> covered = new HashSet<>();
        for (long key : columns) {
            ChunkPos column = ChunkPos.unpack(key);
            if (Math.abs(column.x() - cx) <= radius && Math.abs(column.z() - cz) <= radius) covered.add(key);
        }
        Map<SectionKey, PalettedContainer<BlockState>> selected = new HashMap<>();
        blocks.forEach((key, value) -> {
            if (covered.contains(ChunkPos.pack(key.x(), key.z()))) selected.put(key, value);
        });
        return new SnapshotRegion(destination, destinationDimension, destinationAnchor, minY, maxY,
                covered, selected, Map.of(), decor, atmosphere, lighting, skyLight, cardinalLight, weather);
    }

    private void validateDestinationOpening() throws IOException {
        // Detect a missing/invalid destination portal rather than reading an unlinked scene.
        BlockPos p = destination.corner();
        for (int row = 0; row < destination.height(); row++) {
            for (int col = 0; col < destination.width(); col++) {
                BlockPos block = p.offset(destination.axis() == Direction.Axis.X ? col : 0,
                        row, destination.axis() == Direction.Axis.Z ? col : 0);
                if (blockState(block).filter(s -> s.is(Blocks.NETHER_PORTAL)
                        && s.getValue(net.minecraft.world.level.block.NetherPortalBlock.AXIS) == destination.axis()).isEmpty()) {
                    throw new IOException("Destination opening is incomplete in the saved snapshot");
                }
            }
        }
    }

    static EndArrival readEnd(Path file, EndPortalPatch expectedViewer,
                              Codec<PalettedContainer<BlockState>> codec) throws IOException {
        if (Files.size(file) > MAX_BYTES) throw new IOException("Compressed End snapshot exceeds limit");
        CompoundTag root = NbtIo.readCompressed(file, NbtAccounter.create(MAX_BYTES));
        if (requireInt(root, "schema") != SCHEMA
                || requireInt(root, "dataVersion") != SharedConstants.getCurrentVersion().dataVersion().version()
                || !root.getStringOr("route", "").equals("end_portal")
                || !expectedViewer.toTag().equals(root.getCompoundOrEmpty("viewer"))) {
            throw new IOException("End route belongs to a different opening or snapshot schema");
        }
        CompoundTag arrival = root.getCompoundOrEmpty("arrival");
        String target = arrival.getStringOr("dimension", "");
        if (net.minecraft.resources.Identifier.tryParse(target) == null || !target.contains(":")
                || target.equals(expectedViewer.dimension())
                || target.equals("minecraft:the_end") == expectedViewer.dimension().equals("minecraft:the_end")) {
            throw new IOException("Invalid End route destination");
        }
        double x = arrival.getDoubleOr("x", Double.NaN), y = arrival.getDoubleOr("y", Double.NaN),
                z = arrival.getDoubleOr("z", Double.NaN);
        float yaw = arrival.getFloatOr("yaw", Float.NaN), pitch = arrival.getFloatOr("pitch", Float.NaN);
        if (!Double.isFinite(x) || Math.abs(x) > 30_000_000 || !Double.isFinite(z) || Math.abs(z) > 30_000_000
                || !Double.isFinite(y) || Math.abs(y) > 4096 || !Float.isFinite(yaw)
                || !Float.isFinite(pitch) || Math.abs(pitch) > 90) {
            throw new IOException("Invalid End arrival pose");
        }
        EndFacingRule rule = null;
        if (arrival.contains("packetFacing")) {
            var facing = arrival.getCompound("packetFacing").orElseThrow(() -> new IOException("Invalid End facing rule"));
            Float yawOffset = optionalAngle(facing, "relativeYaw");
            Float pitchOffset = optionalAngle(facing, "relativePitch");
            rule = new EndFacingRule(yawOffset, pitchOffset);
        }
        return new EndArrival(readTerrain(root, null, target, BlockPos.containing(x, y, z), codec),
                new net.minecraft.world.phys.Vec3(x, y, z), yaw, pitch, rule);
    }

    private static Float optionalAngle(CompoundTag tag, String name) throws IOException {
        if (!tag.contains(name)) return null;
        float value = tag.getFloatOr(name, Float.NaN);
        if (!Float.isFinite(value) || Math.abs(value) > 360) throw new IOException("Invalid End relative rotation");
        return value;
    }

    private static SnapshotRegion readTerrain(CompoundTag root, PortalOpening destination, String dimension,
                                              BlockPos anchor, Codec<PalettedContainer<BlockState>> codec)
            throws IOException {
        requireCustomVisuals(root, dimension);
        int min = requireInt(root, "minSectionY");
        int max = requireInt(root, "maxSectionY");
        if (min < -MAX_VERTICAL_SECTIONS || max > MAX_VERTICAL_SECTIONS
                || max <= min || max - min > MAX_VERTICAL_SECTIONS) {
            throw new IOException("Invalid portal snapshot height");
        }
        long[] columnArray = root.getLongArray("loadedColumns").orElseThrow(() -> new IOException("Missing chunk coverage"));
        if (columnArray.length == 0 || columnArray.length > MAX_COLUMNS) throw new IOException("Invalid chunk count");
        Set<Long> columns = new HashSet<>(columnArray.length);
        for (long column : columnArray) {
            if (!columns.add(column)) throw new IOException("Duplicate chunk column");
        }

        ListTag sections = root.getList("sections").orElseThrow(() -> new IOException("Missing portal snapshot sections"));
        if (sections.size() > MAX_SECTIONS) throw new IOException("Invalid section count");
        Map<SectionKey, PalettedContainer<BlockState>> states = new HashMap<>(sections.size());
        Map<SectionKey, SnapshotBiomes> biomes = new HashMap<>();
        for (int i = 0; i < sections.size(); i++) {
            CompoundTag tag = sections.getCompound(i).orElseThrow(() -> new IOException("Invalid section"));
            int x = requireInt(tag, "x");
            int y = requireInt(tag, "y");
            int z = requireInt(tag, "z");
            SectionKey key = new SectionKey(x, y, z);
            if (y < min || y >= max || !columns.contains(ChunkPos.pack(x, z)) || states.containsKey(key)) {
                throw new IOException("Invalid or repeated portal snapshot section position");
            }
            PalettedContainer<BlockState> palette = tag.read("states", codec, NbtOps.INSTANCE)
                    .orElseThrow(() -> new IOException("Cannot decode a block-state palette"));
            states.put(key, palette);
            if (tag.contains("biomes")) biomes.put(key, SnapshotBiomes.read(tag.getCompoundOrEmpty("biomes")));
        }
        var airBiomes = root.getListOrEmpty("airBiomes");
        if (airBiomes.size() > MAX_AIR_BIOME_SECTIONS) throw new IOException("Invalid air biome count");
        for (int i = 0; i < airBiomes.size(); i++) {
            var tag = airBiomes.getCompound(i).orElseThrow(() -> new IOException("Invalid air biome section"));
            int x = requireInt(tag, "x"), y = requireInt(tag, "y"), z = requireInt(tag, "z");
            var key = new SectionKey(x, y, z);
            if (y < min || y >= max || !columns.contains(ChunkPos.pack(x, z))
                    || states.containsKey(key) || biomes.containsKey(key)) {
                throw new IOException("Invalid or repeated air biome position");
            }
            biomes.put(key, SnapshotBiomes.read(tag.getCompoundOrEmpty("biomes")));
        }
        if (!columns.contains(ChunkPos.pack(anchor.getX() >> 4, anchor.getZ() >> 4))) {
            throw new IOException("Snapshot omits the arrival chunk");
        }
        var atmosphere = SnapshotAtmosphere.read(root.getCompoundOrEmpty("atmosphere"), dimension);
        boolean skyLight = root.getBooleanOr("skyLight", atmosphere.skybox() == Skybox.OVERWORLD);
        var cardinal = dimension.equals("minecraft:the_nether") ? CardinalLighting.Type.NETHER : CardinalLighting.Type.DEFAULT;
        String savedCardinal = root.getStringOr("cardinalLight", "");
        for (var type : CardinalLighting.Type.values()) {
            if (type.getSerializedName().equals(savedCardinal)) cardinal = type;
        }
        return new SnapshotRegion(destination, dimension, anchor, min, max, columns, states, biomes,
                SnapshotDecor.read(root, min, max, columns), atmosphere,
                SnapshotLighting.read(root.getCompoundOrEmpty("lighting"), dimension, skyLight), skyLight, cardinal,
                SnapshotWeather.read(root.getCompoundOrEmpty("weather"), dimension, anchor,
                        min * 16, max * 16, columns));
    }

    private static boolean knownStockDimension(String dimension) {
        return switch (dimension) {
            case "minecraft:overworld", "minecraft:the_nether", "minecraft:the_end" -> true;
            default -> false;
        };
    }

    // Stock snapshots may predate these fields because their defaults are known.
    // No such default is authoritative for an arbitrary registered dimension.
    private static void requireCustomVisuals(CompoundTag root, String dimension) throws IOException {
        if (knownStockDimension(dimension)) return;
        var atmosphere = root.getCompoundOrEmpty("atmosphere");
        var light = root.getCompoundOrEmpty("lighting");
        var sky = atmosphere.getStringOr("skybox", "");
        var cardinal = root.getStringOr("cardinalLight", "");
        if (root.getBoolean("skyLight").isEmpty()
                || java.util.Arrays.stream(Skybox.values()).noneMatch(v -> v.getSerializedName().equals(sky))
                || java.util.Arrays.stream(CardinalLighting.Type.values()).noneMatch(v -> v.getSerializedName().equals(cardinal))
                || !finiteFields(atmosphere, "skyR", "skyG", "skyB", "fogR", "fogG", "fogB", "fogStart", "fogEnd")
                || !finiteFields(light, "skyFactor")
                || !finiteFields(light.getCompoundOrEmpty("blockTint"), "r", "g", "b")
                || !finiteFields(light.getCompoundOrEmpty("skyColor"), "r", "g", "b")
                || !finiteFields(light.getCompoundOrEmpty("ambient"), "r", "g", "b")) {
            throw new IOException("Custom destination lacks captured visual attributes");
        }
        if (Skybox.OVERWORLD.getSerializedName().equals(sky)
                && SnapshotCelestials.read(atmosphere.getCompoundOrEmpty("celestials")) == null) {
            throw new IOException("Custom destination lacks captured celestial attributes");
        }
    }

    private static boolean finiteFields(CompoundTag tag, String... fields) {
        for (var field : fields) if (!Float.isFinite(tag.getFloatOr(field, Float.NaN))) return false;
        return true;
    }

    SnapshotWeather weather() { return weather; }

    boolean hasSkyLight() { return skyLight; }

    CardinalLighting.Type cardinalLightType() { return cardinalLight; }

    SnapshotAtmosphere atmosphere() {
        return atmosphere;
    }

    SnapshotLighting lighting() {
        return lighting;
    }

    String destinationDimension() {
        return destinationDimension;
    }

    BlockPos destinationAnchor() {
        return destinationAnchor;
    }

    record EndFacingRule(Float yawOffset, Float pitchOffset) {}

    record EndArrival(SnapshotRegion region, net.minecraft.world.phys.Vec3 position, float yaw, float pitch,
                      EndFacingRule facingRule) {
        EndArrival(SnapshotRegion region, net.minecraft.world.phys.Vec3 position, float yaw, float pitch) {
            this(region, position, yaw, pitch, null);
        }

        TextCameraAngles facing(float sourceYaw, float sourcePitch, boolean legacyIntegratedEntrance) {
            var rule = facingRule;
            if (rule == null) return new TextCameraAngles(yaw, legacyIntegratedEntrance ? sourcePitch : pitch);
            float targetYaw = rule.yawOffset() == null ? yaw : sourceYaw + rule.yawOffset();
            float targetPitch = rule.pitchOffset() == null ? pitch : sourcePitch + rule.pitchOffset();
            return new TextCameraAngles(net.minecraft.util.Mth.wrapDegrees(targetYaw),
                    net.minecraft.util.Mth.clamp(targetPitch, -90f, 90f));
        }
    }

    Optional<BlockState> blockState(BlockPos pos) {
        int x = pos.getX() >> 4, y = pos.getY() >> 4, z = pos.getZ() >> 4;
        if (y < minY || y >= maxY || !columns.contains(ChunkPos.pack(x, z))) return Optional.empty();
        PalettedContainer<BlockState> palette = blocks.get(new SectionKey(x, y, z));
        return Optional.of(palette == null ? Blocks.AIR.defaultBlockState()
                : palette.get(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15));
    }

    net.minecraft.resources.Identifier biomeAt(BlockPos pos) {
        var part = biomes.get(new SectionKey(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4));
        return part == null ? null : part.at(pos);
    }

    SnapshotDecor decor() {
        return decor;
    }

    int minBlockY() {
        return minY * 16;
    }

    int height() {
        return (maxY - minY) * 16;
    }

    java.util.List<net.minecraft.core.SectionPos> sectionsNear(net.minecraft.core.SectionPos anchor, int cap) {
        return blocks.keySet().stream().sorted(java.util.Comparator
                .<SectionKey>comparingLong(p -> {
                    long dx = (long) p.x - anchor.x(), dy = (long) p.y - anchor.y(), dz = (long) p.z - anchor.z();
                    return dx * dx + dy * dy + dz * dz;
                }).thenComparingInt(SectionKey::x).thenComparingInt(SectionKey::y).thenComparingInt(SectionKey::z))
                .limit(cap).map(p -> net.minecraft.core.SectionPos.of(p.x, p.y, p.z)).toList();
    }

    Set<Long> columns() {
        return columns;
    }

    int highestSection(int x, int z) {
        for (int y = maxY - 1; y >= minY; y--) {
            if (hasSection(x, y, z)) return y;
        }
        return minY - 1;
    }

    void forEachSectionState(net.minecraft.core.SectionPos section, java.util.function.Consumer<BlockState> each) {
        var palette = blocks.get(new SectionKey(section.x(), section.y(), section.z()));
        if (palette != null) palette.getAll(each);
    }

    /**
     * Visit only captured coordinates whose palette can contain a requested block. A false
     * visitor result stops enumeration; omitted sections and unknown columns are never loaded.
     */
    boolean findCapturedBlocks(java.util.function.Predicate<BlockState> matches,
                               java.util.function.BiPredicate<BlockPos, BlockState> visit) {
        var ordered = blocks.keySet().stream().sorted(java.util.Comparator.comparingInt(SectionKey::x)
                .thenComparingInt(SectionKey::y).thenComparingInt(SectionKey::z)).toList();
        for (var section : ordered) {
            var palette = blocks.get(section);
            if (!palette.maybeHas(matches)) continue;
            for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                var state = palette.get(x, y, z);
                if (matches.test(state)
                        && !visit.test(new BlockPos((section.x() << 4) + x, (section.y() << 4) + y,
                        (section.z() << 4) + z), state)) return false;
            }
        }
        return true;
    }

    boolean hasLeaves(net.minecraft.core.SectionPos section) {
        var palette = blocks.get(new SectionKey(section.x(), section.y(), section.z()));
        return palette != null && palette.maybeHas(
                state -> net.minecraft.client.renderer.block.ModelBlockRenderer.forceOpaque(false, state));
    }

    boolean hasSection(int x, int y, int z) {
        return blocks.containsKey(new SectionKey(x, y, z));
    }

    void findBlockLightSources(int x, int z, java.util.function.BiConsumer<BlockPos, BlockState> sink) {
        for (int y = minY; y < maxY; y++) {
            PalettedContainer<BlockState> palette = blocks.get(new SectionKey(x, y, z));
            if (palette == null || !palette.maybeHas(state -> state.getLightEmission() > 0)) continue;
            for (int ly = 0; ly < 16; ly++) {
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        BlockState state = palette.get(lx, ly, lz);
                        if (state.getLightEmission() > 0) {
                            sink.accept(new BlockPos(x * 16 + lx, y * 16 + ly, z * 16 + lz), state);
                        }
                    }
                }
            }
        }
    }

    PortalOpening destination() {
        return destination;
    }

    int sectionCount() {
        return blocks.size();
    }

    private static PortalOpening readOpening(CompoundTag tag) throws IOException {
        String dimension = tag.getStringOr("dimension", "");
        int[] p = tag.getIntArray("corner").orElseThrow(() -> new IOException("Missing portal corner"));
        String plane = tag.getStringOr("axis", "");
        int width = requireInt(tag, "width");
        int height = requireInt(tag, "height");
        if (!dimension.equals("minecraft:overworld") && !dimension.equals("minecraft:the_nether")
                || p.length != 3 || Math.abs((long) p[0]) > 30_000_000 || Math.abs((long) p[2]) > 30_000_000
                || Math.abs((long) p[1]) > 4096 || width < 2 || height < 3
                || width > PortalShape.MAX_WIDTH || height > PortalShape.MAX_HEIGHT) {
            throw new IOException("Invalid portal opening");
        }
        Direction.Axis axis = switch (plane) {
            case "x" -> Direction.Axis.X;
            case "z" -> Direction.Axis.Z;
            default -> throw new IOException("Invalid portal axis");
        };
        return new PortalOpening(dimension, new BlockPos(p[0], p[1], p[2]), axis, width, height);
    }

    private static int requireInt(CompoundTag tag, String name) throws IOException {
        return tag.getInt(name).orElseThrow(() -> new IOException("Missing snapshot field: " + name));
    }

    private record SectionKey(int x, int y, int z) {}
}
