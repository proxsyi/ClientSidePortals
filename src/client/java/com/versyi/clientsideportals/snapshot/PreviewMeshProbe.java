package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.render.DetachedPortalRenderer;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Generates and verifies one real Minecraft terrain mesh without drawing into the scene. */
public final class PreviewMeshProbe {
    private static final Logger LOGGER = LoggerFactory.getLogger("client_side_portals");
    private static boolean pending;
    private static boolean registered;

    private PreviewMeshProbe() {}

    public static boolean preparedLocalCrossing(Minecraft client) {
        if (client.level == null || client.player == null || PortalCacheScope.current(client) == null
                || client.player.isCreative() || client.player.isSpectator()) return false;
        return PortalOpening.nearPlayer(client.level, client.player.getBoundingBox(), 0.2)
                .filter(portal -> PreviewSession.isPreparedFor(client.level, portal)).isPresent();
    }

    public static NetherLanding predictedNetherLanding(Minecraft client) {
        return PreviewSession.predictedNetherLanding(client);
    }

    public static com.versyi.clientsideportals.transition.SnapshotArrival retainArrival(Minecraft client,
            ClientLevel destination, NetherLanding landing) {
        return PreviewSession.retainArrival(client, destination, landing);
    }

    public static com.versyi.clientsideportals.transition.SnapshotArrival retainEndArrival(Minecraft client,
            ClientLevel destination, BlockPos sourceTile, NetherLanding landing) {
        return PreviewSession.retainEndArrival(client, destination, sourceTile, landing);
    }

    public static com.mojang.blaze3d.pipeline.RenderTarget preparedNetherFrame(Minecraft client, NetherLanding landing) {
        return PreviewSession.preparedNetherFrame(client, landing);
    }

    public static void onWorldLogin(Minecraft client, net.minecraft.client.multiplayer.ClientPacketListener listener) {
        if (registered) AutomaticPreviews.onLogin(client, listener);
    }

    public static void onInitialPosition(Minecraft client, net.minecraft.client.multiplayer.ClientPacketListener listener) {
        if (registered) AutomaticPreviews.onInitialPosition(client, listener);
    }

    public static boolean sameEndSourceOpening(Minecraft client, java.util.List<BlockPos> tiles) {
        return PreviewSession.sameEndSourceOpening(client, tiles);
    }

