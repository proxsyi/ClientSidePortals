package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Historical visual data only: no entity construction, inventory payload, or tick behavior. */
record SnapshotDecor(List<Drop> drops, List<Marker> blockEntities, List<SavedBoat> boats, List<SnapshotTexts> texts) {
    private static final int LIMIT = 2_048;
    static final int BOAT_LIMIT = 32;
    static final SnapshotDecor EMPTY = new SnapshotDecor(List.of(), List.of(), List.of(), List.of());
    private static final Set<EntityType<?>> VANILLA_BOATS = Set.of(
            EntityTypes.OAK_BOAT, EntityTypes.OAK_CHEST_BOAT,
            EntityTypes.SPRUCE_BOAT, EntityTypes.SPRUCE_CHEST_BOAT,
            EntityTypes.BIRCH_BOAT, EntityTypes.BIRCH_CHEST_BOAT,
            EntityTypes.JUNGLE_BOAT, EntityTypes.JUNGLE_CHEST_BOAT,
            EntityTypes.ACACIA_BOAT, EntityTypes.ACACIA_CHEST_BOAT,
            EntityTypes.DARK_OAK_BOAT, EntityTypes.DARK_OAK_CHEST_BOAT,
            EntityTypes.MANGROVE_BOAT, EntityTypes.MANGROVE_CHEST_BOAT,
            EntityTypes.CHERRY_BOAT, EntityTypes.CHERRY_CHEST_BOAT,
            EntityTypes.PALE_OAK_BOAT, EntityTypes.PALE_OAK_CHEST_BOAT,
            EntityTypes.POPLAR_BOAT, EntityTypes.POPLAR_CHEST_BOAT,
            EntityTypes.BAMBOO_RAFT, EntityTypes.BAMBOO_CHEST_RAFT);

    static boolean isKnownBoat(EntityType<?> type) {
        return type != null && VANILLA_BOATS.contains(type);
    }

    static SnapshotDecor read(CompoundTag root, int minSection, int maxSection, Set<Long> columns) {
        var drops = new ArrayList<Drop>();
        var markers = new ArrayList<Marker>();
        var boats = new ArrayList<SavedBoat>();
        var dropTags = root.getListOrEmpty("items");
        for (int n = 0; n < Math.min(dropTags.size(), LIMIT); n++) {
            CompoundTag tag = dropTags.getCompoundOrEmpty(n);
            CompoundTag item = tag.getCompoundOrEmpty("stack");
            var id = identifier(item.getStringOr("id", ""));
            var pos = position(tag, minSection, maxSection, columns);
            int count = item.getIntOr("count", 1);
            if (id == null || pos == null || count < 1 || count > 1_024) continue;
            float bob = finite(tag.getFloatOr("bob", (pos.hashCode() & 255) * (6.2831855f / 255)), 0);
            int age = Math.clamp(tag.getIntOr("age", 0), 0, 6_000);
            drops.add(new Drop(id, pos, count, age, bob, light(tag)));
        }
        var markerTags = root.getListOrEmpty("blockEntities");
        for (int n = 0; n < Math.min(markerTags.size(), LIMIT); n++) {
            var tag = markerTags.getCompoundOrEmpty(n);
            var id = identifier(tag.getStringOr("type", ""));
            int x = tag.getIntOr("x", Integer.MIN_VALUE);
            int y = tag.getIntOr("y", Integer.MIN_VALUE);
            int z = tag.getIntOr("z", Integer.MIN_VALUE);
            if (id == null || Math.abs((long) x) > 30_000_000 || Math.abs((long) z) > 30_000_000
                    || y < minSection * 16 || y >= maxSection * 16 || !columns.contains(ChunkPos.pack(x >> 4, z >> 4))) continue;
            markers.add(new Marker(id, new BlockPos(x, y, z), PreviewChests.read(tag)));
        }
        var boatTags = root.getListOrEmpty("boats");
        for (int n = 0; n < Math.min(boatTags.size(), BOAT_LIMIT); n++) {
            var tag = boatTags.getCompoundOrEmpty(n);
            var id = identifier(tag.getStringOr("type", ""));
            var pos = position(tag, minSection, maxSection, columns);
            if (id == null || pos == null) continue;
            var type = BuiltInRegistries.ENTITY_TYPE.getValue(id);
            if (!isKnownBoat(type)) continue;
            boats.add(new SavedBoat(type, pos, Mth.wrapDegrees(finite(tag.getFloatOr("yaw", 0), 0)),
                    Mth.wrapDegrees(finite(tag.getFloatOr("pitch", 0), 0)),
                    tag.getBooleanOr("underwater", false), light(tag)));
        }
        var texts = new ArrayList<SnapshotTexts>();
        var textTags = root.getListOrEmpty("texts");
        for (int n = 0; n < Math.min(textTags.size(), SnapshotTexts.LIMIT); n++) {
            var tag = textTags.getCompoundOrEmpty(n);
            var pos = position(tag, minSection, maxSection, columns);
            if (pos == null) continue;
            var text = SnapshotTexts.read(tag, pos);
            if (text != null) texts.add(text);
        }
        return drops.isEmpty() && markers.isEmpty() && boats.isEmpty() && texts.isEmpty() ? EMPTY
                : new SnapshotDecor(List.copyOf(drops), List.copyOf(markers), List.copyOf(boats), List.copyOf(texts));
    }

