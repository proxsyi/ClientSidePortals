package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/** Records actual End exits. Unlike Nether links, the destination is an observed pose, not a portal block. */
public final class EndSnapshotCapture {
    private static final Logger LOGGER = LoggerFactory.getLogger("client_side_portals");
    private static final int CHUNK_SETTLE_TICKS = 15;
    private static final long MAX_NBT_BYTES = 96L * 1024 * 1024;
    private static final ExecutorService DISK = Executors.newSingleThreadExecutor(job -> {
        Thread thread = new Thread(job, "Client Side Portals End cache");
        thread.setDaemon(true);
        return thread;
    });
    private static final AtomicBoolean WRITING = new AtomicBoolean();
    private static volatile long completed;
    private static Pending pending;

    private EndSnapshotCapture() {}

    public static void register() {
        if (FabricLoader.getInstance().isDevelopmentEnvironment())
            ClientTickEvents.END_CLIENT_TICK.register(EndSnapshotCapture::tick);
    }

    public static void beforeRespawn(Minecraft client, ClientLevel target) {
        pending = null;
        if (!FabricLoader.getInstance().isDevelopmentEnvironment() || client.level == null
                || client.player == null || client.getSingleplayerServer() == null || target == null
                || WRITING.get()) return;
        if (client.level.dimension().equals(Level.END) == target.dimension().equals(Level.END)) return;
        var patch = EndPortalPatch.touching(client.level, client.player.getBoundingBox());
        if (patch.isEmpty()) return;
        pending = new Pending(client.getSingleplayerServer(), target, patch.get());
    }

    private static void tick(Minecraft client) {
        Pending state = pending;
        if (state == null) return;
        var player = client.player;
        if (client.level != state.target || client.getSingleplayerServer() != state.server || player == null
                || state.remaining-- <= 0) {
            pending = null;
            return;
        }
        if (client.gui.screen() instanceof LevelLoadingScreen || !client.level.hasChunk(
                player.chunkPosition().x(), player.chunkPosition().z())) return;
        if (state.position == null) {
            state.position = player.position();
            state.yaw = player.getYRot();
            state.pitch = player.getXRot();
        }
        if (state.settle-- > 0) return;
        pending = null;
        // Moving away before the arrival chunks settle is not evidence for the same camera scene.
        if (player.position().distanceToSqr(state.position) > 64) return;
        if (!WRITING.compareAndSet(false, true)) return;
        NetherSnapshots.Capture capture;
        try {
            BlockPos arrival = BlockPos.containing(state.position);
            capture = NetherSnapshots.capture(client.level, new ChunkPos(arrival.getX() >> 4, arrival.getZ() >> 4),
                    client.options.getEffectiveRenderDistance());
        } catch (RuntimeException ex) {
            WRITING.set(false);
            LOGGER.warn("Could not capture the observed End route", ex);
            return;
        }
        Path dir = state.server.getWorldPath(LevelResource.ROOT).resolve("client-side-portals").resolve("end-routes");
        DISK.execute(() -> {
            try {
                write(state, capture, dir);
                completed++;
                LOGGER.info("Stored {} End portal tiles linked to an observed {} arrival",
                        state.patch.tiles().size(), state.target.dimension().identifier());
            } catch (IOException | RuntimeException ex) {
                LOGGER.warn("Could not persist the observed End route", ex);
            } finally {
                WRITING.set(false);
            }
        });
    }

    private static void write(Pending state, NetherSnapshots.Capture capture, Path dir) throws IOException {
        Files.createDirectories(dir);
        var root = NetherSnapshots.encodeRegion(capture);
        root.putString("route", "end_portal");
        root.put("viewer", state.patch.toTag());
        CompoundTag arrival = new CompoundTag();
        arrival.putString("dimension", state.target.dimension().identifier().toString());
        arrival.putDouble("x", state.position.x);
        arrival.putDouble("y", state.position.y);
        arrival.putDouble("z", state.position.z);
        arrival.putFloat("yaw", state.yaw);
        arrival.putFloat("pitch", state.pitch);
        root.put("arrival", arrival);
        Path stage = Files.createTempFile(dir, "end-snapshot-", ".tmp");
        try {
            NbtIo.writeCompressed(root, stage);
            var check = NbtIo.readCompressed(stage, NbtAccounter.create(MAX_NBT_BYTES));
            if (!check.getCompoundOrEmpty("viewer").equals(state.patch.toTag())
                    || !arrival.equals(check.getCompoundOrEmpty("arrival"))
                    || check.getListOrEmpty("sections").size() != capture.sections().size()) {
                throw new IOException("End arrival cache did not round-trip");
            }
            Files.move(stage, NetherSnapshots.fileFor(dir, state.patch.key()),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(stage);
        }
    }

    public static long completedCount() {
        return completed;
    }

    private static final class Pending {
        final IntegratedServer server;
        final ClientLevel target;
        final EndPortalPatch patch;
        int remaining = 300;
        int settle = CHUNK_SETTLE_TICKS;
        Vec3 position;
        float yaw;
        float pitch;

        Pending(IntegratedServer server, ClientLevel target, EndPortalPatch patch) {
            this.server = server;
            this.target = target;
            this.patch = patch;
        }
    }
}
