package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.config.PortalSettings;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Bounded, optional observations for visual precipitation only. Unknown cells stay dry. */
record SnapshotWeather(float strength, int centerX, int eyeY, int centerZ, List<Column> columns) {
    static final String EXPERIMENT = "clientSidePortals.previewWeather";
    static final SnapshotWeather DRY = new SnapshotWeather(0, 0, 0, 0, List.of());
    static final int SAMPLE_RADIUS = 14;
    static final int RENDER_RADIUS_LIMIT = 12;
    private static final int MAX_COLUMNS = (SAMPLE_RADIUS * 2 + 1) * (SAMPLE_RADIUS * 2 + 1);
    private static final int FIELDS = 5;

    record Column(int x, int z, int topOfOccluder, boolean snow, int light) {}

    SnapshotWeather {
        columns = List.copyOf(columns);
    }

    static boolean enabled() {
        return developmentOverride() || PortalSettings.destinationPrecipitation();
    }

    static boolean developmentOverride() {
        return Boolean.getBoolean(EXPERIMENT) && FabricLoader.getInstance().isDevelopmentEnvironment();
    }

    boolean wet() {
        return strength > 0 && !columns.isEmpty();
    }

    static SnapshotWeather capture(ClientLevel level, Vec3 eye, Set<ChunkPos> savedColumns) {
        if (!enabled() || !level.dimension().equals(Level.OVERWORLD)) return DRY;
        float strength = level.getRainLevel(1);
        if (!(strength > 0) || !Float.isFinite(strength)) return DRY;
        BlockPos origin = BlockPos.containing(eye);
        var columns = new ArrayList<Column>();
        var position = new BlockPos.MutableBlockPos();
        for (int z = origin.getZ() - SAMPLE_RADIUS; z <= origin.getZ() + SAMPLE_RADIUS; z++) {
            for (int x = origin.getX() - SAMPLE_RADIUS; x <= origin.getX() + SAMPLE_RADIUS; x++) {
                if (!savedColumns.contains(new ChunkPos(x >> 4, z >> 4))) continue;
                var type = level.getPrecipitationAt(position.set(x, origin.getY(), z));
                if (type == Biome.Precipitation.NONE) continue;
                int height = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
                int light = LightCoordsUtil.getLightCoords(level, position.set(x, Math.max(height, origin.getY()), z));
                columns.add(new Column(x, z, height, type == Biome.Precipitation.SNOW, light));
            }
        }
        if (columns.isEmpty()) return DRY;
        return new SnapshotWeather(Math.min(1, strength), origin.getX(), origin.getY(), origin.getZ(), columns);
    }

    CompoundTag toTag() {
        var tag = new CompoundTag();
        tag.putFloat("strength", strength);
        tag.putIntArray("origin", new int[]{centerX, eyeY, centerZ});
        int[] cells = new int[columns.size() * FIELDS];
        int i = 0;
        for (var column : columns) {
            cells[i++] = column.x;
            cells[i++] = column.z;
            cells[i++] = column.topOfOccluder;
            cells[i++] = column.snow ? 2 : 1;
            cells[i++] = column.light;
        }
        tag.putIntArray("cells", cells);
        return tag;
    }

    static SnapshotWeather read(CompoundTag tag, String dimension, BlockPos anchor, int minY, int maxY,
                                Set<Long> loadedChunks) {
        if (!"minecraft:overworld".equals(dimension)) return DRY;
        float strength = tag.getFloatOr("strength", 0);
        if (!(strength > 0) || strength > 1 || !Float.isFinite(strength)) return DRY;
        int[] origin = tag.getIntArray("origin").orElse(null);
        int[] cells = tag.getIntArray("cells").orElse(null);
        if (origin == null || origin.length != 3 || cells == null || cells.length == 0
                || cells.length > MAX_COLUMNS * FIELDS || cells.length % FIELDS != 0) return DRY;
        // A confirmed Nether exit or settled End arrival supplies the anchor.
        // Malformed optional weather never makes a terrain snapshot unusable.
        if (Math.abs((long) origin[0] - anchor.getX()) > 64 || Math.abs((long) origin[2] - anchor.getZ()) > 64
                || origin[1] < minY || origin[1] >= maxY) return DRY;
        var columns = new ArrayList<Column>(cells.length / FIELDS);
        var seen = new HashSet<Long>();
        for (int i = 0; i < cells.length; i += FIELDS) {
            int x = cells[i], z = cells[i + 1], y = cells[i + 2], type = cells[i + 3], light = cells[i + 4];
            if (Math.abs((long) x - origin[0]) > SAMPLE_RADIUS || Math.abs((long) z - origin[2]) > SAMPLE_RADIUS
                    || y < minY || y > maxY || type < 1 || type > 2
                    || LightCoordsUtil.pack(LightCoordsUtil.block(light), LightCoordsUtil.sky(light)) != light
                    || !loadedChunks.contains(ChunkPos.pack(x >> 4, z >> 4))
                    || !seen.add(ChunkPos.pack(x, z))) return DRY;
            columns.add(new Column(x, z, y, type == 2, light));
        }
        return new SnapshotWeather(strength, origin[0], origin[1], origin[2], columns);
    }
}
