package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;

/** Finds a visible loaded portal in the local world and lazily prepares its confirmed cache. */
final class AutomaticPreviews {
    private static final Logger LOGGER = LoggerFactory.getLogger("client_side_portals");
    private static final double DISTANCE = 20;
    private static final Sighting OCCLUDED = new Sighting(null);
    private static final float[][] SAMPLES = {
            {0, 0}, {-0.4f, 0}, {0.4f, 0}, {0, -0.4f}, {0, 0.4f},
            {-0.4f, -0.4f}, {-0.4f, 0.4f}, {0.4f, -0.4f}, {0.4f, 0.4f},
            {-0.8f, 0}, {0.8f, 0}, {0, -0.8f}, {0, 0.8f},
            {-0.8f, -0.8f}, {-0.8f, 0.8f}, {0.8f, -0.8f}, {0.8f, 0.8f}
    };
    private static final java.util.concurrent.ExecutorService WORKER = Executors.newSingleThreadExecutor(job -> {
        Thread thread = new Thread(job, "Client Side Portals preview reader");
        thread.setDaemon(true);
        return thread;
    });
    private static boolean enabled = true;
    private static boolean busy;
    private static Request wanted;
    private static long tick;
    private static long retryTick;
    private static long generation;

    private AutomaticPreviews() {}

    static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(AutomaticPreviews::tick);
    }

    static void enable(boolean on) {
        enabled = on;
        wanted = null;
        generation++;
        retryTick = 0;
    }

    private static void tick(Minecraft client) {
        if (++tick % 4 != 0 || !enabled) return;
        ClientLevel level = client.level;
        var server = client.getSingleplayerServer();
        if (level == null || server == null || client.player == null) {
            wanted = null;
            return;
        }
        PortalOpening portal = sight(client, level);
        var next = portal == null ? null : new Request(level, portal);
        if (!java.util.Objects.equals(wanted, next)) {
            wanted = next;
            retryTick = tick;
        }
        if (next == null || busy || tick < retryTick || PreviewSession.isActiveFor(level, portal)) return;
        retryTick = tick + 60;

        Path directory = server.getWorldPath(LevelResource.ROOT).resolve("client-side-portals");
        Path file = NetherSnapshots.fileFor(directory, portal);
        var paletteCodec = PalettedContainer.codecRW(BlockState.CODEC,
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
        long started = generation;
        busy = true;
        CompletableFuture.supplyAsync(() -> {
            if (!Files.isRegularFile(file)) return null;
            try {
                SnapshotRegion region = SnapshotRegion.read(file, portal, paletteCodec);
                PortalOpening target = region.destination();
                if (portal.width() != target.width() || portal.height() != target.height()) return null;
                return new Prepared(region, SnapshotBlockLight.rebuild(region));
            } catch (IOException | RuntimeException e) {
                throw new CompletionException(e);
            }
        }, WORKER).whenComplete((prepared, failure) -> client.execute(() -> {
            busy = false;
            if (!enabled || started != generation || !next.equals(wanted) || client.level != level
                    || client.getSingleplayerServer() != server) return;
            if (failure != null) {
                LOGGER.debug("Portal cache unavailable; keeping vanilla", failure);
                return;
            }
            if (prepared == null) return;
            if (!portal.equals(sight(client, level))) return;
            try {
                PreviewMeshProbe.compile(client, level, prepared.region, prepared.light, mesh -> {
                    PreviewSession.start(level, portal, prepared.region.destination(), mesh);
                    PreviewSession.queueNearby(client, prepared.region, prepared.light);
                });
            } catch (RuntimeException e) {
                LOGGER.warn("Could not activate the cached portal preview", e);
            }
        }));
    }

    private static PortalOpening sight(Minecraft client, ClientLevel level) {
        var camera = client.gameRenderer.mainCamera();
        if (camera == null) return null;
        Vec3 eye = camera.position();
        var inverse = camera.getViewRotationProjectionMatrix(new Matrix4f()).invert();
        for (float[] sample : SAMPLES) {
            var far = new Vector4f(sample[0], sample[1], 0.01f, 1f).mul(inverse);
            Vec3 direction = new Vec3(far.x, far.y, far.z).normalize();
            if (direction.lengthSqr() < 0.5 || !Double.isFinite(direction.lengthSqr())) continue;
            Sighting result = BlockGetter.traverseBlocks(eye, eye.add(direction.scale(DISTANCE)), level,
                    (world, pos) -> {
                        if (!world.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return OCCLUDED;
                        var state = world.getBlockState(pos);
                        if (state.is(Blocks.NETHER_PORTAL)) return new Sighting(pos.immutable());
                        return state.isSolidRender() ? OCCLUDED : null;
                    }, ignored -> OCCLUDED);
            if (result.pos != null) {
                var opening = PortalOpening.at(level, result.pos);
                if (opening.isPresent()) return opening.get();
            }
        }
        return null;
    }

    private record Sighting(BlockPos pos) {}
    private record Request(ClientLevel level, PortalOpening portal) {}
    private record Prepared(SnapshotRegion region, SnapshotBlockLight light) {}
}
