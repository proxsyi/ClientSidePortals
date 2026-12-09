package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.SectionCompiler;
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

    public static com.mojang.blaze3d.pipeline.RenderTarget preparedNetherFrame(Minecraft client, NetherLanding landing) {
        return PreviewSession.preparedNetherFrame(client, landing);
    }

    public static com.mojang.blaze3d.pipeline.RenderTarget preparedNetherFrame(Minecraft client, NetherLanding landing,
                                                                               boolean allowCoarse) {
        return PreviewSession.preparedNetherFrame(client, landing, allowCoarse);
    }

    public static void register() {
        if (!FabricLoader.getInstance().isDevelopmentEnvironment()) return;
        PreviewTarget.register();
        PortalComposite.register();
        PortalPixelSwirl.register();
        PortalSeam.register();
        PreviewDrops.register();
        PreviewSession.register();
        AutomaticPreviews.register();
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

    // Retain only the running task and the latest waiting capture. Rapidly
    // switching visible portals cannot queue or retain an unbounded history.
    private static final java.util.concurrent.ExecutorService RELIGHT =
            new java.util.concurrent.ThreadPoolExecutor(1, 1, 0, java.util.concurrent.TimeUnit.MILLISECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(1), work -> {
                        var thread = new Thread(work, "Client Side Portals native detail");
                        thread.setDaemon(true);
                        return thread;
                    }, new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());

    static void startOverworldPreview(Minecraft client, ClientLevel level, PortalOpening viewer, SnapshotRegion region,
                                      CoarseOverworldTerrain.Prepared prepared,
                                      java.util.function.BooleanSupplier stillCurrent) {
        var install = PreviewSession.startCoarseOverworld(client, level, viewer, region, prepared);
        // Coarse terrain is already available here. Rebuilding native light across
        // the capture cannot put the first world frame behind the fine mesh work.
        CompletableFuture.supplyAsync(() -> SnapshotBlockLight.rebuild(region), RELIGHT)
                .whenComplete((light, failure) -> client.execute(() -> {
                    if (failure != null) {
                        LOGGER.warn("Detached native light unavailable; retaining coarse terrain", failure);
                        return;
                    }
                    if (!stillCurrent.getAsBoolean()) return;
                    try {
                        install.accept(light);
                    } catch (RuntimeException problem) {
                        LOGGER.warn("Detached native detail unavailable; retaining coarse terrain", problem);
                    }
                }));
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
