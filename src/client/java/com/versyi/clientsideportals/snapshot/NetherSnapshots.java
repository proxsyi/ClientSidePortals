package com.versyi.clientsideportals.snapshot;

import com.mojang.serialization.Codec;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.Entity;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class NetherSnapshots {
    private static final Logger LOGGER = LoggerFactory.getLogger("client_side_portals");
    private static final int MAX_VISUAL_RECORDS = 2_048;
    // Small captures showed no reliable gain from delaying cache work. The denser
    // measured case had over two thousand sections and competed with visible preparation.
    private static final int LARGE_WRITE_SECTIONS = 2_000;
    private static final DeferredSnapshotWrites<CacheKey, CacheWrite> WRITES = new DeferredSnapshotWrites<>(2);
    private static final ExecutorService DISK = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Client Side Portals cache");
        thread.setDaemon(true);
        return thread;
    });
    // At most one submitted job; all waiting work is bounded and coalesced by file on the client thread.
    private static volatile boolean writing;
    private static Pending pending;
    private static ApproachLight approach;
    private static PortalEntry entry;
    private static long usedEntrySnapshots;
    private static int lastEntrySnapshotColumns;
    private static long deferredWritesAfterReveal;

    static long deferredWritesAfterReveal() { return deferredWritesAfterReveal; }

    static int lastEntrySnapshotColumns() { return lastEntrySnapshotColumns; }

    static long usedEntrySnapshots() { return usedEntrySnapshots; }

    private record PortalEntry(PortalCacheScope scope, ClientLevel level, PortalOpening opening, Capture data,
                               java.util.concurrent.CompletableFuture<AutomaticPreviews.PreparedReturn> prepared) {}

    private static PortalEntry takeEntry() {
        var result = entry;
        entry = null;
        return result;
    }

    private static void discardEntry() {
        var old = takeEntry();
        if (old != null) AutomaticPreviews.discardReturn(old.prepared());
    }

    private record ApproachLight(PortalCacheScope scope, ClientLevel level, PortalOpening opening,
                                 java.util.concurrent.CompletableFuture<PreparedLight> future,
                                 long startedAt, boolean refreshed) {}
    record PreparedLight(Capture capture, SnapshotBlockLight light) {}

    private NetherSnapshots() {}

    // Invoked after packet dispatch reaches the client thread, before the old level is detached.
    public static void beforeRespawn(Minecraft minecraft, ClientLevel next) {
        if (pending != null) AutomaticPreviews.discardReturn(pending.prepared);
        pending = null;
        var entered = takeEntry();
        var previousApproach = approach;
        approach = null;
        if (!NativeScreenPlanes.available()) {
            if (entered != null) AutomaticPreviews.discardReturn(entered.prepared());
            return;
        }
        ClientLevel old = minecraft.level;
        LocalPlayer player = minecraft.player;
        PortalCacheScope scope = PortalCacheScope.current(minecraft);
        if (old == null || player == null || scope == null || !isNetherPair(old, next)) {
            if (entered != null) AutomaticPreviews.discardReturn(entered.prepared());
            return;
        }
        Optional<PortalOpening> origin = PortalOpening.nearPlayer(old, player.getBoundingBox(), 0.35);
        if (entered != null) {
            if (entered.level() == old && scope.equals(entered.scope())
                    && origin.filter(entered.opening()::equals).isPresent()
                    && !entered.prepared().isCompletedExceptionally()) {
                pending = new Pending(scope, next, entered.opening(), entered.data(), entered.prepared(), 80);
                ++usedEntrySnapshots;
                lastEntrySnapshotColumns = entered.data().columns().size();
                LOGGER.info("Reused snapshot from portal contact ({} loaded chunks, {} sections)",
                        entered.data().columns().size(), entered.data().sections().size());
                return;
            }
            AutomaticPreviews.discardReturn(entered.prepared());
        }
        if (origin.isEmpty()) return;
        try {
            long start = System.nanoTime();
            Capture snapshot = capture(old, player.chunkPosition(), player.getEyePosition(), minecraft.options.getEffectiveRenderDistance());
            var bakedLight = old.dimension().equals(Level.NETHER) ? CrossingLight.capture(old, snapshot.columns()) : null;
            if (bakedLight != null && Boolean.getBoolean("clientSidePortals.testTurnbackOnly"))
                bakedLight.verifyNear(old, origin.get().corner());
            pending = new Pending(scope, next, origin.get(), snapshot,
                    AutomaticPreviews.prepareReturn(minecraft, old, next, player.getYRot(), origin.get(), snapshot, bakedLight,
                            bakedLight == null ? copySkySources(old, snapshot.columns()) : java.util.Map.of(),
                            bakedLight == null ? CrossingLight.copyBlock(old, snapshot.columns()) : null,
                            previousApproach != null && previousApproach.level() == old
                                    && previousApproach.scope().equals(scope) && previousApproach.opening().equals(origin.get())
                                    ? previousApproach.future().getNow(null) : null, 4), 80);
            LOGGER.info("Captured {} loaded chunks and {} nonempty sections in {} ms (awaiting exit portal)",
                    snapshot.columns().size(), snapshot.sections().size(), (System.nanoTime() - start) / 1_000_000);
        } catch (RuntimeException ex) {
            LOGGER.warn("Could not capture the departing level; keeping vanilla portal rendering", ex);
        }
    }

    // Stage the actual source as soon as the player's collision box reaches this opening.
    // Only a server-confirmed link can later publish or persist this snapshot.
    private static void stageEntry(Minecraft client) {
        ClientLevel level = client.level;
        LocalPlayer player = client.player;
        if (!AutomaticPreviews.enabled() || level == null || player == null
                || !level.dimension().equals(Level.OVERWORLD) && !level.dimension().equals(Level.NETHER)
                || player.isOnPortalCooldown()) {
            discardEntry();
            return;
        }
        var opening = PortalOpening.nearPlayer(level, player.getBoundingBox(), 0.12);
        if (opening.isEmpty()) {
            discardEntry();
            return;
        }
        var scope = PortalCacheScope.current(client);
        if (scope == null) {
            discardEntry();
            return;
        }
        if (entry != null && entry.level() == level && scope.equals(entry.scope())
                && entry.opening().equals(opening.get())) return;
        discardEntry();
        var source = opening.get();
        var snapshot = capture(level, player.chunkPosition(), player.getEyePosition(), client.options.getEffectiveRenderDistance());
        if (Boolean.getBoolean("clientSidePortals.testPortalResidency"))
            LOGGER.info("Entry coverage: {} columns around {}; configured radius {}, effective radius {}", snapshot.columns().size(),
                    player.chunkPosition(), client.options.renderDistance().get(), client.options.getEffectiveRenderDistance());
        var baked = level.dimension().equals(Level.NETHER) ? CrossingLight.capture(level, snapshot.columns()) : null;
        var prewarmed = approach != null && approach.level() == level && scope.equals(approach.scope())
                && approach.opening().equals(source) ? approach.future().getNow(null) : null;
        // The stock dimensions share this connection's biome registry and exact zoom seed.
        var prepared = AutomaticPreviews.prepareReturn(client, level, level, player.getYRot(), source, snapshot, baked,
                baked == null ? copySkySources(level, snapshot.columns()) : java.util.Map.of(),
                baked == null ? CrossingLight.copyBlock(level, snapshot.columns()) : null, prewarmed, 3);
        entry = new PortalEntry(scope, level, source, snapshot, prepared);
        LOGGER.debug("Staged source snapshot at first contact with {}", source);
    }

    private static java.util.Map<Long, int[]> copySkySources(ClientLevel level, List<ChunkPos> columns) {
        var result = new HashMap<Long, int[]>();
        for (ChunkPos pos : columns) {
            var chunk = level.getChunkSource().getChunk(pos.x(), pos.z(), ChunkStatus.FULL, false);
            if (chunk == null) continue;
            var values = new int[256];
            var sky = chunk.getSkyLightSources();
            for (int x = 0; x < 16; x++)
                for (int z = 0; z < 16; z++) values[x * 16 + z] = sky.getLowestSourceY(x, z);
            result.put(pos.pack(), values);
        }
        return java.util.Map.copyOf(result);
    }

    private static void stageApproach(Minecraft client) {
        if (Boolean.getBoolean("clientSidePortals.testTurnbackOnly")
                && Boolean.getBoolean("clientSidePortals.testNoApproachPreload")) return;
        ClientLevel level = client.level;
        LocalPlayer player = client.player;
        var scope = PortalCacheScope.current(client);
        if (!AutomaticPreviews.enabled() || level == null || player == null || scope == null
                || !level.dimension().equals(Level.OVERWORLD)) {
            approach = null;
            return;
        }
        long now = System.nanoTime();
        var opening = PortalOpening.nearPlayer(level, player.getBoundingBox(), 4);
        if (opening.isEmpty()) {
            approach = null;
            return;
        }
        boolean refresh = approach != null && approach.level() == level && approach.scope().equals(scope)
                && approach.opening().equals(opening.get());
        if (refresh && (approach.refreshed() || !approach.future().isDone()
                || now - approach.startedAt() < 250_000_000L)) return;
        var snapshot = captureApproachGuard(level, opening.get(), player.getEyePosition());
        approach = new ApproachLight(scope, level, opening.get(),
                java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        var region = SnapshotRegion.fromCapture(opening.get(), snapshot);
                        var guarded = region.lightGuard(2);
                        long start = System.nanoTime();
                        var light = SnapshotBlockLight.rebuild(guarded);
                        if (Boolean.getBoolean("clientSidePortals.testTurnbackOnly"))
                            LOGGER.info("Protected approach light: {} columns prepared in {} ms",
                                    guarded.columns().size(), (System.nanoTime() - start) / 1_000_000);
                        return new PreparedLight(snapshot, light);
                    } catch (IOException | RuntimeException e) {
                        return null;
                    }
                }, APPROACH_WORKER), now, refresh);
    }

    // Copy palettes only: this snapshot can prepare lighting, but must never supply visible blocks or biomes.
    private static Capture captureApproachGuard(ClientLevel level, PortalOpening opening, net.minecraft.world.phys.Vec3 eye) {
        int centerX = opening.corner().getX() >> 4, centerZ = opening.corner().getZ() >> 4;
        var columns = new ArrayList<ChunkPos>(25);
        var sections = new ArrayList<Section>();
        for (int z = centerZ - 2; z <= centerZ + 2; z++) {
            for (int x = centerX - 2; x <= centerX + 2; x++) {
                var chunk = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                if (chunk == null) continue;
                columns.add(new ChunkPos(x, z));
                var data = chunk.getSections();
                for (int index = 0; index < data.length; index++) {
                    if (data[index].hasOnlyAir()) continue;
                    sections.add(new Section(x, level.getSectionYFromSectionIndex(index), z,
                            data[index].getStates().copy(), null));
                }
            }
        }
        // The visible snapshot is taken later, on actual departure. These metadata values
        // are only required by the detached region constructor; lighting reads palettes.
        return new Capture(List.copyOf(columns), List.copyOf(sections), List.of(), new ListTag(),
                new ListTag(), new ListTag(), new ListTag(), level.getMinSectionY(), level.getMaxSectionY(), null,
                SnapshotAtmosphere.capture(level, eye), SnapshotLighting.capture(level, eye),
                level.dimensionType().hasSkyLight(), level.dimensionType().cardinalLightType(),
                SnapshotWeather.DRY);
    }

    private static final ExecutorService APPROACH_WORKER = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(1), job -> {
                var thread = new Thread(job, "Client Side Portals approach lighting");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.DiscardOldestPolicy());

    private record LightSection(int x, int y, int z) {}

    // Exact packed equality: a different palette order is conservatively rejected.
    static boolean sameGuardLightInputs(Capture first, Capture second, PortalOpening opening) {
        var origin = opening.corner();
        java.util.function.Predicate<ChunkPos> guard = column ->
                Math.abs(column.x() - (origin.getX() >> 4)) <= 2
                        && Math.abs(column.z() - (origin.getZ() >> 4)) <= 2;
        if (first.minSectionY() != second.minSectionY() || first.maxSectionY() != second.maxSectionY()
                || first.skyLight() != second.skyLight()) return false;
        var covered = new java.util.HashSet<>(first.columns());
        covered.removeIf(guard.negate());
        var current = new java.util.HashSet<>(second.columns());
        current.removeIf(guard.negate());
        if (!covered.equals(current)) return false;
        var sections = new HashMap<LightSection, Section>();
        first.sections().forEach(section -> {
            if (covered.contains(new ChunkPos(section.x(), section.z())))
                sections.put(new LightSection(section.x(), section.y(), section.z()), section);
        });
        var strategy = net.minecraft.world.level.chunk.Strategy.createForBlockStates(
                net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY);
        for (var now : second.sections()) {
            if (!covered.contains(new ChunkPos(now.x(), now.z()))) continue;
            var then = sections.remove(new LightSection(now.x(), now.y(), now.z()));
            if (then == null) return false;
            var a = then.states().pack(strategy);
            var b = now.states().pack(strategy);
            if (a.bitsPerEntry() != b.bitsPerEntry() || !a.paletteEntries().equals(b.paletteEntries())
                    || !java.util.Arrays.equals(a.storage().map(java.util.stream.LongStream::toArray).orElse(null),
                            b.storage().map(java.util.stream.LongStream::toArray).orElse(null))) return false;
        }
        return sections.isEmpty();
    }

    public static void tick(Minecraft minecraft) {
        try {
            stageEntry(minecraft);
            stageApproach(minecraft);
        } catch (RuntimeException failure) {
            approach = null;
            LOGGER.debug("Skipped speculative approach lighting", failure);
        }
        tryPublishArrival(minecraft, true);
        dispatchReadyWrite();
    }

    /** The position packet can bind a prepared exit without waiting for the next tick. */
    public static void onArrivalPosition(Minecraft minecraft) {
        tryPublishArrival(minecraft, false);
    }

    private static void tryPublishArrival(Minecraft minecraft, boolean expireTick) {
        Pending current = pending;
        if (current == null) return;
        LocalPlayer player = minecraft.player;
        if (!current.scope.equals(PortalCacheScope.current(minecraft)) || minecraft.level != current.next ||
                player == null || expireTick && current.remaining-- <= 0) {
            if (!expireTick) return;
            AutomaticPreviews.discardReturn(current.prepared);
            pending = null;
            return;
        }
        Optional<PortalOpening> target = PortalOpening.nearPlayer(current.next, player.getBoundingBox(), 1.6);
        if (target.isEmpty()) return;
        pending = null;
        PortalOpening viewer = target.get();
        AutomaticPreviews.publishCapture(current.scope, current.next, viewer, current.prepared);
        Path directory = current.scope.directory();
        boolean defer = current.capture.sections().size() >= LARGE_WRITE_SECTIONS
                || Boolean.getBoolean("clientSidePortals.testDeferredPortalWrite")
                && Boolean.getBoolean("clientSidePortals.testPortalResidency");
        CompletableFuture<SnapshotRegion> returnRegion = defer
                ? current.prepared.handle((prepared, failure) -> prepared == null ? null : prepared.region())
                : CompletableFuture.completedFuture(null);
        WRITES.offer(new CacheKey(directory, viewer), new CacheWrite(directory, current.origin, viewer,
                current.capture, returnRegion), defer, System.nanoTime());
        dispatchReadyWrite();
    }

    static void noteRenderFrame() {
        if (!WRITES.isEmpty()) WRITES.frame(System.nanoTime());
    }

    private static void dispatchReadyWrite() {
        if (writing || WRITES.isEmpty()) return;
        var dispatch = WRITES.poll(System.nanoTime(), entry -> {
            var region = entry.returnRegion().getNow(null);
            return region != null && PreviewSession.hasRenderedConfirmedReturn(region);
        });
        if (dispatch == null) return;
        if (dispatch.release() == DeferredSnapshotWrites.Release.QUIET_AFTER_REVEAL) deferredWritesAfterReveal++;
        var next = dispatch.value();
        writing = true;
        DISK.execute(() -> {
            try {
                Path saved = write(next.directory(), next.source(), next.viewer(), next.capture());
                LOGGER.info("Stored confirmed Nether crossing snapshot {} ({} -> {})",
                        saved.getFileName(), next.source().dimension(), next.viewer().dimension());
            } catch (IOException | RuntimeException ex) {
                LOGGER.warn("Could not write the portal snapshot; keeping the previous usable cache", ex);
            } finally {
                writing = false;
            }
        });
    }

    private record CacheKey(Path directory, PortalOpening viewer) {}

    private record CacheWrite(Path directory, PortalOpening source, PortalOpening viewer, Capture capture,
                              CompletableFuture<SnapshotRegion> returnRegion) {}

    public static boolean isNetherPair(ClientLevel old, ClientLevel next) {
        if (old == null || next == null) return false;
        return (old.dimension().equals(Level.OVERWORLD) && next.dimension().equals(Level.NETHER))
                || (old.dimension().equals(Level.NETHER) && next.dimension().equals(Level.OVERWORLD));
    }

    static Capture capture(ClientLevel level, ChunkPos center, net.minecraft.world.phys.Vec3 atmospherePosition, int renderDistance) {
        return capture(level, center, atmospherePosition, renderDistance, SnapshotRegion.MAX_SECTIONS);
    }

    static Capture capture(ClientLevel level, ChunkPos center, net.minecraft.world.phys.Vec3 atmospherePosition,
                           int renderDistance, int sectionBudget) {
        int radius = Math.min(32, Math.max(0, renderDistance));
        var columns = new ArrayList<ChunkPos>();
        var sections = new ArrayList<Section>();
        var included = new java.util.HashSet<ChunkPos>();
        var biomeHalo = new HashMap<ChunkPos, BitSet>();
        var blockEntities = new ListTag();
        var items = new ListTag();
        var boats = new ListTag();
        var texts = new ListTag();
        var client = Minecraft.getInstance();
        var itemOps = level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        var candidates = new ArrayList<LevelChunk>();
        for (int z = center.z() - radius; z <= center.z() + radius; z++) {
            for (int x = center.x() - radius; x <= center.x() + radius; x++) {
                LevelChunk chunk = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                if (chunk != null) candidates.add(chunk); // Never request/generate a chunk for a snapshot.
            }
        }
        candidates.sort(Comparator.comparingLong(chunk -> distanceSquared(chunk.getPos(), center)));
        for (LevelChunk chunk : candidates) {
            LevelChunkSection[] data = chunk.getSections();
            int nonempty = 0;
            for (LevelChunkSection section : data) {
                if (!section.hasOnlyAir()) nonempty++;
            }
            if (nonempty > sectionBudget - sections.size()) {
                LOGGER.warn("Portal snapshot section budget reached; captured {} of {} loaded columns",
                        columns.size(), candidates.size());
                // Never claim a column was loaded if any of its filled sections were omitted.
                break;
            }
            ChunkPos pos = chunk.getPos();
            columns.add(pos);
            included.add(pos);
            var occupied = new BitSet(data.length);
            for (int index = 0; index < data.length; index++) {
                if (data[index].hasOnlyAir()) continue;
                occupied.set(index);
                sections.add(new Section(pos.x(), level.getSectionYFromSectionIndex(index), pos.z(),
                        data[index].getStates().copy(), SnapshotBiomes.capture(data[index])));
            }
            if (!occupied.isEmpty()) {
                // Native biome zoom and the maximum client blend radius can sample the
                // adjoining section, including when the entire section is air.
                var nearby = (BitSet) occupied.clone();
                for (int y = occupied.nextSetBit(0); y >= 0; y = occupied.nextSetBit(y + 1)) {
                    nearby.set(Math.max(0, y - 1), Math.min(data.length, y + 2));
                }
                for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
                    var neighbor = new ChunkPos(pos.x() + dx, pos.z() + dz);
                    biomeHalo.computeIfAbsent(neighbor, key -> new BitSet()).or(nearby);
                }
            }
            for (Map.Entry<BlockPos, BlockEntity> e : chunk.getBlockEntities().entrySet()) {
                if (blockEntities.size() >= MAX_VISUAL_RECORDS) break;
                BlockPos p = e.getKey();
                // Do not save inventories, sign text, commands, or full block-entity NBT.
                CompoundTag visual = coordinates(p.getX(), p.getY(), p.getZ());
                visual.putString("type", BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(e.getValue().getType()).toString());
                PreviewChests.record(client, e.getValue(), visual, atmospherePosition);
                blockEntities.add(visual);
            }
        }
        var airBiomes = new ArrayList<BiomeSection>();
        halo: for (var chunk : candidates) {
            var pos = chunk.getPos();
            if (!included.contains(pos)) continue;
            var nearby = biomeHalo.get(pos);
            if (nearby == null) continue;
            var data = chunk.getSections();
            for (int y = nearby.nextSetBit(0); y >= 0; y = nearby.nextSetBit(y + 1)) {
                if (!data[y].hasOnlyAir()) continue;
                if (airBiomes.size() == SnapshotRegion.MAX_AIR_BIOME_SECTIONS) break halo;
                var biomes = SnapshotBiomes.capture(data[y]);
                if (biomes != null) airBiomes.add(new BiomeSection(pos.x(), level.getSectionYFromSectionIndex(y), pos.z(), biomes));
            }
        }
        for (Entity entity : level.entitiesForRendering()) {
            if (items.size() >= MAX_VISUAL_RECORDS && boats.size() >= SnapshotDecor.BOAT_LIMIT
                    && texts.size() >= SnapshotTexts.LIMIT) break;
            if (entity.isRemoved() || entity.isInvisible() || !included.contains(entity.chunkPosition())) continue;
            if (entity instanceof ItemEntity drop && items.size() < MAX_VISUAL_RECORDS) {
                ItemStack stack = drop.getItem();
                if (stack.isEmpty()) continue;
                CompoundTag visual = visualPosition(level, drop);
                // Only item identity, count, and visual timing; no arbitrary components.
                visual.store("stack", ItemStack.CODEC, itemOps, new ItemStack(stack.getItem(), stack.getCount()));
                visual.putInt("age", drop.getAge());
                visual.putFloat("bob", drop.bobOffs);
                items.add(visual);
            } else if (entity instanceof AbstractBoat boat && boats.size() < SnapshotDecor.BOAT_LIMIT
                    && SnapshotDecor.isKnownBoat(boat.getType())) {
                CompoundTag visual = visualPosition(level, boat);
                // Keep only pose/model information, never riders or chest inventory.
                visual.putString("type", BuiltInRegistries.ENTITY_TYPE.getKey(boat.getType()).toString());
                visual.putFloat("yaw", boat.getYRot());
                visual.putFloat("pitch", boat.getXRot());
                visual.putBoolean("underwater", boat.isUnderWater());
                boats.add(visual);
            } else if (entity instanceof net.minecraft.world.entity.Display.TextDisplay label
                    && texts.size() < SnapshotTexts.LIMIT) {
                // Match LevelExtractor's freeze/partial-tick choice for this entity.
                float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(!level.tickRateManager().isEntityFrozen(label));
                var lightPos = BlockPos.containing(label.getLightProbePosition(partial));
                int light = LightCoordsUtil.pack(label.isOnFire() ? 15 : level.getBrightness(LightLayer.BLOCK, lightPos),
                        level.getBrightness(LightLayer.SKY, lightPos));
                var visual = SnapshotTexts.sampleClient(label, light, partial);
                if (visual != null) {
                    var pos = BlockPos.containing(visual.position());
                    if (included.contains(new ChunkPos(pos.getX() >> 4, pos.getZ() >> 4))) texts.add(visual.toTag());
                }
            }
        }
        if (columns.isEmpty()) throw new IllegalStateException("No loaded columns for snapshot");
        return new Capture(columns, sections, airBiomes, blockEntities, items, boats, texts, level.getMinSectionY(),
                level.getMaxSectionY(), PalettedContainerFactory.create(level.registryAccess()).blockStatesContainerCodec(),
                SnapshotAtmosphere.capture(level, atmospherePosition), SnapshotLighting.capture(level, atmospherePosition),
                level.dimensionType().hasSkyLight(), level.dimensionType().cardinalLightType(),
                SnapshotWeather.capture(level, atmospherePosition, included));
    }

    private static CompoundTag visualPosition(ClientLevel level, Entity entity) {
        CompoundTag visual = new CompoundTag();
        visual.putDouble("x", entity.getX());
        visual.putDouble("y", entity.getY());
        visual.putDouble("z", entity.getZ());
        var lightPos = BlockPos.containing(entity.getLightProbePosition(1));
        visual.putInt("light", LightCoordsUtil.pack(entity.isOnFire() ? 15 : level.getBrightness(LightLayer.BLOCK, lightPos),
                level.getBrightness(LightLayer.SKY, lightPos)));
        return visual;
    }

    private static CompoundTag coordinates(int x, int y, int z) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("x", x);
        tag.putInt("y", y);
        tag.putInt("z", z);
        return tag;
    }

    static Path fileFor(Path directory, PortalOpening opening) {
        return fileFor(directory, opening.storageKey());
    }

    static Path fileFor(Path directory, String key) {
        try {
            byte[] data = key.getBytes(StandardCharsets.UTF_8);
            return directory.resolve(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)) + ".nbt");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static long distanceSquared(ChunkPos candidate, ChunkPos center) {
        long x = (long) candidate.x() - center.x(), z = (long) candidate.z() - center.z();
        return x * x + z * z;
    }

    static CompoundTag encodeRegion(Capture data) {
        CompoundTag root = new CompoundTag();
        root.putInt("schema", SnapshotRegion.SCHEMA);
        root.putInt("dataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        root.putInt("minSectionY", data.minSectionY);
        root.putInt("maxSectionY", data.maxSectionY);
        root.putLongArray("loadedColumns", data.columns.stream().mapToLong(ChunkPos::pack).toArray());
        root.put("blockEntities", data.blockEntities);
        root.put("items", data.items);
        if (!data.boats.isEmpty()) root.put("boats", data.boats);
        if (!data.texts.isEmpty()) root.put("texts", data.texts);
        root.put("atmosphere", data.atmosphere.toTag());
        root.put("lighting", data.lighting.toTag());
        // Weather geometry in a verified custom world must survive a dry capture.
        if (data.weather.hasCapturedColumns()) root.put("weather", data.weather.toTag());
        root.putBoolean("skyLight", data.skyLight);
        root.putString("cardinalLight", data.cardinalLight.getSerializedName());
        ListTag sections = new ListTag();
        for (Section section : data.sections) {
            CompoundTag tag = coordinates(section.x, section.y, section.z);
            Tag states = data.codec.encodeStart(NbtOps.INSTANCE, section.states).getOrThrow();
            tag.put("states", states);
            if (section.biomes != null) tag.put("biomes", section.biomes.toTag());
            sections.add(tag);
        }
        root.put("sections", sections);
        if (!data.airBiomes.isEmpty()) {
            ListTag halo = new ListTag();
            for (var section : data.airBiomes) {
                var tag = coordinates(section.x, section.y, section.z);
                tag.put("biomes", section.biomes.toTag());
                halo.add(tag);
            }
            root.put("airBiomes", halo);
        }
        return root;
    }

    private static Path write(Path dir, PortalOpening source, PortalOpening viewer, Capture data) throws IOException {
        Files.createDirectories(dir);
        CompoundTag root = encodeRegion(data);
        root.put("destination", source.toTag());
        root.put("viewer", viewer.toTag());
        Path file = fileFor(dir, viewer);
        Path stage = Files.createTempFile(dir, "snapshot-", ".tmp");
        try {
            NbtIo.writeCompressed(root, stage);
            // Read back with a byte budget before replacing the previous usable snapshot.
            SnapshotRegion verified = SnapshotRegion.read(stage, viewer, data.codec);
            if (!verified.destination().equals(source) || verified.sectionCount() != data.sections().size()) {
                throw new IOException("Snapshot verification failed");
            }
            Files.move(stage, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return file;
        } finally {
            Files.deleteIfExists(stage);
        }
    }

    record Section(int x, int y, int z, PalettedContainer<BlockState> states, SnapshotBiomes biomes) {}

    record BiomeSection(int x, int y, int z, SnapshotBiomes biomes) {}

    record Capture(List<ChunkPos> columns, List<Section> sections, List<BiomeSection> airBiomes, ListTag blockEntities, ListTag items, ListTag boats, ListTag texts,
                           int minSectionY, int maxSectionY, Codec<PalettedContainer<BlockState>> codec,
                           SnapshotAtmosphere atmosphere, SnapshotLighting lighting, boolean skyLight,
                           net.minecraft.world.level.CardinalLighting.Type cardinalLight, SnapshotWeather weather) {}

    private static final class Pending {
        final PortalCacheScope scope;
        final ClientLevel next;
        final PortalOpening origin;
        final Capture capture;
        final java.util.concurrent.CompletableFuture<AutomaticPreviews.PreparedReturn> prepared;
        int remaining;

        Pending(PortalCacheScope scope, ClientLevel next, PortalOpening origin, Capture capture,
                java.util.concurrent.CompletableFuture<AutomaticPreviews.PreparedReturn> prepared, int remaining) {
            this.scope = scope;
            this.next = next;
            this.origin = origin;
            this.capture = capture;
            this.prepared = prepared;
            this.remaining = remaining;
        }
    }
}
