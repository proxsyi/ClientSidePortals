package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Bounded, in-process visual observations from already loaded singleplayer chunks.
 * A read is queued on the server thread; no world/entity reference or packet reaches the renderer.
 */
final class LocalPreviewProps {
    private static final int ITEM_LIMIT = 48;
    private static final int BOAT_LIMIT = 16;
    private static final double RADIUS = 24;
    private static final EntityTypeTest<Entity, ItemEntity> ITEM_TYPE = EntityTypeTest.forClass(ItemEntity.class);
    private static final EntityTypeTest<Entity, AbstractBoat> BOAT_TYPE = EntityTypeTest.forClass(AbstractBoat.class);

    // Tick/read calls belong to the render client thread. Only the completed reply crosses threads.
    private Request wanted;
    private View lastKnown;
    private volatile Reply reply;
    private volatile boolean pending;
    private int ticks;

    void tick(Minecraft client, String destinationDimension, Vec3 anchor) {
        var server = client.getSingleplayerServer();
        var dimension = Identifier.tryParse(destinationDimension);
        if (server == null || server.isPublished() || dimension == null) {
            wanted = null;
            lastKnown = null;
            return;
        }
        var key = ResourceKey.create(Registries.DIMENSION, dimension);
        if (wanted == null || wanted.server() != server || !wanted.dimension().equals(key)
                || !wanted.anchor().equals(anchor)) {
            wanted = new Request(server, key, anchor);
            lastKnown = null;
            ticks = 0;
        }
        int tick = ticks++;
        if (pending || (tick & 1) != 0) return;
        var request = wanted;
        pending = true;
        server.execute(() -> {
            try {
                if (!server.isPublished()) reply = new Reply(request, sample(server.getLevel(key), anchor));
            } finally {
                pending = false;
            }
        });
    }

    /** Null means no observation yet; an empty live view replaces stale historical items. */
    View view() {
        var done = reply;
        if (wanted == null) return null;
        if (done != null && done.request() == wanted) {
            if (done.view() != null) {
                lastKnown = done.view();
            } else if (lastKnown != null && !lastKnown.historical()) {
                lastKnown = new View(lastKnown.items(), lastKnown.boats(), lastKnown.texts(), true, lastKnown.observedNanos());
            }
        }
        // When a portal ticket expires the server may unload the destination; keep the
        // last observed render-only data rather than unexpectedly restoring older drops.
        return lastKnown;
    }

    private static View sample(ServerLevel level, Vec3 anchor) {
        if (level == null || !loaded(level, BlockPos.containing(anchor))) return null;
        var area = new AABB(anchor.x - RADIUS, anchor.y - RADIUS, anchor.z - RADIUS,
                anchor.x + RADIUS, anchor.y + RADIUS, anchor.z + RADIUS);
        var items = new ArrayList<ItemEntity>();
        level.getEntities(ITEM_TYPE, area, entity -> present(level, entity) && !entity.getItem().isEmpty(),
                items, ITEM_LIMIT);
        var boats = new ArrayList<AbstractBoat>();
        level.getEntities(BOAT_TYPE, area, entity -> present(level, entity) && SnapshotDecor.isKnownBoat(entity.getType()),
                boats, BOAT_LIMIT);

        var itemView = new ArrayList<Item>(items.size());
        for (var item : items) {
            itemView.add(new Item(item.position(), item.getItem().copy(), item.getAge(), item.bobOffs,
                    item.getId(), light(level, item)));
        }
        var boatView = new ArrayList<Boat>(boats.size());
        for (var boat : boats) {
            boatView.add(new Boat(boat.position(), boat.getType(), boat.getYRot(), boat.getXRot(), boat.tickCount,
                    boat.getId(), boat.getHurtTime(), boat.getHurtDir(), boat.getDamage(), boat.getBubbleAngle(1),
                    boat.getRowingTime(0, 1), boat.getRowingTime(1, 1), boat.isUnderWater(), light(level, boat)));
        }
        var textEntities = new ArrayList<net.minecraft.world.entity.Display.TextDisplay>();
        level.getEntities(EntityTypeTest.forClass(net.minecraft.world.entity.Display.TextDisplay.class), area,
                entity -> present(level, entity), textEntities, SnapshotTexts.LIMIT);
        var texts = textEntities.stream().map(label -> SnapshotTexts.sample(label, light(level, label)))
                .filter(java.util.Objects::nonNull).toList();
        return new View(List.copyOf(itemView), List.copyOf(boatView), texts, false, System.nanoTime());
    }

    private static boolean present(ServerLevel level, Entity entity) {
        return !entity.isRemoved() && !entity.isInvisible() && loaded(level, entity.blockPosition());
    }

    private static boolean loaded(ServerLevel level, BlockPos pos) {
        int x = pos.getX() >> 4, z = pos.getZ() >> 4;
        return level.getChunkSource().hasChunk(x, z) && level.areEntitiesLoaded(ChunkPos.pack(x, z));
    }

    private static int light(ServerLevel level, Entity entity) {
        BlockPos pos = BlockPos.containing(entity.getLightProbePosition(1));
        return LightCoordsUtil.pack(entity.isOnFire() ? 15 : level.getBrightness(LightLayer.BLOCK, pos),
                level.getBrightness(LightLayer.SKY, pos));
    }

    record View(List<Item> items, List<Boat> boats, List<SnapshotTexts> texts, boolean historical, long observedNanos) {
        View(List<Item> items, List<Boat> boats) {
            this(items, boats, false);
        }

        View(List<Item> items, List<Boat> boats, boolean historical) {
            this(items, boats, List.of(), historical, System.nanoTime());
        }

        float itemAge(Item item) {
            float elapsed = Math.max(0, (System.nanoTime() - observedNanos) / 50_000_000f);
            // Native bob/spin remains visual-only after unload; live samples stay
            // close to the tick age of the actual item without extrapolating position.
            return item.age() + (historical ? elapsed : Math.min(elapsed, 2f));
        }
    }
    record Item(Vec3 position, ItemStack stack, float age, float bobOffset, int entityId, int packedLight) {}
    record Boat(Vec3 position, EntityType<?> type, float yaw, float pitch, float age, int entityId,
                int hurtTime, int hurtDir, float damage, float bubbleAngle, float rowingLeft, float rowingRight,
                boolean underwater, int packedLight) {}
    private record Request(IntegratedServer server, ResourceKey<Level> dimension, Vec3 anchor) {}
    private record Reply(Request request, View view) {}
}
