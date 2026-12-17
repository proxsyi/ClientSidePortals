package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.config.PortalSettings;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import com.mojang.math.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded, in-process visual observations from already loaded singleplayer chunks.
 * A read is queued on the server thread; no world/entity reference or packet reaches the renderer.
 */
final class LocalPreviewProps {
    private static final int ITEM_LIMIT = 48;
    private static final int BOAT_LIMIT = 16;
    private static final int FALLING_BLOCK_LIMIT = 16;
    private static final int PRIMED_TNT_LIMIT = 8;
    private static final int PAINTING_LIMIT = 8;
    private static final int EXPERIENCE_ORB_LIMIT = 8;
    private static final int LIGHTNING_LIMIT = 4;
    // Covers any entity not handled by one of the custom-geometry categories
    // above (items, boats, falling blocks, TNT, paintings, lightning, XP
    // orbs, text) by reading its vanilla synced data generically, so a new
    // mob/entity type needs no new code here. See GENERIC_EXCLUDED below.
    private static final int GENERIC_LIMIT = 64;
    private static final double RADIUS = 24;
    // Server-thread cache of framed-map colours: an entry is replaced only
    // when the saved data changed, so unchanged maps share one array copy
    // instead of cloning 16 KiB per observation.
    private static final Map<net.minecraft.world.level.saveddata.maps.MapId, byte[]> MAP_COLOR_CACHE = new HashMap<>();
    private static final EntityTypeTest<Entity, ItemEntity> ITEM_TYPE = EntityTypeTest.forClass(ItemEntity.class);
    private static final EntityTypeTest<Entity, AbstractBoat> BOAT_TYPE = EntityTypeTest.forClass(AbstractBoat.class);
    private static final EntityTypeTest<Entity, FallingBlockEntity> FALLING_BLOCK_TYPE =
            EntityTypeTest.forClass(FallingBlockEntity.class);
    private static final EntityTypeTest<Entity, net.minecraft.world.entity.item.PrimedTnt> PRIMED_TNT_TYPE =
            EntityTypeTest.forClass(net.minecraft.world.entity.item.PrimedTnt.class);
    private static final EntityTypeTest<Entity, net.minecraft.world.entity.decoration.painting.Painting> PAINTING_TYPE =
            EntityTypeTest.forClass(net.minecraft.world.entity.decoration.painting.Painting.class);
    private static final EntityTypeTest<Entity, net.minecraft.world.entity.ExperienceOrb> EXPERIENCE_ORB_TYPE =
            EntityTypeTest.forClass(net.minecraft.world.entity.ExperienceOrb.class);
    private static final EntityTypeTest<Entity, net.minecraft.world.entity.LightningBolt> LIGHTNING_TYPE =
            EntityTypeTest.forClass(net.minecraft.world.entity.LightningBolt.class);
    // Any entity NOT one of the custom-geometry categories above, and not a
    // player, flows through the generic snapshot path below by its own
    // vanilla synced data - no per-species class check is added here for
    // new mobs/entities; only genuinely different *rendering techniques*
    // (item icon quads, boat hull material, falling block/TNT block quads,
    // painting/lightning/XP-orb custom geometry, font-rendered text) are
    // excluded, because those bypass the standard EntityRenderer model path
    // entirely and need their own draw code regardless of species.
    private static final Class<?>[] GENERIC_EXCLUDED = {
            ItemEntity.class, AbstractBoat.class, FallingBlockEntity.class,
            net.minecraft.world.entity.item.PrimedTnt.class,
            net.minecraft.world.entity.decoration.painting.Painting.class,
            net.minecraft.world.entity.LightningBolt.class,
            net.minecraft.world.entity.ExperienceOrb.class,
            net.minecraft.world.entity.Display.TextDisplay.class,
            net.minecraft.world.entity.player.Player.class,
    };
    // Display builds its render transformation only on the client, from the
    // synced entity data; invoke that same private builder server-side
    // (read-only, cached) so the observed values match vanilla exactly.
    private static final java.lang.reflect.Method DISPLAY_CREATE_TRANSFORMATION = createTransformationMethod();