    public static void register() {
        if (!FabricLoader.getInstance().isDevelopmentEnvironment() || !NativeScreenPlanes.available()) return;
        PreviewTarget.register();
        PortalWeather.register();
        DetachedPortalRenderer.register();
        PortalPixelSwirl.register();
        PortalSeam.register();
        PreviewDrops.register();
        PreviewSession.register();
        AutomaticPreviews.register();
        registered = true;
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) ->
                dispatcher.register(LiteralArgumentBuilder.<FabricClientCommandSource>literal("cspmesh")
                        .executes(context -> run(context.getSource(), false))
                        .then(LiteralArgumentBuilder.<FabricClientCommandSource>literal("preview")
                                .executes(context -> run(context.getSource(), true)))
                        .then(LiteralArgumentBuilder.<FabricClientCommandSource>literal("stats")
                                .executes(context -> {
                                    context.getSource().sendFeedback(Component.literal(PreviewTiming.startOrRead()));
                                    return 1;
                                }))
                        .then(LiteralArgumentBuilder.<FabricClientCommandSource>literal("pixels")
                                .executes(context -> {
                                    boolean active = PortalPixelSwirl.toggle();
                                    context.getSource().sendFeedback(Component.literal("Portal pixel prototype " + (active ? "on" : "off")));
                                    return 1;
                                }))
                        .then(LiteralArgumentBuilder.<FabricClientCommandSource>literal("auto")
                                .executes(context -> { AutomaticPreviews.enable(true); return 1; }))
                        .then(LiteralArgumentBuilder.<FabricClientCommandSource>literal("stop")
                                .executes(context -> { AutomaticPreviews.enable(false); PreviewSession.stop(); return 1; }))));
    }

    private static int run(FabricClientCommandSource source, boolean preview) {
        Minecraft client = source.getClient();
        ClientLevel level = client.level;
        var scope = PortalCacheScope.current(client);
        if (pending || scope == null || level == null) {
            source.sendError(Component.literal("Mesh probe needs an idle client with an enabled portal cache."));
            return 0;
        }
        var opening = PortalOpening.nearPlayer(level, source.getPlayer().getBoundingBox(), 8);
        if (opening.isEmpty()) {
            source.sendError(Component.literal("Move within eight blocks of a lit Nether portal."));
            return 0;
        }
        Path folder = scope.directory();
        Path file = NetherSnapshots.fileFor(folder, opening.get());
        if (!Files.isRegularFile(file)) {
            source.sendError(Component.literal("No saved destination for this opening. Cross in both directions first."));
            return 0;
        }
        var codec = PalettedContainer.codecRW(BlockState.CODEC,
                Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY), Blocks.AIR.defaultBlockState());
        pending = true;
        CompletableFuture.supplyAsync(() -> {
            try {
                SnapshotRegion region = SnapshotRegion.read(file, opening.get(), codec);
                return new Prepared(region, SnapshotBlockLight.rebuild(region));
            } catch (IOException ex) {
                throw new CompletionException(ex);
            }
        }).whenComplete((prepared, failure) -> client.execute(() -> {
            pending = false;
            if (client.level != level || !scope.equals(PortalCacheScope.current(client))) return;
            if (failure != null) {
                LOGGER.warn("Could not prepare detached terrain", failure);
                source.sendError(Component.literal("Could not prepare the portal snapshot."));
                return;
            }

            try {
                MeshStats stats = compileWithSprites(client, level, prepared.snapshot(), prepared.light(), mesh -> {
                    if (preview) {
                        PreviewSession.start(level, opening.get(), prepared.snapshot().destination(), mesh);
                        PreviewSession.queueNearby(client, prepared.snapshot(), prepared.light());
                    }
                });
                String message = "Detached portal mesh: " + stats.vertices() + " vertices in "
                        + stats.layers() + " layers (" + stats.elapsedMs() + " ms)";
                LOGGER.info(message);
                source.sendFeedback(Component.literal(message));
            } catch (RuntimeException ex) {
                LOGGER.warn("Detached section mesh failed", ex);
                source.sendError(Component.literal("Detached section mesh failed. Vanilla portal remains active."));
            }
        }));
        return 1;
    }

    private static final int NATIVE_IN_FLIGHT = 6;
    private static final int NATIVE_WORKERS = Math.clamp(Runtime.getRuntime().availableProcessors() / 3, 1, 3);
    // In-flight includes completed CPU buffers awaiting upload. Without this
    // extra bound a slow render thread could accumulate entire native packs.
    private static final java.util.concurrent.Semaphore NATIVE_SLOTS =
            new java.util.concurrent.Semaphore(NATIVE_IN_FLIGHT);
    private static final java.util.concurrent.ArrayBlockingQueue<SectionBufferBuilderPack> NATIVE_BUFFERS =
            new java.util.concurrent.ArrayBlockingQueue<>(NATIVE_IN_FLIGHT);
    private static final java.util.concurrent.ExecutorService NATIVE_MESH_WORKERS =
            new java.util.concurrent.ThreadPoolExecutor(NATIVE_WORKERS, NATIVE_WORKERS,
                    0, java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(NATIVE_IN_FLIGHT), work -> {
                        var thread = new Thread(work, "Client Side Portals native mesh");
                        thread.setDaemon(true);
                        thread.setPriority(Thread.NORM_PRIORITY - 1);
                        return thread;
                    });

    static NativeMesher nativeMesher(Minecraft client, ClientLevel level, SnapshotRegion region,
                                     SnapshotBlockLight light) {
        return new NativeMesher(client, level, region, light, terrainCompiler(client),
                client.getModelManager().getBlockStateModelSet());
    }

    static final class NativeMesher {
        private final Minecraft client;
        private final ClientLevel level;
        private final SnapshotRegion region;
        private final SnapshotBlockLight light;
        private final SectionCompiler compiler;
        private final net.minecraft.client.renderer.block.BlockStateModelSet models;

        private NativeMesher(Minecraft client, ClientLevel level, SnapshotRegion region, SnapshotBlockLight light,
                             SectionCompiler compiler, net.minecraft.client.renderer.block.BlockStateModelSet models) {
            this.client = client;
            this.level = level;
            this.region = region;
            this.light = light;
            this.compiler = compiler;
            this.models = models;
        }

        /**
         * Submit from the client thread. Null is normal backpressure, not a failed chunk.
         * Only the client/render thread may upload; either thread may discard/close.
         */
        CompletableFuture<NativeMesh> submit(SectionPos section) {
            if (!client.isSameThread()) throw new IllegalStateException("Portal mesh submission needs the client thread");
            if (!NATIVE_SLOTS.tryAcquire()) return null;
            try {
                // The wrapper has its own biome-resolution cache. Capture its
                // live level metadata here; worker getters only read the detached
                // palettes and the fully propagated, now immutable light maps.
                var input = new DetachedSectionRegion(level, region, light);
                var future = new CompletableFuture<NativeMesh>();
                NATIVE_MESH_WORKERS.execute(() -> build(section, input, future));
                return future;
            } catch (java.util.concurrent.RejectedExecutionException saturated) {
                NATIVE_SLOTS.release();
                return null;
            } catch (RuntimeException | Error failure) {
                NATIVE_SLOTS.release();
                throw failure;
            }
        }

        private void build(SectionPos section, DetachedSectionRegion input, CompletableFuture<NativeMesh> future) {
            SectionBufferBuilderPack leased = null;
            boolean transferred = false;
            try {
                if (future.isCancelled()) return;
                leased = NATIVE_BUFFERS.poll();
                if (leased == null) leased = new SectionBufferBuilderPack();
                var buffers = leased;
                // SectionCompiler's immutable model/configuration references also
                // serve vanilla parallel rebuilds; randomness, builders, output,
                // and sprite tracking are local to this task.
                long started = System.nanoTime();
                var result = PreviewAnimatedSprites.capture(models, input, section,
                        () -> compiler.compile(section, input, VertexSorting.DISTANCE_TO_ORIGIN, buffers));
                var mesh = new NativeMesh(result, leased, System.nanoTime() - started);
                transferred = true;
                if (!future.complete(mesh)) mesh.close();
            } catch (RuntimeException | Error failure) {
                future.completeExceptionally(failure);
                if (failure instanceof VirtualMachineError fatal) throw fatal;
            } finally {
                if (!transferred) {
                    try {
                        if (leased != null) leased.close();
                    } finally {
                        NATIVE_SLOTS.release();
                    }
                }
            }
        }
    }

    static final class NativeMesh implements AutoCloseable {
        private final PreviewAnimatedSprites.Compiled compiled;
        private final SectionBufferBuilderPack buffers;
        private final long compileNanos;
        private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();

        private NativeMesh(PreviewAnimatedSprites.Compiled compiled, SectionBufferBuilderPack buffers, long compileNanos) {
            this.compiled = compiled;
            this.buffers = buffers;
            this.compileNanos = compileNanos;
        }

        PreviewAnimatedSprites.Compiled compiled() { return compiled; }
        long compileNanos() { return compileNanos; }

        @Override public void close() {
            if (!closed.compareAndSet(false, true)) return;
            boolean pooled = false;
            try {
                compiled.mesh().release();
                buffers.clearAll();
                pooled = NATIVE_BUFFERS.offer(buffers);
            } finally {
                try {
                    if (!pooled) buffers.close();
                } finally {
                    NATIVE_SLOTS.release();
                }
            }
        }
    }

    static MeshStats compile(Minecraft client, ClientLevel level, SnapshotRegion region, SnapshotBlockLight light) {
        return compile(client, level, region, light, ignored -> {});
    }

    static MeshStats compile(Minecraft client, ClientLevel level, SnapshotRegion region, SnapshotBlockLight light,
                             java.util.function.Consumer<SectionCompiler.Results> consumer) {
        return compileWithSprites(client, level, region, light, compiled -> consumer.accept(compiled.mesh()));
    }

    static SectionCompiler terrainCompiler(Minecraft client) {
        var models = client.getModelManager();
        return new SectionCompiler(client.options.ambientOcclusion().get(), client.options.cutoutLeaves().get(),
                models.getBlockStateModelSet(), models.getFluidStateModelSet(), client.getBlockColors());
    }

    static MeshStats compileWithSprites(Minecraft client, ClientLevel level, SnapshotRegion region, SnapshotBlockLight light,
                                        java.util.function.Consumer<PreviewAnimatedSprites.Compiled> consumer) {
        var models = client.getModelManager();
        var compiler = terrainCompiler(client);
        var input = new DetachedSectionRegion(level, region, light);
        SectionPos section = SectionPos.of(region.destinationAnchor());
        try (var buffers = new SectionBufferBuilderPack()) {
            long start = System.nanoTime();
            var result = PreviewAnimatedSprites.capture(models.getBlockStateModelSet(), input, section,
                    () -> compiler.compile(section, input, VertexSorting.DISTANCE_TO_ORIGIN, buffers));
            var compiled = result.mesh();
            try {
                consumer.accept(result);
                int vertices = compiled.renderedLayers.values().stream()
                        .mapToInt(mesh -> mesh.drawState().vertexCount()).sum();
                return new MeshStats(vertices, compiled.renderedLayers.size(), (System.nanoTime() - start) / 1_000_000L);
            } finally {
                compiled.release();
            }
        }
    }

    record MeshStats(int vertices, int layers, long elapsedMs) {}

    private record Prepared(SnapshotRegion snapshot, SnapshotBlockLight light) {}
}