    LocalPreviewProps.View historical() {
        var items = new ArrayList<LocalPreviewProps.Item>();
        for (var saved : drops) {
            var known = BuiltInRegistries.ITEM.getOptional(saved.id()).orElse(null);
            if (known == null) continue;
            var stack = new ItemStack(known, saved.count());
            if (stack.isEmpty()) continue;
            items.add(new LocalPreviewProps.Item(saved.position(), stack, saved.age(),
                    saved.bob(), saved.position().hashCode(), saved.light()));
        }
        var boatView = boats.stream().map(saved -> new LocalPreviewProps.Boat(saved.position(), saved.type(),
                saved.yaw(), saved.pitch(), 0, saved.position().hashCode(), 0, 0, 0, 0, 0, 0,
                saved.underwater(), saved.light())).toList();
        return new LocalPreviewProps.View(List.copyOf(items), boatView, texts, true, System.nanoTime());
    }

    private static Vec3 position(CompoundTag tag, int minSection, int maxSection, Set<Long> columns) {
        double x = tag.getDoubleOr("x", Double.NaN);
        double y = tag.getDoubleOr("y", Double.NaN);
        double z = tag.getDoubleOr("z", Double.NaN);
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000
                || y < minSection * 16.0 || y >= maxSection * 16.0) return null;
        var pos = BlockPos.containing(x, y, z);
        return columns.contains(ChunkPos.pack(pos.getX() >> 4, pos.getZ() >> 4)) ? new Vec3(x, y, z) : null;
    }

    private static int light(CompoundTag tag) {
        int packed = tag.getIntOr("light", LightCoordsUtil.FULL_BRIGHT);
        return packed == LightCoordsUtil.pack(LightCoordsUtil.block(packed), LightCoordsUtil.sky(packed))
                ? packed : LightCoordsUtil.FULL_BRIGHT;
    }

    private static float finite(float value, float fallback) {
        return Float.isFinite(value) ? value : fallback;
    }

    private static Identifier identifier(String input) {
        return input.length() <= 128 && input.contains(":") ? Identifier.tryParse(input) : null;
    }

    record Drop(Identifier id, Vec3 position, int count, float age, float bob, int light) {}
    record Marker(Identifier id, BlockPos position, PreviewChests.Visual chestVisual) {}
    record SavedBoat(EntityType<?> type, Vec3 position, float yaw, float pitch, boolean underwater, int light) {}
}