    private static java.lang.reflect.Method createTransformationMethod() {
        try {
            var method = net.minecraft.world.entity.Display.class.getDeclaredMethod("createTransformation",
                    net.minecraft.network.syncher.SynchedEntityData.class);
            method.setAccessible(true);
            return method;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Display transformation builder unavailable", failure);
        }
    }

    private static Transformation displayTransformation(net.minecraft.world.entity.Display display) {
        try {
            return (Transformation) DISPLAY_CREATE_TRANSFORMATION.invoke(null, display.getEntityData());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Display transformation unreadable", failure);
        }
    }

    // Tick/read calls belong to the render client thread. Only the completed reply crosses threads.
    private Request wanted;
    private View lastKnown;
    private volatile Reply reply;
    private volatile boolean pending;
    private int ticks;

    void tick(Minecraft client, String destinationDimension, Vec3 anchor) {
        var server = client.getSingleplayerServer();
        var dimension = Identifier.tryParse(destinationDimension);
        boolean entityPreviews = PortalSettings.nativeEntityPreviews();
        if (server == null || server.isPublished() || dimension == null) {
            wanted = null;
            lastKnown = null;
            return;
        }
        var key = ResourceKey.create(Registries.DIMENSION, dimension);
        if (wanted == null || wanted.server() != server || !wanted.dimension().equals(key)
                || !wanted.anchor().equals(anchor) || wanted.nativeEntityPreviews() != entityPreviews) {
            wanted = new Request(server, key, anchor, entityPreviews);
            lastKnown = null;
            ticks = 0;
        }
        int tick = ticks++;
        if (pending || (tick & 1) != 0) return;
        var request = wanted;
        pending = true;
        server.execute(() -> {
            try {
                if (!server.isPublished())
                    reply = new Reply(request, sample(server.getLevel(key), anchor, request.nativeEntityPreviews()));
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

    private static View sample(ServerLevel level, Vec3 anchor, boolean includeEntityPreviews) {
        if (level == null || !loaded(level, BlockPos.containing(anchor))) {
            return null;
        }
        var area = new AABB(anchor.x - RADIUS, anchor.y - RADIUS, anchor.z - RADIUS,
                anchor.x + RADIUS, anchor.y + RADIUS, anchor.z + RADIUS);
        var itemView = new ArrayList<Item>();
        var boatView = new ArrayList<Boat>();
        var fallingBlockView = new ArrayList<FallingBlock>();
        var primedTntView = new ArrayList<PrimedTnt>();
        var paintingView = new ArrayList<Painting>();
        var experienceOrbView = new ArrayList<ExperienceOrb>();
        var lightningView = new ArrayList<Lightning>();
        var genericView = new ArrayList<GenericEntity>();
        if (includeEntityPreviews) {
            var items = new ArrayList<ItemEntity>();
            level.getEntities(ITEM_TYPE, area, entity -> present(level, entity) && !entity.getItem().isEmpty(),
                    items, ITEM_LIMIT);
            for (var item : items) {
                itemView.add(new Item(item.position(), item.getItem().copy(), item.getAge(), item.bobOffs,
                        item.getId(), light(level, item)));
            }
            var boats = new ArrayList<AbstractBoat>();
            level.getEntities(BOAT_TYPE, area,
                    entity -> present(level, entity) && SnapshotDecor.isKnownBoat(entity.getType()), boats, BOAT_LIMIT);
            for (var boat : boats) {
                boatView.add(new Boat(boat.position(), boat.getType(), boat.getYRot(), boat.getXRot(), boat.tickCount,
                        boat.getId(), boat.getHurtTime(), boat.getHurtDir(), boat.getDamage(), boat.getBubbleAngle(1),
                        boat.getRowingTime(0, 1), boat.getRowingTime(1, 1), boat.isUnderWater(), light(level, boat)));
            }
            var fallingBlocks = new ArrayList<FallingBlockEntity>();
            level.getEntities(FALLING_BLOCK_TYPE, area,
                    entity -> present(level, entity) && !entity.getBlockState().isAir(),
                    fallingBlocks, FALLING_BLOCK_LIMIT);
            for (var falling : fallingBlocks) {
                fallingBlockView.add(new FallingBlock(falling.position(), falling.getBlockState(),
                        falling.getStartPos(), light(level, falling)));
            }
            var tnts = new ArrayList<net.minecraft.world.entity.item.PrimedTnt>();
            level.getEntities(PRIMED_TNT_TYPE, area,
                    entity -> present(level, entity) && !entity.getBlockState().isAir(),
                    tnts, PRIMED_TNT_LIMIT);
            for (var tnt : tnts) {
                primedTntView.add(new PrimedTnt(tnt.position(), tnt.getBlockState(), tnt.getFuse(),
                        light(level, tnt)));
            }
            var paintings = new ArrayList<net.minecraft.world.entity.decoration.painting.Painting>();
            level.getEntities(PAINTING_TYPE, area, entity -> present(level, entity), paintings, PAINTING_LIMIT);
            for (var painting : paintings) {
                var variant = painting.getVariant().value();
                var observed = new net.minecraft.world.entity.decoration.painting.PaintingVariant(
                        variant.width(), variant.height(), variant.assetId(), java.util.Optional.empty(), java.util.Optional.empty());
                paintingView.add(new Painting(painting.position(), painting.getDirection(), observed,
                        painting.tickCount, painting.getId(), light(level, painting)));
            }
            var orbs = new ArrayList<net.minecraft.world.entity.ExperienceOrb>();
            level.getEntities(EXPERIENCE_ORB_TYPE, area, entity -> present(level, entity), orbs, EXPERIENCE_ORB_LIMIT);
            for (var orb : orbs) {
                experienceOrbView.add(new ExperienceOrb(orb.position(), orb.tickCount, orb.getId(),
                        light(level, orb), orb.getIcon(), orb.getValue()));
            }
            var bolts = new ArrayList<net.minecraft.world.entity.LightningBolt>();
            level.getEntities(LIGHTNING_TYPE, area, entity -> present(level, entity), bolts, LIGHTNING_LIMIT);
            for (var bolt : bolts) {
                lightningView.add(new Lightning(bolt.position(), bolt.seed, bolt.tickCount, bolt.getId()));
            }
            // Generic path: any entity not in GENERIC_EXCLUDED, captured through
            // vanilla's own synced-data mechanism (the same one entity-sync
            // packets use), so a brand-new mob/entity needs no new code here.
            var generics = new ArrayList<Entity>();
            level.getEntities(EntityTypeTest.forClass(Entity.class), area, entity -> present(level, entity) && generic(entity),
                    generics, GENERIC_LIMIT);
            for (var entity : generics) {
                boolean living = entity instanceof net.minecraft.world.entity.LivingEntity;
                var livingEntity = living ? (net.minecraft.world.entity.LivingEntity) entity : null;
                // getNonDefaultValues() is null when every synced value is
                // still at its default (e.g. a plain minecart); normalize so
                // neither the map scan nor assignValues sees null.
                var synced = entity.getEntityData().getNonDefaultValues();
                if (synced == null) synced = List.of();
                genericView.add(new GenericEntity(entity.getType(), entity.getId(), entity.position(),
                        entity.getYRot(), entity.getXRot(), living ? livingEntity.yBodyRot : entity.getYRot(),
                        entity.getPose(), entity.tickCount,
                        entity instanceof net.minecraft.world.entity.AgeableMob ageable && ageable.isBaby(),
                        living ? livingEntity.walkAnimation.position() : 0f,
                        living ? livingEntity.walkAnimation.speed() : 0f,
                        synced, light(level, entity), capturedMap(level, synced)));
            }
        }
        var textEntities = new ArrayList<net.minecraft.world.entity.Display.TextDisplay>();
        level.getEntities(EntityTypeTest.forClass(net.minecraft.world.entity.Display.TextDisplay.class), area,
                entity -> present(level, entity), textEntities, SnapshotTexts.LIMIT);
        var texts = textEntities.stream().map(label -> SnapshotTexts.sample(label, light(level, label)))
                .filter(java.util.Objects::nonNull).toList();
        return new View(List.copyOf(itemView), List.copyOf(boatView), List.copyOf(fallingBlockView),
                List.copyOf(primedTntView), List.copyOf(paintingView), List.copyOf(experienceOrbView),
                List.copyOf(lightningView), List.copyOf(genericView), texts, false, System.nanoTime());
    }

    // Any entity whose synced item stack carries a MAP_ID component gets
    // the map's colors/decorations captured from the source level (item
    // frames today; detection is by component, not by species).
    private static CapturedMap capturedMap(ServerLevel level,
            List<net.minecraft.network.syncher.SynchedEntityData.DataValue<?>> syncedValues) {
        for (var value : syncedValues) {
            if (value.value() instanceof net.minecraft.world.item.ItemStack stack
                    && stack.get(net.minecraft.core.component.DataComponents.MAP_ID) instanceof
                    net.minecraft.world.level.saveddata.maps.MapId mapId) {
                var data = level.getMapData(mapId);
                if (data == null) return null;
                var decorations = new ArrayList<net.minecraft.world.level.saveddata.maps.MapDecoration>();
                for (var decoration : data.getDecorations()) decorations.add(decoration);
                return new CapturedMap(mapId, data.colors.clone(), List.copyOf(decorations));
            }
        }
        return null;
    }

    private static boolean present(ServerLevel level, Entity entity) {
        return !entity.isRemoved() && !entity.isInvisible() && loaded(level, entity.blockPosition());
    }

    private static boolean generic(Entity entity) {
        for (var excluded : GENERIC_EXCLUDED) if (excluded.isInstance(entity)) return false;
        return true;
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

    record View(List<Item> items, List<Boat> boats, List<FallingBlock> fallingBlocks,
                List<PrimedTnt> primedTnts, List<Painting> paintings, List<ExperienceOrb> experienceOrbs,
                List<Lightning> lightnings, List<GenericEntity> generic,
                List<SnapshotTexts> texts, boolean historical, long observedNanos) {
        View(List<Item> items, List<Boat> boats) {
            this(items, boats, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), false, System.nanoTime());
        }

        View(List<Item> items, List<Boat> boats, boolean historical) {
            this(items, boats, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), historical, System.nanoTime());
        }

        View(List<Item> items, List<Boat> boats, List<SnapshotTexts> texts, boolean historical, long observedNanos) {
            this(items, boats, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), texts, historical, observedNanos);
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
    record FallingBlock(Vec3 position, BlockState state, BlockPos startPos, int packedLight) {}
    record PrimedTnt(Vec3 position, BlockState state, int fuse, int packedLight) {}
    record MapDecorationVisual(net.minecraft.resources.Identifier sprite, byte x, byte y, byte rot,
                               boolean renderOnFrame) {}
    record Painting(Vec3 position, net.minecraft.core.Direction direction,
                    net.minecraft.world.entity.decoration.painting.PaintingVariant variant,
                    int age, int id, int packedLight) {}
    record ExperienceOrb(Vec3 position, int age, int id, int packedLight, int icon, int value) {}
    record Lightning(Vec3 position, long seed, int age, int id) {}
    /**
     * One snapshot of any entity not covered by a custom-geometry category
     * above, captured through vanilla's own generic synced-data mechanism
     * (the same one used by entity-sync network packets) plus the handful
     * of common Entity/LivingEntity fields that are not part of synced data
     * (position/rotation, pose, walk-animation, body yaw). A brand-new mob
     * or entity type needs no new field or record here - it flows through
     * this one path automatically.
     */
    record GenericEntity(EntityType<?> type, int id, Vec3 position, float yaw, float pitch, float bodyRot,
                        net.minecraft.world.entity.Pose pose, int age, boolean baby, float walkPos, float walkSpeed,
                        List<net.minecraft.network.syncher.SynchedEntityData.DataValue<?>> syncedValues,
                        int packedLight, CapturedMap map) {}

    // Framed-map payload captured from the source level: the destination
    // dimension's map data does not ride entity-sync packets, so a client
    // that never received the map packet (player in another dimension, the
    // common portal case) would have nothing to draw. Colors are the raw
    // 128x128 palette indices; decorations are copied with their names.
    record CapturedMap(net.minecraft.world.level.saveddata.maps.MapId id, byte[] colors,
                       List<net.minecraft.world.level.saveddata.maps.MapDecoration> decorations) {}
    private record Request(IntegratedServer server, ResourceKey<Level> dimension, Vec3 anchor,
                           boolean nativeEntityPreviews) {}
    private record Reply(Request request, View view) {}
}
