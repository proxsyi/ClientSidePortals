package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.compat.iris.IrisHostResolve;
import com.versyi.clientsideportals.compat.iris.NativeArrivalPipelines;
import com.versyi.clientsideportals.config.PortalSettings;
import com.versyi.clientsideportals.pip.PortalGraphFeature;
import com.versyi.clientsideportals.pip.PortalPixelPolicy;
import com.versyi.clientsideportals.pip.PortalCrossingResources;
import com.versyi.clientsideportals.pip.PortalLease;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.versyi.clientsideportals.pip.PortalViewGraph;
import com.versyi.clientsideportals.render.DetachedPortalRenderer;
import com.versyi.clientsideportals.render.PortalDrawRequest;
import com.versyi.clientsideportals.render.PortalRasterWindow;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.resources.Identifier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.Objects;

/** Developer-only live pass for bounded captured regions and confirmed portal routes. */
final class PreviewSession {
    static final double MAX_DISTANCE = 20;
    // Hysteresis past the draw cutoff: looking away never releases this scene.
    private static final double RESIDENCY_DISTANCE = 26;
    private static final int MAX_NATIVE_SECTIONS = 960;
    private static final long MAX_NATIVE_BYTES = 112L * 1024 * 1024;
    private static final int NATIVE_IN_FLIGHT = 6;
    private static final int NATIVE_SPECULATIVE_IN_FLIGHT = 4;
    private static final long MOTION_MARGIN_HOLD_NS = 180_000_000L;
    private static final int NATIVE_NEAR_WARM_RADIUS = 2;
    private static final long NATIVE_UPLOAD_BUDGET_NS = 2_000_000L;
    private static final double STREAM_REPRIORITIZE_SQ = 0.18 * 0.18;
    private static final float OVERWORLD_WARM_MARGIN = 0.38f;
    private static final float OVERWORLD_MOVING_WARM_MARGIN = 0.55f;
    private static final float FIRST_WARM_MARGIN = 0.18f;
    // Vanilla Nether portal quads are at 6/16 and 10/16 of the block.
    private static final double PORTAL_FACE = 0.125;
    private static final double PORTAL_DEPTH_BIAS = 0.001;
    private static Active active;
    private static final boolean PIP_MIXED_FIXTURE = Boolean.getBoolean("clientSidePortals.testPipMixed");
    private static final boolean PIP_SHARPEN_FIXTURE = Boolean.getBoolean("clientSidePortals.testPipSharpen");
    private static final boolean LEGACY_NESTED_FIXTURE = Boolean.getBoolean("clientSidePortals.testLegacyNested")
            && net.fabricmc.loader.api.FabricLoader.getInstance().isDevelopmentEnvironment();
    private static final boolean PIP_END_ROOT_FIXTURE = Boolean.getBoolean("clientSidePortals.testPipEndRoot")
            && net.fabricmc.loader.api.FabricLoader.getInstance().isDevelopmentEnvironment();
    private static final boolean PIP_NETHER_HANDOFF_FIXTURE = Boolean.getBoolean("clientSidePortals.testPipNetherHandoff")
            && net.fabricmc.loader.api.FabricLoader.getInstance().isDevelopmentEnvironment();
    private static final boolean PIP_BRANCH_FIXTURE = Boolean.getBoolean("clientSidePortals.testPipBranches")
            || Boolean.getBoolean("clientSidePortals.testPipDiscoveryBudget")
            || PIP_END_ROOT_FIXTURE || PIP_NETHER_HANDOFF_FIXTURE;
    private static final boolean PIP_VERTICAL_FIXTURE =
            (Boolean.getBoolean("clientSidePortals.testPipVertical") || PIP_MIXED_FIXTURE || PIP_BRANCH_FIXTURE)
            && net.fabricmc.loader.api.FabricLoader.getInstance().isDevelopmentEnvironment();
    private static final class PipHost {
        private static final net.fabricmc.loader.api.FabricLoader LOADER = net.fabricmc.loader.api.FabricLoader.getInstance();
        private static final boolean IRIS = LOADER.isModLoaded("iris");
        private static final String SODIUM = LOADER.getModContainer("sodium")
                .map(container -> container.getMetadata().getVersion().getFriendlyString()).orElse(null);
    }

    static PortalGraphFeature.Mode normalPipMode(Minecraft client) {
        if (!PortalSettings.nestedPortalPreviews()) return PortalGraphFeature.Mode.OFF;
        if (LEGACY_NESTED_FIXTURE) return PortalGraphFeature.Mode.LEGACY;
        return PortalGraphFeature.select(true, client.hasSingleplayerServer(), PipHost.SODIUM, PipHost.IRIS,
                RenderSystem.getDevice().getDeviceInfo().backendName());
    }

    private static boolean normalPipRoot(Active root) {
        return !PIP_VERTICAL_FIXTURE && root.snapshotForDisplay != null && nestedHandoff == null && !root.nested;
    }

    private static boolean normalPipRoute(Minecraft client, Active root) {
        return normalPipRoot(root) && normalPipMode(client) == PortalGraphFeature.Mode.GRAPH
                && PortalGraphFeature.stockRoute(root.level.dimension().identifier().toString(),
                        root.snapshotForDisplay.destinationDimension(), root.endOpening != null);
    }

    private static boolean normalEndGraphHandoff(Minecraft client, Active root) {
        return root.endOpening != null && normalPipRoot(root)
                && PortalGraphFeature.defaultEndHandoff(normalPipMode(client), true,
                        root.level.dimension().identifier().toString(), root.snapshotForDisplay.destinationDimension());
    }

    private static final int PIP_DISCOVERY_WORK = 16;
    private static long pipDraws;
    private static long pipIndexedLinks;
    private static long pipFrameDrawCalls;
    private static long pipCompositeCalls;
    private static long pipChildUpdateTerrainReuseCalls;
    private static String pipLastDirty = "no paint yet";
    private static List<PipDepth> pipLastDraw = List.of();
    private static List<PipScreenMask> pipLastMasks = List.of();

    record PipDepth(int depth, int width, int height) {}
    static long pipDrawCount() { return pipDraws; }
    static String pipLastDirty() { return pipLastDirty; }
    static long pipIndexedLinkCount() { return pipIndexedLinks; }
    static long pipFrameDrawCallCount() { return pipFrameDrawCalls; }
    static long pipCompositeCallCount() { return pipCompositeCalls; }
    static void resetPipCompositeCallCountForGameTest() {
        if (!net.fabricmc.loader.api.FabricLoader.getInstance().isDevelopmentEnvironment())
            throw new IllegalStateException("PIP composite counter reset is only available in development");
        pipCompositeCalls = 0;
    }
    static long pipChildUpdateTerrainReuseCount() { return pipChildUpdateTerrainReuseCalls; }
    static List<PipDepth> pipLastDraw() { return pipLastDraw; }
    static List<PipScreenMask> pipLastMasks() { return pipLastMasks; }
    record PipBranchProof(int depth, String dimension, String destinationDimension, Object opening,
                          PipScreenMask mask, Matrix4f destinationClip, Vec3 destinationOrigin,
                          com.mojang.blaze3d.pipeline.RenderTarget target, long published) {}
    private static List<PipBranchProof> pipBranchProofs = List.of();
    private static String pipDiagnosticRequest;
    private static String pipDiagnosticSnapshot = "";
    static List<PipBranchProof> pipBranchProofs() { return pipBranchProofs; }
    static void requestPipDiagnosticSnapshot(String label) {
        if (!PIP_BRANCH_FIXTURE) throw new IllegalStateException("PIP diagnostic snapshots are fixture-only");
        if (label == null || label.isBlank() || label.length() > 128)
            throw new IllegalArgumentException("PIP diagnostic label must be 1–128 characters");
        pipDiagnosticSnapshot = "";
        pipDiagnosticRequest = label;
    }
    static String pipDiagnosticSnapshot() { return pipDiagnosticSnapshot; }
    private static boolean pipDiscoveryDeferred;
    private static int pipDiscoveryExamined;
    private static long pipDiscoveryDeferredCount;
    /** True when the last branch-graph build hit the per-frame discovery-unit budget before examining every visible candidate. */
    static boolean pipDiscoveryDeferred() { return pipDiscoveryDeferred; }
    /** Number of graph nodes actually examined in the last branch-graph build (bounded by the discovery-unit budget). */
    static int pipDiscoveryExamined() { return pipDiscoveryExamined; }
    /** Count of occurrences the last branch-graph build explicitly marked DEFERRED_BUDGET (render-pixel budget, not discovery). */
    static long pipDiscoveryDeferredBudgetCount() { return pipDiscoveryDeferredCount; }
    static String pipStageSummary() {
        var current = active;
        if (current == null || current.pip == null) return "active=" + (current == null ? "none" : current.viewer)
                + ", native frames=" + frames;
        return "active=" + current.viewer + ", native frames=" + frames + ", indexed=" + pipIndexedLinks
                + ", last sizes=" + pipLastDraw + ", root=" + current.pip.proof + ", stages=" + current.pip.edges.stream()
                .map(edge -> edge.scene == null ? edge.proof : edge.proof + ":resident=" + edge.scene.resident.size()
                        + ", visible=" + edge.scene.visible.size() + ", exact missing=" + edge.scene.visibleMissingSections().size()
                        + ", pending=" + edge.scene.pendingNative.size()).toList();
    }

    // One exact, already-drawn child may outlive its parent. Never an extra discovery slot.
    private static NestedHandoff nestedHandoff;
    private static PipHeldGraph heldPip;
    private static long pipHeldFrames, pipLiveFrames, pipRetainFileAttempts;
    private static PipRetainFiles.Result pipLastRetainFiles;
    static long pipRetainFileAttempts() { return pipRetainFileAttempts; }
    static PipRetainFiles.Result pipLastRetainFiles() { return pipLastRetainFiles; }
    private static long pipSharpenStaged, pipSharpenSwaps, pipSharpenOldRetired;
    private static List<PipIdentity> pipRenderedCrossingWitness = List.of();
    static List<PipIdentity> pipRenderedCrossingWitness() { return pipRenderedCrossingWitness; }
    private static int pipSharpenReadyBudget;
    private static final Set<RenderTarget> trackedPipRetirement =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    static void pipSharpenReadyBudget(int budget) { pipSharpenReadyBudget = budget; }
    static long pipSharpenStaged() { return pipSharpenStaged; }
    static long pipSharpenSwaps() { return pipSharpenSwaps; }
    static long pipSharpenOldRetired() { return pipSharpenOldRetired; }
    private static RenderTarget pipLastHeldTarget;
    static long pipHeldFrames() { return pipHeldFrames; }
    static long pipLiveFrames() { return pipLiveFrames; }
    static RenderTarget pipLastHeldTarget() { return heldPip == null ? null : pipLastHeldTarget; }
    record PipIdentity(Object scene, Object texture, List<Object> meshes) {}

    static List<PipIdentity> pipCrossingWitness() {
        if (heldPip != null) {
            try (var leased = heldPip.assets.borrow(true).orElse(null)) {
                return leased == null ? List.of() : leased.draws().stream().map(view ->
                        pipIdentity(view.scene(), view.target())).toList();
            }
        }
        var presented = active == null ? null : active.pipPresented;
        return presented == null ? List.of() : presented.resources.stream().map(view ->
                pipIdentity(view.scene().value(), view.target().value())).toList();
    }

    private static PipIdentity pipIdentity(Active scene, RenderTarget texture) {
        List<Object> mesh = scene.resident.values().stream().flatMap(value -> value.buffers.stream())
                .limit(2).map(value -> (Object) value).toList();
        return new PipIdentity(scene, texture, mesh);
    }
    private static long heldChildFrames;
    private static long liveChildFrames;
    private static long nestedSceneLoads;
    // This is an alternative to, never an additional slot alongside, active.
    // It never participates in draw/arrival/outline or visibility indicators.
    private static Active distant;
    private static long frames;
    private static long worldFrames;
    private static long endFrames;
    private static long landingFrames;
    private static long arrivalWeatherPasses;
    private static long nestedCompositeFrames;
    private static final int NESTED_MAX_SECTIONS = 128;
    private static final long NESTED_MAX_BYTES = 16L * 1024 * 1024;
    private static long dropDraws;
    private static long reusedTerrainFrames;
    private static long reusedSelectionPayloads;
    private static long candidateChecks;
    private static long sourceSideFrames;
    private static long precommitDissolveFrames;
    private static long pendingCoverageFrames;
    private static long liveCoverageGapFrames;
    private static long firstVisibleFallbackFrames;
    private static long fineOverworldFrames;

    static void register() {
        NativePreviewProps.register();
        LevelRenderEvents.END_MAIN.register(PreviewSession::draw);
        PortalTexts.register();
        LevelRenderEvents.BEFORE_BLOCK_OUTLINE.register((context, outline) -> !hidePortalOutline(outline.pos()));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            tickNestedHandoff(client);
            boolean nestedEnabled = PortalSettings.nestedPortalPreviews();
            if (heldPip != null) {
                if (!nestedEnabled) heldPip.close();
                else if (heldPip.live != null) heldPip.observe(client);
            }
            Active session = active;
            if (!nestedEnabled && session != null) session.discardNested();
            if (session != null && session.pip != null && (!nestedEnabled
                    || !PIP_VERTICAL_FIXTURE && !normalPipRoute(client, session))) {
                session.pip.closeTail(0);
                session.pip.clearBranches();
                session.pip = null;
                session.pendingNetherPip = null;
                session.pipPresented = null;
                session.terrainCache.invalidate();
            }
            if (session == null) {
                tickDistant(client);
                return;
            }
            if (client.level != session.level || !stillLit(session)
                    || session.confirmedReturn && (client.player == null
                        || !inResidencyRange(session.viewer, client.player.position()))
                    || session.ambientOcclusion != client.options.ambientOcclusion().get()
                    || session.biomeBlendRadius != client.options.biomeBlendRadius().get()
                    || session.models != null && session.models != client.getModelManager().getBlockStateModelSet()) {
                stop();
                return;
            }
            if (!refreshLeafSetting(client, session)) return;
            if (session.viewer != null && session.view != null && System.nanoTime() - session.lastVisibleNs < 160_000_000L)
                session.projectiles.tick(client, session.level, session.viewer, session.destination);
            if (session.view != null && System.nanoTime() - session.lastVisibleNs < 250_000_000L)
                session.tickProps(client);
            if (session.plan != null) {
                try {
                    session.pumpNative();
                } catch (RuntimeException failure) {
                    LoggerFactory.getLogger("client_side_portals").warn("Preview extension disabled after mesh failure", failure);
                    stop();
                }
            }
            session.pumpNested();
            if (session.pip != null) session.pip.pump();
        });
    }

    static void start(ClientLevel level, PortalOpening viewer, PortalOpening destination,
                      PreviewAnimatedSprites.Compiled compiled) {
        stop();
        var next = new Active(level, viewer, destination, null, null);
        try {
            next.append(next.anchor, compiled);
            active = next; // An empty root can still have visible terrain in adjacent sections.
        } catch (RuntimeException e) {
            next.close();
            throw e;
        }
    }

    static void startNativeNether(Minecraft client, ClientLevel level, PortalOpening viewer,
                                  SnapshotRegion region, SnapshotBlockLight light) {
        startNativeNether(client, level, viewer, region, light, false, null);
    }

    static void startConfirmedReturn(Minecraft client, ClientLevel level, PortalOpening viewer,
                                     SnapshotRegion region, SnapshotBlockLight light, AutomaticPreviews.EarlyMeshes early) {
        startNativeNether(client, level, viewer, region, light, true, early);
    }

    private static void startNativeNether(Minecraft client, ClientLevel level, PortalOpening viewer,
                                          SnapshotRegion region, SnapshotBlockLight light, boolean confirmedReturn,
                                          AutomaticPreviews.EarlyMeshes early) {
        Active previous = active;
        boolean established = previous != null && previous.level == level && viewer.equals(previous.viewer)
                && region.destination().equals(previous.destination) && previous.establishedLive;
        stop();
        var next = new Active(level, viewer, region.destination(), null, null);
        next.establishedLive = established;
        next.confirmedReturn = confirmedReturn;
        try {
            active = next;
            queueNearby(client, region, light);
            if (early != null) next.pendingNative.putAll(early.take(client));
            next.seedLikelyViews(client);
            next.pumpNative();
        } catch (RuntimeException failure) {
            stop();
            throw failure;
        }
    }

    static boolean canStartDistant() { return active == null && distant == null; }

    static boolean hasDistant(ClientLevel level, Object opening) {
        return distant != null && distant.level == level && distant.viewer.equals(opening);
    }

    // Read-only fixture diagnostic; ordinary active mesh counts do not include it.
    static int distantMeshedSectionCount() { return distant == null ? 0 : distant.resident.size(); }

    static void startDistant(Minecraft client, ClientLevel level, PortalOpening viewer,
                             SnapshotRegion region, SnapshotBlockLight light) {
        if (!canStartDistant()) return;
        var next = new Active(level, viewer, region.destination(), null, null);
        try {
            queueNearby(next, client, region, light);
            next.seedLikelyViews(client);
            next.pumpNative();
            distant = next;
        } catch (RuntimeException failure) {
            next.close();
            throw failure;
        }
    }

    // Current physical discovery and scoped cache version were verified; transfer existing ownership.
    static void promoteDistant() {
        if (active != null || distant == null) return;
        active = distant;
        distant = null;
    }

    static void stopDistant() {
        Active previous = distant;
        distant = null;
        if (previous != null) RenderSystem.queueFencedTask(previous::close);
    }

    private static void tickDistant(Minecraft client) {
        Active session = distant;
        if (session == null) return;
        if (client.level != session.level || !stillLit(session)
                || session.ambientOcclusion != client.options.ambientOcclusion().get()
                || session.biomeBlendRadius != client.options.biomeBlendRadius().get()
                || session.cutoutLeaves != client.options.cutoutLeaves().get()
                || session.models != client.getModelManager().getBlockStateModelSet()) {
            stopDistant();
            return;
        }
        try {
            session.pumpNative();
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger("client_side_portals").warn("Could not warm a remote aperture", failure);
            stopDistant();
        }
    }

    static void startEnd(Minecraft client, ClientLevel level, EndPortalPatch opening, SnapshotRegion.EndArrival arrival,
                         SnapshotBlockLight light) {
        stop();
        var next = new Active(level, null, null, opening, arrival);
        try {
            var region = arrival.region();
            active = next;
            queueNearby(client, region, light);
            if (next.plan == null) stop();
            else next.pumpNative();
        } catch (RuntimeException e) {
            if (active == next) stop();
            else next.close();
            throw e;
        }
    }

    static void queueNearby(Minecraft client, SnapshotRegion region, SnapshotBlockLight light) {
        queueNearby(active, client, region, light);
    }

    private static void queueNearby(Active session, Minecraft client, SnapshotRegion region, SnapshotBlockLight light) {
        if (session == null || !Objects.equals(session.destination, region.destination())
                || session.endArrival != null && session.endArrival.region() != region) return;
        session.configureSnapshot(client, region);
        session.snapshotLight = light;
        if (session.destination != null && !session.unequal()) {
            session.frameInnerFaces = PortalFrameCaps.innerFaces(session.destination, session.frameCaps, light);
            session.terrainCache.invalidate();
        }
        SectionPos root = session.anchor;
        // Keep candidates for the entire capture, not a nearest-N slice. Geometry is compiled
        // only when it is relevant to the aperture (or its hidden look-ahead margin).
        var candidates = region.sectionsNear(root, SnapshotRegion.MAX_SECTIONS);
        var modelManager = client.getModelManager();
        session.models = modelManager.getBlockStateModelSet();
        session.finishPlan();
        session.nativeMesher = PreviewMeshProbe.nativeMesher(client, session.level, region, light);
        session.plan = new Plan(candidates);
    }

    private static boolean refreshLeafSetting(Minecraft client, Active session) {
        boolean cutout = client.options.cutoutLeaves().get();
        if (session.cutoutLeaves == cutout) return true;
        if (session.snapshotForDisplay == null || session.snapshotLight == null) {
            stop();
            return false;
        }
        try {
            // The compiler only changes the output layer for LeavesBlock; the
            // retained snapshots, native light, and other meshes remain valid.
            session.cutoutLeaves = cutout;
            session.removeLeafMeshes();
            var region = session.snapshotForDisplay;
            var light = session.snapshotLight;
            queueNearby(client, region, light);
            return true;
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger("client_side_portals").warn("Could not refresh detached leaves graphics", failure);
            stop();
            return false;
        }
    }

    static boolean nearTextAperture(ClientLevel level, Vec3 position) {
        var current = active;
        if (current == null || current.level != level || !current.hasTerrain()) return false;
        var center = current.viewer == null ? current.endTransform.sourceCenter()
                : NetherViewTransform.center(current.viewer);
        double margin = current.viewer == null ? 4
                : Math.max(current.viewer.width(), current.viewer.height()) * 0.5 + 4;
        return position.distanceToSqr(center) < margin * margin;
    }

    static boolean hidePortalOutline(BlockPos selected) {
        Active current = active;
        return current != null && current.viewer != null && current.viewer.contains(selected) && current.hasTerrain()
                && (current.plan == null || current.lastNativeComplete)
                && current.level.getBlockState(selected).is(Blocks.NETHER_PORTAL)
                && (current.lastTraversal == null || current.lastTraversal.reveal() < 1);
    }

    static SnapshotAtmosphere renderedAtmosphere() {
        return active == null ? null : active.lastDrawnAtmosphere;
    }

    static LocalDimensionEnvironment.Reading renderedOverworld() {
        return active == null ? null : active.renderedOverworld;
    }

    static boolean inResidencyRange(PortalOpening opening, Vec3 position) {
        return NetherViewTransform.center(opening).distanceToSqr(position) <= RESIDENCY_DISTANCE * RESIDENCY_DISTANCE;
    }

    /** Identity of the currently retained instance, for first-frame and lifetime fixtures. */
    static Object confirmedInstance(ClientLevel level, PortalOpening opening) {
        var current = active;
        return current != null && current.confirmedReturn && current.level == level && opening.equals(current.viewer)
                ? current : null;
    }

    static boolean hasRenderedConfirmedReturn(SnapshotRegion region) {
        var session = active;
        return session != null && session.confirmedReturn && session.snapshotForDisplay == region
                && session.lastCompleteView != null;
    }

    static boolean keepsNearbyReturn(Minecraft client, ClientLevel level) {
        var session = active;
        return session != null && session.confirmedReturn && session.level == level && client.player != null
                && inResidencyRange(session.viewer, client.player.position()) && stillLit(session);
    }

    static boolean isActiveFor(ClientLevel level, PortalOpening portal) {
        return active != null && active.level == level && portal.equals(active.viewer)
                || adoptedHandoff(level, portal);
    }

    static boolean isPreparedFor(ClientLevel level, PortalOpening portal) {
        return active != null && active.level == level && portal.equals(active.viewer) && active.hasTerrain()
                || adoptedHandoff(level, portal);
    }

    static boolean hasWarmTurnView(ClientLevel level, PortalOpening portal) {
        Active session = active;
        if (session == null || session.level != level || !portal.equals(session.viewer)
                || session.turnView == null || session.plan == null) return false;
        for (SectionPos section : session.plan.candidates) {
            if (!session.resident.containsKey(section) && session.turnView.includes(session.anchor, section, false))
                return false;
        }
        return true;
    }

    static boolean isActiveFor(ClientLevel level, EndPortalPatch portal) {
        return active != null && active.level == level && portal.equals(active.endOpening)
                || adoptedHandoff(level, portal);
    }

    static NetherLanding predictedNetherLanding(Minecraft client) {
        Active current = active;
        return current != null && current.level == client.level && current.viewer != null && client.player != null
                ? NetherLanding.from(client.player, current.viewer, current.destination) : null;
    }

    static com.mojang.blaze3d.pipeline.RenderTarget preparedNetherFrame(Minecraft client, NetherLanding landing) {
        Active current = active;
        if (!hasArrivalSource(client, current, landing)) return null;
        return drawArrival(client, current, landing.position().add(0, client.player.getEyeHeight(), 0),
                landing.yaw(), landing.pitch(), current.lastProjection, true, null, null, null);
    }

    static com.versyi.clientsideportals.transition.SnapshotArrival retainArrival(Minecraft client,
            ClientLevel destination, NetherLanding landing) {
        Active current = active;
        if (!hasArrivalSource(client, current, landing)) return null;
        // Called only after the native packet dispatcher matched the independently observed
        // stock landing to this active cached exit. Use the actual new ClientLevel.
        return retainObservedArrival(client, landing, current,
                PIP_NETHER_HANDOFF_FIXTURE ? destination : null);
    }

    static com.versyi.clientsideportals.transition.SnapshotArrival retainEndArrival(Minecraft client,
            ClientLevel destination, BlockPos tile, NetherLanding landing) {
        Active current = active;
        if (current == null || current.level != client.level || current.endOpening == null
                || destination == null || !current.endOpening.tiles().contains(tile)
                || current.target == null || current.lastProjection == null || landing == null || client.player == null
                || !client.options.getCameraType().isFirstPerson()) return null;
        var arrival = current.endArrival;
        String target = destination.dimension().identifier().toString();
        if (!arrival.region().destinationDimension().equals(target)
                || arrival.position().distanceToSqr(landing.position()) > 1e-6) return null;
        var facing = arrival.facing(client.player.getYRot(), client.player.getXRot(),
                client.hasSingleplayerServer() && target.equals("minecraft:the_end"));
        if (Math.abs(net.minecraft.util.Mth.wrapDegrees(facing.yaw() - landing.yaw())) > 1f
                || Math.abs(facing.pitch() - landing.pitch()) > 1f) return null;
        return retainObservedArrival(client, landing, current, destination);
    }

    private static com.versyi.clientsideportals.transition.SnapshotArrival retainObservedArrival(
            Minecraft client, NetherLanding landing, Active current, ClientLevel destination) {
        // Validate coverage without submitting a GPU frame before the respawn
        // packet can install the destination. This view is never shown until the
        // committed destination actually draws its authoritative camera.
        var worldEye = landing.position().add(0, client.player.getEyeHeight(), 0);
        var view = arrivalView(current, worldEye, landing.yaw(), landing.pitch(), current.lastProjection);
        if (!current.hasLandingForeground(view.clip(), view.bounds(), view.eye(),
                client.options.getEffectiveRenderDistance(), view.plane())
                || current.select(view.clip(), view.bounds(), view.eye(),
                        client.options.getEffectiveRenderDistance(), view.plane()).isEmpty()) return null;
        current.arrivalReferences++;
        boolean qualifiedEnd = normalEndGraphHandoff(client, current);
        var graph = PortalSettings.nestedPortalPreviews() && destination != null
                && (qualifiedEnd || (current.endOpening == null ? PIP_NETHER_HANDOFF_FIXTURE : PIP_END_ROOT_FIXTURE))
                ? retainPip(client, destination, landing, current, qualifiedEnd) : null;
        var child = graph == null ? detachNestedForArrival(client, current) : null;
        return new com.versyi.clientsideportals.transition.SnapshotArrival() {
            private boolean closed;

            @Override
            public com.mojang.blaze3d.pipeline.RenderTarget draw(Minecraft minecraft, Vec3 eye, float yaw,
                                                               float pitch, Matrix4f projection,
                                                               com.versyi.clientsideportals.transition.ArrivalSkyFrame matchingSky) {
                if (!NativeScreenPlanes.available() || closed || current.models != minecraft.getModelManager().getBlockStateModelSet()
                        || current.snapshotForDisplay == null
                        || current.snapshotForDisplay.blockState(BlockPos.containing(eye)).isEmpty()) return null;
                current.target(minecraft.getWindow().getWidth(), minecraft.getWindow().getHeight());
                if (!PortalSettings.nestedPortalPreviews()) {
                    if (child != null && !child.closed) closeHandoff(child);
                    if (graph != null && !graph.closed) graph.close();
                }
                if (child != null && !child.closed) child.observeDestination(minecraft);
                if (graph != null && !graph.closed) graph.observe(minecraft);
                return drawArrival(minecraft, current, eye, yaw, pitch,
                        projection == null ? current.lastProjection : projection, false,
                        child == null || child.closed ? null : child, graph == null || graph.closed ? null : graph, matchingSky);
            }

            @Override public void warm() {
                if (!closed) {
                    current.pumpNative();
                    if (child != null && !child.closed && child.recentlyDrawn()) child.scene.pumpNative();
                }
            }

            @Override public boolean canReveal() {
                if (graph != null && !graph.closed)
                    return graph.live != null && (!graph.heldVisible || graph.liveFrame == worldFrames);
                return child == null || child.closed
                        || child.liveLevel != null && (!child.heldVisible || child.liveDrawFrame == worldFrames);
            }

            @Override public void close() {
                if (closed) return;
                closed = true;
                if (child != null) {
                    child.heldOutput = null;
                    if (!child.closed && child.liveLevel == null) closeHandoff(child);
                }
                if (graph != null) {
                    if (graph.live == null) graph.close();
                    else graph.revealed = true;
                }
                current.arrivalReferences--;
                retireIfUnused(current);
            }
        };
    }

    private static boolean hasArrivalSource(Minecraft client, Active current, NetherLanding landing) {
        return current != null && current.level == client.level && current.viewer != null && current.target != null
                && current.lastProjection != null && landing != null && client.player != null
                && client.options.getCameraType().isFirstPerson();
    }

    private record ArrivalView(Vec3 eye, Matrix4f clip, Vector4f plane, ApertureSectionCull.Bounds bounds) {}

    private static ArrivalView arrivalView(Active current, Vec3 worldEye, float yaw, float pitch, Matrix4f projection) {
        // Use the destination camera, never reproject a photograph of the portal.
        Vec3 eye = worldEye.subtract(sectionOrigin(current.anchor));
        Vec3 direction = Vec3.directionFromRotation(pitch, yaw);
        Vec3 up = Vec3.directionFromRotation(pitch - 90, yaw);
        Vec3 look = eye.add(direction);
        var clip = new Matrix4f(projection)
                .lookAt((float) eye.x, (float) eye.y, (float) eye.z, (float) look.x, (float) look.y, (float) look.z,
                        (float) up.x, (float) up.y, (float) up.z);
        var plane = new Vector4f(0, 0, 0, 1);
        return new ArrivalView(eye, clip, plane, ApertureSectionCull.fromMask(clip, List.of()));
    }

    private static com.mojang.blaze3d.pipeline.RenderTarget drawArrival(Minecraft client, Active current,
            Vec3 worldEye, float yaw, float pitch, Matrix4f projection, boolean validate, NestedHandoff child,
            PipHeldGraph graph, com.versyi.clientsideportals.transition.ArrivalSkyFrame matchingSky) {
        var view = arrivalView(current, worldEye, yaw, pitch, projection);
        var eye = view.eye();
        var clip = view.clip();
        var plane = view.plane();
        var bounds = view.bounds();
        int distance = client.options.getEffectiveRenderDistance();
        // The landing camera can see uncached sides of the opening, particularly
        // when facing back out of the Nether. Do not freeze a partially populated
        // Overworld frame; the existing transition veil remains safe without it.
        List<PreviewTarget.Layer> layers = (!validate || current.hasLandingForeground(clip, bounds, eye, distance, plane))
                ? current.select(clip, bounds, eye, distance, plane) : List.of();
        if (layers.isEmpty() && validate) return null;
        try (var nativePipelines = NativeArrivalPipelines.begin()) {
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            current.terrainCache.invalidate();
            PreviewAnimatedSprites.markActive(client, current.visibleSprites);
            long now = System.nanoTime();
            var clock = current.observeOverworld(client, eye, now);
            current.target.setLighting(clock == null ? current.lighting : clock.lighting());
            var drawAtmosphere = current.terrainAtmosphere(client, eye, clock);
            current.target.drawUploaded(client, encoder, layers, clip, plane, eye, null, drawAtmosphere, matchingSky);
            if (child != null && !child.closed && child.matchesScene(client)) {
                child.heldVisible = child.draw(client, encoder, current.target.target(), sectionOrigin(current.anchor),
                        eye, clip, new TextCameraAngles(yaw, pitch));
                if (child.heldVisible) {
                    child.heldOutput = current.target.target();
                    heldChildFrames++;
                }
            }
            current.drawProps(client, encoder, eye, clip, plane, current.propsForRender(),
                    new TextCameraAngles(yaw, pitch));
            PreviewChests.draw(client, encoder, current.target, current.chests, sectionOrigin(current.anchor),
                    eye, clip, plane, current.snapshotLight,
                    current.snapshotForDisplay.cardinalLightType() == net.minecraft.world.level.CardinalLighting.Type.NETHER,
                    drawAtmosphere);
            // The held view uses destination weather and scene depth with no aperture clip.
            // Only confirmed arrivals may use the actual destination render phase.
            // Prepared and source aperture paths keep their established clock.
            var weatherTime = !validate ? PortalWeather.matchingArrivalTime(client,
                    current.snapshotForDisplay.destinationDimension()) : null;
            if (current.drawWeather(client, encoder, drawAtmosphere, eye, clip, plane, null, now, weatherTime) > 0
                    && !validate) arrivalWeatherPasses++;
            if (!validate) UnreadySections.draw(encoder, current.target.target(), current.anchor,
                    current.visibleMissingSections(), clip, plane, null);
            try (var pinned = graph == null ? null : graph.encode(client, encoder, current.target.target(),
                    sectionOrigin(current.anchor), eye, clip, new TextCameraAngles(yaw, pitch))) {
                if (graph != null) graph.heldVisible = pinned != null;
                encoder.submit();
                if (pinned != null) {
                    pipHeldFrames++;
                    pipLastHeldTarget = current.target.target();
                }
            }
            landingFrames++;
            return current.target.target();
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger("client_side_portals").debug("Could not draw the committed portal camera", failure);
            return null;
        }
    }

    static long landingFrameCount() { return landingFrames; }
    static long arrivalWeatherPassCount() { return arrivalWeatherPasses; }
    static long dropDrawCount() { return dropDraws; }
    static long reusedTerrainFrameCount() { return reusedTerrainFrames; }
    static long reusedSelectionPayloadCount() { return reusedSelectionPayloads; }

    private static Vec3 sectionOrigin(SectionPos section) {
        return new Vec3(section.x() * 16.0, section.y() * 16.0, section.z() * 16.0);
    }

    static PreviewTarget activeTarget() {
        return active == null ? null : active.target;
    }

    static int meshedSectionCount() {
        return active == null ? 0 : active.resident.size();
    }

    static boolean isSectionResident(SectionPos section) {
        return active != null && active.resident.containsKey(section);
    }

    static long candidateCheckCount() { return candidateChecks; }
    static long sourceSideFrameCount() { return sourceSideFrames; }
    static long precommitDissolveFrameCount() { return precommitDissolveFrames; }
    static long pendingCoverageFrameCount() { return pendingCoverageFrames; }
    static long liveCoverageGapFrameCount() { return liveCoverageGapFrames; }
    static long fineOverworldFrameCount() { return fineOverworldFrames; }

    static boolean lastOverworldCompositeIncluded(SectionPos section) {
        return lastNativeCompositeIncluded(section);
    }

    static boolean lastNativeCompositeIncluded(SectionPos section) {
        return active != null && active.lastNativeSections.contains(section);
    }

    static ApertureTraversal.Sample lastTraversal() {
        return active == null ? null : active.lastTraversal;
    }

    static void stop() {
        stopDistant();
        Active previous = active;
        active = null;
        if (previous != null) {
            previous.detached = true;
            retireIfUnused(previous);
        }
    }

    private static void retireIfUnused(Active session) {
        if (session.detached && session.arrivalReferences == 0) RenderSystem.queueFencedTask(session::close);
    }

    static long firstVisibleFallbackFrames() { return firstVisibleFallbackFrames; }

    static long frameCount() {
        return frames;
    }

    private static boolean stillLit(Active session) {
        if (session.endOpening != null) {
            var opening = session.endOpening;
            return EndPortalPatch.at(session.level, opening.tiles().getFirst()).filter(opening::equals).isPresent();
        }
        PortalOpening opening = session.viewer;
        for (int dy = 0; dy < opening.height(); dy++) {
            for (int dx = 0; dx < opening.width(); dx++) {
                BlockPos pos = opening.corner().offset(opening.axis() == Direction.Axis.X ? dx : 0,
                        dy, opening.axis() == Direction.Axis.Z ? dx : 0);
                if (!session.level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return false;
                var state = session.level.getBlockState(pos);
                if (!state.is(Blocks.NETHER_PORTAL) || state.getValue(NetherPortalBlock.AXIS) != opening.axis()) return false;
            }
        }
        return true;
    }

    static long worldFrameCount() { return worldFrames; }

    private static void draw(LevelRenderContext context) {
        NetherSnapshots.noteRenderFrame();
        if (!NativeScreenPlanes.available()) return;
        worldFrames++;
        try {
            drawPrimary(context);
        } finally {
            drawAdoptedChild(context);
            if (heldPip != null && PortalSettings.nestedPortalPreviews()) drawAdoptedPip(context);
        }
    }

    private static void drawPrimary(LevelRenderContext context) {
        Active session = active;
        // A respawn or settings edit can occur before the next cleanup tick.
        var client = Minecraft.getInstance();
        if (session == null) {
            var camera = context.levelState().cameraRenderState;
            if (distant != null && distant.level == client.level && camera != null
                    && camera.initialized && !camera.isPanoramicMode)
                distant.predictTurn(client, camera.pos, camera.projectionMatrix);
            return;
        }
        if (session.level != client.level) return;
        if (session.models != null && session.models != client.getModelManager().getBlockStateModelSet()) {
            // A frame can run between atlas publication and the next client tick.
            // Never composite resident vertices with UVs from the old atlas.
            stop();
            return;
        }
        if (!refreshLeafSetting(client, session)) return;
        var camera = context.levelState().cameraRenderState;
        var host = context.gameRenderer().mainRenderTarget();
        if (camera == null || !camera.initialized || camera.isPanoramicMode || host == null || !host.hasDepth()) return;
        if (IrisHostResolve.defer(client.level, camera, host, session.endOpening != null,
                PreviewSession::drawDeferred)) return;
        drawActive(camera, host, session, client);
    }

    private static void drawActive(CameraRenderState camera, com.mojang.blaze3d.pipeline.RenderTarget host,
                                   Active session, Minecraft client) {
        if (session.endOpening != null) {
            drawEnd(camera, host, session);
            return;
        }
        Vec3 position = camera.pos;
        PortalOpening local = session.viewer;
        Vec3 center = NetherViewTransform.center(local);
        if (position.distanceToSqr(center) > MAX_DISTANCE * MAX_DISTANCE) {
            session.predictTurn(Minecraft.getInstance(), position, camera.projectionMatrix);
            return;
        }
        boolean normalZ = local.axis() == Direction.Axis.X;
        double signed = normalZ ? position.z - center.z : position.x - center.x;
        // Teleports and discontinuous camera jumps are not physical traversal.
        // A stale entry sign could otherwise hold the old film indefinitely at
        // a fixed cross-plane distance while the player strafes.
        if (session.lastNetherCamera != null && session.lastNetherCamera.distanceToSqr(position) > 1.0)
            session.traversal.reset();
        session.lastNetherCamera = position;
        var crossing = session.traversal.sample(local, position, signed);
        if (crossing.entrySide() != 0 && crossing.reveal() > 0
                && com.versyi.clientsideportals.transition.LocalPortalCommit.instantPending(Minecraft.getInstance())) {
            crossing = new ApertureTraversal.Sample(crossing.entrySide(), 0);
        }
        session.lastTraversal = crossing;
        if (crossing.entrySide() == 0 || crossing.reveal() >= 1) {
            session.predictTurn(client, position, camera.projectionMatrix);
            return;
        }
        var direction = Vec3.directionFromRotation(camera.xRot, camera.yRot);
        if (signed * crossing.entrySide() < 0) {
            double towardEntry = (normalZ ? direction.z : direction.x) * crossing.entrySide();
            if (towardEntry > 0.02) {
                // A player who turns back mid-step is still in the actual source world.
                // Keep the entry side for reversal, but do not cover that world with cached terrain.
                sourceSideFrames++;
                return;
            }
        }

        // Use a rigid rotation for differing axes, keeping distances and the aperture size intact.
        var mapping = new NetherViewTransform(local, session.destination);
        SectionPos section = SectionPos.of(session.destination.corner());
        Vec3 destinationEye = mapping.mapPoint(position);
        Vec3 origin = new Vec3(section.x() * 16.0, section.y() * 16.0, section.z() * 16.0);
        Vec3 localEye = destinationEye.subtract(origin);
        var common = HostProjection.withView(camera.projectionMatrix, camera.viewRotationMatrix);
        var clip = mapping.orientForTarget(common)
                .translate((float) -localEye.x, (float) -localEye.y, (float) -localEye.z);

        double sign = crossing.entrySide();
        Vec3 destinationPlane = NetherViewTransform.center(session.destination).subtract(origin);
        Vec3 normal = mapping.mapVector(normalZ ? new Vec3(0, 0, -sign) : new Vec3(-sign, 0, 0));
        Vector4f plane = new Vector4f((float) normal.x, 0, (float) normal.z,
                (float) (-normal.dot(destinationPlane) - (session.unequal() ? 0.15 : 0.001)));
        // Submit both native film planes at once. Switching planes by perpendicular
        // camera distance alone flickers at grazing angles: close to the plane is
        // not the same as close to every point on the opening along the view ray.
        // Keep the depth test for frame, terrain and hand occlusion.
        boolean dissolving = crossing.reveal() > 0 && signed * sign < 0;
        var faces = maskFacesForView(local, position, signed, sign, direction, common, dissolving);
        boolean continuedDissolve = dissolving && faces.size() == 3;
        var points = faces.stream().flatMap(List::stream).toList();
        double surfaceBias = maskDepth(signed, sign);
        if (camera.cullFrustum != null) {
            var p = local.corner();
            var box = new net.minecraft.world.phys.AABB(p.getX(), p.getY(), p.getZ(),
                    p.getX() + (normalZ ? local.width() : 1), p.getY() + local.height(),
                    p.getZ() + (normalZ ? 1 : local.width()));
            if (faces.size() == 2 && !camera.cullFrustum.isVisible(box)) {
                // Already-loaded cache only. While looking away, prepare the
                // direction the player would see if they turned toward this opening.
                session.predictTurn(client, position, camera.projectionMatrix);
                if (session.confirmedReturn) session.pumpNative();
                return;
            }
        }
        long start = PreviewTiming.start();
        try {
            session.turnView = null;
            if (session.nativeMesher != null)
                session.predictOpposite(Minecraft.getInstance(), position, camera.projectionMatrix, signed);
            var bounds = ApertureSectionCull.fromVisibleMask(common, points);
            if (bounds == null) return;
            var layers = session.select(clip, bounds, localEye, Minecraft.getInstance().options.getEffectiveRenderDistance(), plane);
            session.pumpNative();
            if (session.geometryChanged)
                layers = session.refreshResidentLayers();
            boolean complete = (session.hasTerrain() || !layers.isEmpty()) && session.readyToComposite();
            // A truly new/uncached route still starts with the native film. After
            // a proven view of this linked portal, movement does not switch the
            // entire aperture back to vanilla just because a section is pending.
            // The return has a stronger witness than an ordinary cache hit:
            // this is the source we just observed, bound to the confirmed exit.
            // Once the actual near frustum is present, keep it on screen even
            // if a far edge is still uploading. Use the normal per-cell masks,
            // never stale imagery, guessed geometry or an empty aperture.
            boolean preparedReturn = !complete && !session.establishedLive && session.confirmedReturn
                    && !layers.isEmpty() && session.hasLandingForeground(clip, bounds, localEye,
                    client.options.getEffectiveRenderDistance(), plane);
            if (!complete && !preparedReturn && (!session.establishedLive
                    || !continuedDissolve && !keepLiveOutsideTraversal(local, position, signed, crossing.reveal()))) {
                if (!session.establishedLive) {
                    firstVisibleFallbackFrames++;
                    if (Boolean.getBoolean("clientSidePortals.testTurnbackOnly"))
                        LoggerFactory.getLogger("client_side_portals").info(
                                "Turn-back fallback at {}, target {}; anchor={}, resident={}, layers={}, missing={}, queued={}",
                                position, local.dimension(), session.anchor, session.resident.size(), layers.size(),
                                session.visibleMissingSections(), session.pendingNative.keySet());
                }
                return;
            }
            session.target(host.width, host.height);
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            if (!complete) session.terrainCache.invalidate();
            session.terrain(Minecraft.getInstance(), encoder, layers, clip, plane, localEye, common, points,
                    mapping.mapTextCamera(camera.yRot, camera.xRot));
            if (!complete) {
                var raster = session.terrainCache.rasterWindow();
                UnreadySections.draw(encoder, session.target.target(), session.anchor, session.visibleMissingSections(),
                        clip, plane, raster);
                // Output now includes a loading mask, never let a later exact
                // pass reuse it via the stationary terrain cache.
                session.terrainCache.invalidate();
            }
            float filmOpacity = survivalFilmOpacity(client, local, position, signed, crossing.reveal());
            var film = DetachedPortalRenderer.film(client, filmOpacity, local.width(), local.height());
            DetachedPortalRenderer.compose(encoder, PortalDrawRequest.screen(
                    session.target.target(), host, common, faces, crossing.reveal(), film));
            if (session.unequal())
                PortalSeam.draw(encoder, host, common, local, position, surfaceBias + sign * 0.025,
                        crossing.reveal(), false);
            boolean decorated = PortalPixelSwirl.draw(Minecraft.getInstance(), encoder, host, common, local, position,
                    surfaceBias, sign, crossing.reveal());
            long submit = PreviewTiming.start();
            encoder.submit();
            PreviewTiming.submit(submit);
            PreviewTiming.draw(start, decorated);
            if (continuedDissolve && Math.abs(signed) > PORTAL_FACE + PORTAL_DEPTH_BIAS) precommitDissolveFrames++;
            if (session.lastProjection == null) session.lastProjection = new Matrix4f();
            // The independent arrival camera should not inherit the old world's transient view bob.
            session.lastProjection.set(camera.projectionMatrix);
            if (!complete) {
                liveCoverageGapFrames++;
                return;
            }
            if (PIP_NETHER_HANDOFF_FIXTURE && !dissolving && session.pendingNetherPip instanceof PipBranchFrame frame
                    && session.lastPipPaint.equals(frame.signature())) {
                var publication = frame.presented(client, session, session.viewer, destinationEye, false);
                if (publication != null) session.pipPresented = publication;
            }
            session.establishedLive = true;
            session.lastNativeSections = session.selectedNativeSections;
            session.lastCompleteView = session.view;
            if (session.overworldView) fineOverworldFrames++;
            frames++;
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger("client_side_portals").warn("Preview prototype disabled after render error", failure);
            stop();
        }
    }

    private static boolean drawDeferred(ClientLevel level, CameraRenderState camera,
                                        com.mojang.blaze3d.pipeline.RenderTarget host, boolean end) {
        Active session = active;
        var client = Minecraft.getInstance();
        if (session == null || (session.endOpening != null) != end || session.level != level || client.level != level
                || client.gameRenderer.mainRenderTarget() != host || !host.hasDepth()
                || session.models != client.getModelManager().getBlockStateModelSet()) return false;
        long before = frameCount();
        drawActive(camera, host, session, client);
        return frameCount() > before;
    }

    private static void drawEnd(CameraRenderState camera, com.mojang.blaze3d.pipeline.RenderTarget host, Active session) {
        var opening = session.endOpening;
        Vec3 eye = camera.pos;
        var map = session.endTransform;
        var aperture = map.aperture();
        Vec3 center = map.sourceCenter();
        if (eye.y <= center.y + 0.025 || eye.distanceToSqr(center) > MAX_DISTANCE * MAX_DISTANCE
                || camera.cullFrustum != null && !camera.cullFrustum.isVisible(session.endBounds)) return;
        var source = HostProjection.withView(camera.projectionMatrix, camera.viewRotationMatrix);
        var client = Minecraft.getInstance();
        if (client.player == null) return;
        var preview = map.preview(eye, session.endArrival, client.options.fov().get(), camera.depthFar).orElse(null);
        if (preview == null) return;
        // The authoritative crossing uses the host lens and packet-confirmed camera,
        // never this off-axis preview transform.
        if (session.lastProjection == null) session.lastProjection = new Matrix4f();
        session.lastProjection.set(camera.projectionMatrix);
        Vec3 destinationEye = preview.eye().subtract(sectionOrigin(session.anchor));
        var facing = preview.facing();
        var cameraView = preview.projectionRotation();
        var target = new Matrix4f(cameraView)
                .translate((float) -destinationEye.x, (float) -destinationEye.y, (float) -destinationEye.z);
        var quads = opening.tiles().stream().map(tile -> aperture.quad(tile, eye)).toList();
        var uv = session.endTexels;
        long start = PreviewTiming.start();
        try {
            var points = quads.stream().flatMap(List::stream).toList();
            var plane = new Vector4f(0, 0, 0, 1);
            var bounds = ApertureSectionCull.fromVisibleMask(source, points);
            if (bounds == null) return;
            var layers = session.select(target, ApertureSectionCull.Bounds.FULL, destinationEye,
                    Minecraft.getInstance().options.getEffectiveRenderDistance(), plane);
            session.pumpNative();
            if (session.geometryChanged) layers = session.refreshResidentLayers();
            boolean complete = session.readyToComposite();
            // Do not expose the detached sky through terrain we already know is
            // present. A cold view waits for exact coverage; an established view
            // masks only missing sections while their full-detail meshes arrive.
            if (!session.establishedLive && (!complete || layers.isEmpty())) return;
            session.target(aperture.width(host.width, host.height), aperture.height(host.width, host.height));
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            if (!complete) session.terrainCache.invalidate();
            PipRenderFrame endGraph = null;
            boolean qualifiedEnd = normalEndGraphHandoff(client, session);
            if (PortalSettings.nestedPortalPreviews() && (PIP_END_ROOT_FIXTURE || normalPipRoute(client, session))
                    && complete && session.snapshotForDisplay != null) {
                if (session.pip == null) session.pip = new PipChain(qualifiedEnd);
                endGraph = session.pip.prepareEnd(client, session, target, plane, destinationEye, source,
                        quads, eye, aperture, facing, host.width, host.height, System.nanoTime());
            }
            session.terrain(client, encoder, layers, target, plane, destinationEye, cameraView, List.of(), facing, endGraph);
            if (!complete) {
                UnreadySections.draw(encoder, session.target.target(), session.anchor,
                        session.visibleMissingSections(), target, plane, session.terrainCache.rasterWindow());
                session.terrainCache.invalidate();
            }
            DetachedPortalRenderer.compose(encoder, PortalDrawRequest.stable(session.target.target(), host,
                    source, quads, uv));
            long submit = PreviewTiming.start();
            encoder.submit();
            PreviewTiming.submit(submit);
            if (qualifiedEnd || PIP_END_ROOT_FIXTURE) {
                var publication = endGraph instanceof PipBranchFrame frame
                        && session.lastPipPaint.equals(frame.signature())
                        ? frame.presented(client, session, session.endOpening, preview.eye(), qualifiedEnd) : null;
                // For the ordinary route a newer successful source draw with no child
                // must not leave an older, no-longer-presented subtree available to retain.
                if (qualifiedEnd || publication != null) session.pipPresented = publication;
            }
            if (complete) {
                session.establishedLive = true;
                session.lastNativeSections = session.selectedNativeSections;
                session.lastCompleteView = session.view;
            }
            frames++;
            endFrames++;
            PreviewTiming.draw(start, false);
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger("client_side_portals").warn("End preview disabled after render error", failure);
            stop();
        }
    }

    static int remainingEndCoverage() {
        var session = active;
        return session == null || session.endOpening == null ? -1 : session.visibleMissingSections().size();
    }

    static long nestedCompositeFrameCount() { return nestedCompositeFrames; }

    static long endFrameCount() {
        return endFrames;
    }

    private static float survivalFilmOpacity(Minecraft client, PortalOpening opening, Vec3 eye,
                                             double signed, float reveal) {
        return client.player == null ? 0 : survivalFilmOpacity(
                !client.player.isCreative() && !client.player.isSpectator(), withinOpening(opening, eye), signed, reveal);
    }

    static float survivalFilmOpacity(boolean survival, boolean within, double signed, float reveal) {
        // Use the faint in-world cue when lining up with a portal. Walking past
        // the portal finishes the dissolve without any new full-screen effect.
        if (!survival || !within || reveal > 0 || !Double.isFinite(signed)) return 0;
        double near = Math.clamp((1.0 - Math.abs(signed)) / 0.8, 0.0, 1.0);
        return (float) (0.14 * near * near * (3 - 2 * near));
    }

    static boolean withinOpening(PortalOpening opening, Vec3 eye) {
        var corner = opening.corner();
        double across = opening.axis() == Direction.Axis.X ? eye.x - corner.getX() : eye.z - corner.getZ();
        double height = eye.y - corner.getY();
        return across >= 0 && across <= opening.width() && height >= 0 && height <= opening.height();
    }

    static boolean keepLiveOutsideTraversal(PortalOpening opening, Vec3 eye, double signed, float reveal) {
        // A camera circling the pillar can cross the portal plane without
        // entering the film volume. Keep that exterior view live.
        return reveal == 0 && (Math.abs(signed) > PORTAL_FACE + PORTAL_DEPTH_BIAS || !withinOpening(opening, eye));
    }

    static List<List<Vector3fc>> maskFaces(PortalOpening opening, Vec3 eye, double signed, double entrySide) {
        // The two planes need separate biases when the camera is between them.
        // Biasing both from the slab center puts one behind its original film.
        return List.of(mask(opening, eye, towardCamera(-PORTAL_FACE, signed, entrySide)),
                mask(opening, eye, towardCamera(PORTAL_FACE, signed, entrySide)));
    }

    private static double towardCamera(double plane, double signed, double entrySide) {
        double distance = signed - plane;
        double bias = Math.min(PORTAL_DEPTH_BIAS, Math.abs(distance) * 0.5);
        return plane + Math.copySign(bias, distance == 0 ? entrySide : distance);
    }

    static List<List<Vector3fc>> maskFacesForView(PortalOpening opening, Vec3 eye, double signed, double entrySide,
                                                  Vec3 direction, org.joml.Matrix4fc clip) {
        return maskFacesForView(opening, eye, signed, entrySide, direction, clip, false);
    }

    static List<List<Vector3fc>> maskFacesForView(PortalOpening opening, Vec3 eye, double signed, double entrySide,
                                                  Vec3 direction, org.joml.Matrix4fc clip, boolean dissolving) {
        var physical = maskFaces(opening, eye, signed, entrySide);
        boolean normalZ = opening.axis() == Direction.Axis.X;
        double departure = -entrySide;
        boolean withinSlab = Math.abs(signed) <= PORTAL_FACE + PORTAL_DEPTH_BIAS;
        if ((!withinSlab && !dissolving) || !withinOpening(opening, eye)
                || (normalZ ? direction.z : direction.x) * departure <= 0.3) return physical;

        // During physical precommit travel both world-space faces are behind
        // the near plane. Move the SAME aperture footprint just in front of the
        // camera while the pixel dissolve plays, sampling today's mapped pose.
        // Looking back or walking elsewhere keeps only the physical faces.
        var projected = new Vector4f();
        for (var face : physical) {
            for (var corner : face) {
                projected.set(corner, 1).mul(clip);
                if (!projected.isFinite() || (projected.w > 0.0001f && projected.z <= projected.w)) return physical;
            }
        }
        var eyeClip = new Vector4f(0, 0, 0, 1).mul(clip);
        var normalClip = new Vector4f(normalZ ? 0 : (float) departure, 0,
                normalZ ? (float) departure : 0, 0).mul(clip);
        float slope = normalClip.w - normalClip.z;
        if (!eyeClip.isFinite() || !normalClip.isFinite() || slope <= 0.001f) return physical;
        float offset = Math.max(0.015f, (eyeClip.z - eyeClip.w + 0.008f) / slope);
        if (!Float.isFinite(offset) || offset > 0.25f) return physical;
        return List.of(physical.get(0), physical.get(1), mask(opening, eye, signed + departure * offset));
    }

    static double maskDepth(double signed, double entrySide) {
        double towardEntry = signed * entrySide;
        // Avoid projecting a face behind the near plane from inside the vanilla portal slab.
        // Once the player is on its departure side, traversal/dissolve owns the reveal.
        if (towardEntry > PORTAL_FACE + 0.05) return (PORTAL_FACE + PORTAL_DEPTH_BIAS) * entrySide;
        if (towardEntry > -PORTAL_FACE + 0.05) return (-PORTAL_FACE + PORTAL_DEPTH_BIAS) * entrySide;
        return Math.min(PORTAL_FACE, Math.abs(signed) * 0.45) * entrySide;
    }

    static List<Vector3fc> mask(PortalOpening portal, Vec3 eye, double normalBias) {
        boolean z = portal.axis() == Direction.Axis.X;
        var p = portal.corner();
        double x = p.getX() + (z ? 0 : 0.5 + normalBias) - eye.x;
        double y = p.getY() - eye.y;
        double depth = p.getZ() + (z ? 0.5 + normalBias : 0) - eye.z;
        double widthX = z ? portal.width() : 0;
        double widthZ = z ? 0 : portal.width();
        return List.of(vector(x, y, depth), vector(x + widthX, y, depth + widthZ),
                vector(x + widthX, y + portal.height(), depth + widthZ), vector(x, y + portal.height(), depth));
    }

    private static Vector3f vector(double x, double y, double z) {
        return new Vector3f((float) x, (float) y, (float) z);
    }

    private record Plan(List<SectionPos> candidates) {}

    private record Selection(Matrix4f clip, ApertureSectionCull.Bounds bounds, int chunkX, int chunkZ, int distance,
                             Vector4f exit, ApertureSectionCull.Planes visiblePlanes,
                             ApertureSectionCull.Planes firstWarmPlanes, ApertureSectionCull.Planes warmPlanes) {
        boolean sameView(Matrix4f otherClip, ApertureSectionCull.Bounds otherBounds, int x, int z, int radius,
                         Vector4f otherExit) {
            return chunkX == x && chunkZ == z && distance == radius && bounds.equals(otherBounds)
                    && exit.equals(otherExit) && clip.equals(otherClip);
        }

        boolean includes(SectionPos anchor, SectionPos section, boolean allowLookAhead) {
            return includes(anchor, section, allowLookAhead ? warmPlanes : visiblePlanes);
        }

        boolean includesFirstWarm(SectionPos anchor, SectionPos section) {
            return includes(anchor, section, firstWarmPlanes);
        }

        private boolean includes(SectionPos anchor, SectionPos section, ApertureSectionCull.Planes planes) {
            if (!ChunkTrackingView.isInViewDistance(chunkX, chunkZ, distance, section.x(), section.z())) return false;
            float x = (section.x() - anchor.x()) * 16f;
            float y = (section.y() - anchor.y()) * 16f;
            float z = (section.z() - anchor.z()) * 16f;
            return planes.intersects(x, y, z);
        }
    }

    private record Resident(List<GpuBuffer> buffers, List<PreviewTarget.Layer> layers, Set<Identifier> sprites, long bytes) {
        void close() {
            buffers.forEach(GpuBuffer::close);
        }
    }

    private record PipRevision(SnapshotRegion region, Object models, boolean ambient, int biomeBlend, boolean leaves) {}
    private record PipLanding(String dimension, Vec3 position, Object child) {}
    private record PipPresented(PortalCacheScope scope, Object source, Vec3 eye, PipRevision revision, long age,
            PipBorrow root, List<PortalCrossingResources.Presented<PipEdge, Active, RenderTarget>> resources,
            List<PipSharpenNode> topology, List<PipRetainFiles.Route> routes) {}

    private record PipSharpenNode(PipEdge key, NestedPortalView.Geometry geometry,
                                  List<PreviewTarget.Layer> layers, List<PipBorrow> children) {}

    private static final class PipSharpener {
        final int width, height;
        final java.util.Map<PipEdge, PortalPixelPolicy.Target> size;
        final java.util.Map<PipEdge, PortalCrossingResources.Resource<RenderTarget>> ready = new java.util.LinkedHashMap<>();

        PipSharpener(int width, int height, java.util.Map<PipEdge, PortalPixelPolicy.Target> size) {
            this.width = width;
            this.height = height;
            this.size = java.util.Map.copyOf(size);
        }
    }

    private static final class PipHeldGraph implements AutoCloseable {
        final PortalLease.Identity<PortalCacheScope, Object, PipRevision> identity;
        final PortalCrossingResources<PortalCacheScope, Object, PipRevision, PipEdge, Active, RenderTarget> assets;
        final CachedPortalRoute.PreparedNested first;
        final PipEdge firstEdge;
        final NestedPortalView.Geometry publishedGeometry;
        final Vec3 publishedEye;
        final ClientLevel expectedLevel;
        final boolean qualifiedEnd;
        final List<PipSharpenNode> topology;
        final java.util.Map<PipEdge, PortalCrossingResources.Resource<RenderTarget>> textures = new java.util.LinkedHashMap<>();
        long publication;
        PipSharpener sharpener;
        ClientLevel live;
        boolean revealed;
        boolean closed;
        boolean heldVisible;
        long liveFrame = -1;

        PipHeldGraph(PortalLease.Identity<PortalCacheScope, Object, PipRevision> identity,
                PortalCrossingResources<PortalCacheScope, Object, PipRevision, PipEdge, Active, RenderTarget> assets,
                CachedPortalRoute.PreparedNested first, PipEdge firstEdge, NestedPortalView.Geometry publishedGeometry,
                Vec3 publishedEye, ClientLevel expectedLevel, PipPresented submitted, boolean qualifiedEnd) {
            this.identity = identity;
            this.assets = assets;
            this.first = first;
            this.firstEdge = firstEdge;
            this.publishedGeometry = publishedGeometry;
            this.publishedEye = publishedEye;
            this.expectedLevel = expectedLevel;
            this.qualifiedEnd = qualifiedEnd;
            this.topology = submitted.topology;
            this.publication = submitted.age;
            for (var resource : submitted.resources) textures.put(resource.view(), resource.target());
        }

        boolean current(Minecraft client) {
            var rev = identity.revision();
            return !closed && (!qualifiedEnd || normalPipMode(client) == PortalGraphFeature.Mode.GRAPH)
                    && identity.worldScope().equals(PortalCacheScope.current(client))
                    && rev.models == client.getModelManager().getBlockStateModelSet()
                    && rev.ambient == client.options.ambientOcclusion().get()
                    && rev.biomeBlend == client.options.biomeBlendRadius().get()
                    && rev.leaves == client.options.cutoutLeaves().get();
        }

        void observe(Minecraft client) {
            if (!current(client) || client.level != expectedLevel) { close(); return; }
            var check = first.live(client.level);
            if (check == CachedPortalRoute.PreparedNested.Live.DIFFERENT
                    || live != null && check != CachedPortalRoute.PreparedNested.Live.EXACT
                    || live != null && (client.player == null
                    || client.player.getEyePosition().distanceToSqr(first.center()) > MAX_DISTANCE * MAX_DISTANCE)) {
                close();
            } else if (check == CachedPortalRoute.PreparedNested.Live.EXACT
                    && live == null && assets.adoptLive(identity, true, true)) {
                live = client.level;
            }
        }

        PortalCrossingResources.Frame<PipEdge, Active, RenderTarget> encode(Minecraft client,
                com.mojang.renderpearl.api.commands.CommandEncoder encoder, RenderTarget output, Vec3 origin,
                Vec3 eye, Matrix4f clip, TextCameraAngles angles) {
            if (!current(client) || client.level != expectedLevel) return null;
            var frame = assets.borrow(true).orElse(null);
            if (frame == null) return null;
            try {
                for (var entry : frame.draws()) {
                    if (entry.view() != firstEdge) continue;
                    var geometry = NestedPortalView.geometry(first, origin, entry.scene().anchor, eye, clip,
                            new Vector4f(0, 0, 0, 1), ApertureSectionCull.Bounds.FULL, angles,
                            client.options.fov().get(), client.options.getEffectiveRenderDistance() * 64f);
                    if (geometry == null) break;
                    var texels = geometry.aperture() == null
                            ? publishedScreenTexels(geometry, publishedGeometry.source(), origin.add(eye).subtract(publishedEye))
                            : geometry.apertureUvs();
                    if (texels.isEmpty()) break;
                    DetachedPortalRenderer.compose(encoder, PortalDrawRequest.stable(
                            entry.target(), output, geometry.source(), geometry.quads(), texels));
                    return frame; // caller closes only after submitting the encoded borrow
                }
                frame.close();
                return null;
            } catch (RuntimeException failure) {
                frame.close();
                throw failure;
            }
        }

        private void sharpen(Minecraft client, RenderTarget host) {
            if (!PIP_SHARPEN_FIXTURE || !revealed || closed || live != client.level || !current(client)) return;
            if (sharpener == null) {
                int role = Math.max(host.width, host.height);
                var requested = new java.util.LinkedHashMap<PipEdge, PortalPixelPolicy.Target>();
                for (var node : topology) {
                    var old = textures.get(node.key).value();
                    int longest = Math.max(old.width, old.height);
                    if (role < longest * 1.15) continue; // no allocation for a mere aspect or tiny density change
                    double density = role / (double) longest;
                    requested.put(node.key, new PortalPixelPolicy.Target(Math.max(1, (int) Math.round(old.width * density)),
                            Math.max(1, (int) Math.round(old.height * density))));
                }
                if (requested.isEmpty()) return;
                // All admitted nodes preserve aspect. For this branch the first
                // child and grandchild gain a native host density together.
                long pixels = requested.values().stream().mapToLong(PortalPixelPolicy.Target::pixels).sum();
                if (pixels > 4L * host.width * host.height) return;
                sharpener = new PipSharpener(host.width, host.height, requested);
            }
            var build = sharpener;
            if (buildHostChanged(build, host)) { clearStaging(); return; }
            if (build.ready.size() >= pipSharpenReadyBudget) return;
            var candidate = topology.stream().filter(node -> build.size.containsKey(node.key)
                    && !build.ready.containsKey(node.key)).findFirst().orElse(null);
            if (candidate == null) return;
            try (var pins = assets.borrow(true).orElse(null)) {
                if (pins == null) { clearStaging(); return; }
                var borrowed = pins.draws().stream().filter(draw -> draw.view() == candidate.key).findFirst().orElse(null);
                if (borrowed == null) { clearStaging(); return; }
                var scene = borrowed.scene();
                var size = build.size.get(candidate.key);
                var offscreen = new PreviewTarget(size.width(), size.height(), scene.lighting);
                var owner = new PortalCrossingResources.Resource<RenderTarget>(offscreen.target(), RenderSystem::queueFencedTask, () -> {
                    if (trackedPipRetirement.remove(offscreen.target())) pipSharpenOldRetired++;
                    offscreen.close();
                });
                try {
                    var encoder = RenderSystem.getDevice().createCommandEncoder();
                    var previous = scene.target;
                    scene.target = offscreen;
                    scene.terrainCache.invalidate();
                    try {
                        var geometry = candidate.geometry;
                        boolean stable = geometry.aperture() != null;
                        scene.terrain(client, encoder, candidate.layers, geometry.target(), geometry.exit(), geometry.eye(),
                                stable ? geometry.target() : geometry.source(), stable ? List.of() : geometry.points(), geometry.textCamera());
                        for (var child : candidate.children) {
                            var view = build.ready.getOrDefault(child.source, textures.get(child.source));
                            if (view == null || build.size.containsKey(child.source) && !build.ready.containsKey(child.source))
                                throw new IllegalStateException("A related replacement was not submitted child-first");
                            child.draw(encoder, offscreen.target(), view.value());
                        }
                        encoder.submit();
                    } finally {
                        scene.target = previous;
                        scene.terrainCache.invalidate();
                    }
                    build.ready.put(candidate.key, owner);
                    pipSharpenStaged++;
                } catch (RuntimeException failed) {
                    owner.retire();
                    clearStaging();
                    return; // previous held texture remains the only publication
                }
                if (build.size.size() == build.ready.size()) {
                    long next = Math.max(publication + 1, worldFrames);
                    if (assets.sharpen(identity, next, build.ready)) {
                        publication = next;
                        for (var replacement : build.ready.entrySet()) {
                            var old = textures.put(replacement.getKey(), replacement.getValue());
                            trackedPipRetirement.add(old.value());
                            old.retire();
                        }
                        pipSharpenSwaps++;
                    }
                    clearStaging();
                }
            }
        }

        private static boolean buildHostChanged(PipSharpener build, RenderTarget host) {
            return build.width != host.width || build.height != host.height;
        }

        private void clearStaging() {
            if (sharpener == null) return;
            sharpener.ready.values().forEach(PortalCrossingResources.Resource::retire);
            sharpener = null;
        }

        private static List<List<org.joml.Vector2fc>> publishedScreenTexels(NestedPortalView.Geometry now,
                Matrix4f published, Vec3 delta) {
            // The held target has the End aperture's native aspect, not the
            // wider live host's screen UVs. Sample its actual submitted camera.
            var result = new ArrayList<List<org.joml.Vector2fc>>();
            for (var quad : now.quads()) {
                var texels = new ArrayList<org.joml.Vector2fc>();
                for (var p : quad) {
                    var clip = new Vector4f((float) (p.x() + delta.x), (float) (p.y() + delta.y),
                            (float) (p.z() + delta.z), 1).mul(published);
                    if (!clip.isFinite() || clip.w <= 1e-4f) return List.of();
                    texels.add(new org.joml.Vector2f(Math.clamp(.5f + .5f * clip.x / clip.w, 0, 1),
                            Math.clamp(.5f + .5f * clip.y / clip.w, 0, 1)));
                }
                result.add(List.copyOf(texels));
            }
            return List.copyOf(result);
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            if (heldPip == this) {
                heldPip = null;
                pipLastHeldTarget = null;
                pipRenderedCrossingWitness = List.of();
            }
            clearStaging();
            assets.close();
        }
    }

    private static PipRevision pipRevision(Active root) {
        return new PipRevision(root.snapshotForDisplay, root.models, root.ambientOcclusion,
                root.biomeBlendRadius, root.cutoutLeaves);
    }

    private static PipHeldGraph retainPip(Minecraft client, ClientLevel destination, NetherLanding landing,
                                          Active root, boolean qualifiedEnd) {
        var submitted = root.pipPresented;
        var source = root.endOpening == null ? root.viewer : root.endOpening;
        String dimension = destination.dimension().identifier().toString();
        if (submitted == null || !submitted.source.equals(source) || root.snapshotForDisplay == null
                || !dimension.equals(root.snapshotForDisplay.destinationDimension())
                || !submitted.scope.equals(PortalCacheScope.current(client)) || !submitted.revision.equals(pipRevision(root))
                || submitted.root.source.prepared == null) return null;
        var edge = submitted.root.source;
        var first = edge.prepared;
        var opening = first.nether() == null ? first.end() : first.nether();
        var identity = new PortalLease.Identity<PortalCacheScope, Object, PipRevision>(submitted.scope, submitted.source,
                new PipLanding(dimension, landing.position(), opening), submitted.revision);
        // A valid first-child block pattern is not evidence that the submitted
        // grandchild still belongs to the saved route. Validate all source
        // generations once, before acquiring any scene or target pins.
        pipRetainFileAttempts++;
        var exact = PipRetainFiles.current(submitted.scope, submitted.routes);
        pipLastRetainFiles = exact;
        if (!exact.accepted()) {
            root.pipPresented = null;
            return null;
        }
        var pinned = PortalCrossingResources.retainPresented(identity, identity, submitted.resources, submitted.age, true).orElse(null);
        if (pinned == null) return null;
        if (heldPip != null) heldPip.close();
        heldPip = new PipHeldGraph(identity, pinned, first, edge, submitted.root.aperture,
                submitted.eye, destination, submitted, qualifiedEnd);
        return heldPip;
    }

    private static void drawAdoptedPip(LevelRenderContext context) {
        var hold = heldPip;
        var client = Minecraft.getInstance();
        if (hold == null || hold.live != client.level || !hold.current(client)
                || hold.first.live(client.level) != CachedPortalRoute.PreparedNested.Live.EXACT) return;
        var camera = context.levelState().cameraRenderState;
        var output = context.gameRenderer().mainRenderTarget();
        if (camera == null || !camera.initialized || !camera.isFirstPerson || camera.isPanoramicMode
                || output == null || !output.hasDepth()) return;
        var origin = sectionOrigin(SectionPos.of(BlockPos.containing(hold.first.center())));
        var eye = camera.pos.subtract(origin);
        var clip = HostProjection.withView(camera.projectionMatrix, camera.viewRotationMatrix)
                .translate((float) -eye.x, (float) -eye.y, (float) -eye.z);
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        try (var frame = hold.encode(client, encoder, output, origin, eye, clip,
                new TextCameraAngles(camera.yRot, camera.xRot))) {
            if (frame != null) {
                encoder.submit();
                hold.liveFrame = worldFrames;
                pipLiveFrames++;
                if (PIP_SHARPEN_FIXTURE) pipRenderedCrossingWitness = frame.draws().stream()
                        .map(view -> pipIdentity(view.scene(), view.target())).toList();
            }
        } catch (RuntimeException failure) {
            hold.close();
            return;
        }
        if (hold.liveFrame == worldFrames) hold.sharpen(client, output);
    }

    private static boolean adoptedHandoff(ClientLevel level, Object opening) {
        var graph = heldPip;
        if (graph != null && graph.live == level && !graph.closed
                && (opening.equals(graph.first.nether()) || opening.equals(graph.first.end()))) return true;
        var carried = nestedHandoff;
        return carried != null && carried.liveLevel == level && !carried.closed
                && (opening.equals(carried.prepared.nether()) || opening.equals(carried.prepared.end()));
    }

    private static NestedHandoff detachNestedForArrival(Minecraft client, Active parent) {
        var scope = PortalCacheScope.current(client);
        var scene = parent.nestedChild;
        if (!com.versyi.clientsideportals.config.PortalSettings.nestedPortalPreviews() || scope == null
                || scene == null || parent.nestedPrepared == null || scene.target == null || !scene.hasTerrain()
                || scene.models != client.getModelManager().getBlockStateModelSet()
                || scene.cutoutLeaves != client.options.cutoutLeaves().get() || parent.nestedView == null
                || !parent.nestedView.currentScope(scope)) return null;
        if (nestedHandoff != null) closeHandoff(nestedHandoff);
        var lease = new NestedHandoff(scene, parent.nestedPrepared, scope);
        // The parent may retire immediately following respawn. Transfer, do not close/reload.
        parent.nestedChild = null;
        parent.nestedPrepared = null;
        nestedHandoff = lease;
        return lease;
    }

    private static void tickNestedHandoff(Minecraft client) {
        var lease = nestedHandoff;
        if (lease == null) return;
        if (!PortalSettings.nestedPortalPreviews() || client.level == null || !lease.matchesScene(client)
                || lease.liveLevel != null && !lease.matchesLive(client)) {
            closeHandoff(lease);
        } else if (lease.liveLevel != null && lease.recentlyDrawn()) {
            try { lease.scene.pumpNative(); }
            catch (RuntimeException unavailable) { closeHandoff(lease); }
        }
    }

    private static void drawAdoptedChild(LevelRenderContext context) {
        var client = Minecraft.getInstance();
        var lease = nestedHandoff;
        if (!PortalSettings.nestedPortalPreviews() || lease == null || lease.liveLevel != client.level || !lease.matchesScene(client)
                || !lease.matchesLive(client)) return;
        var camera = context.levelState().cameraRenderState;
        var host = context.gameRenderer().mainRenderTarget();
        if (camera == null || !camera.initialized || !camera.isFirstPerson || camera.isPanoramicMode
                || host == null || !host.hasDepth()) return;
        var origin = sectionOrigin(SectionPos.of(BlockPos.containing(lease.prepared.center())));
        var eye = camera.pos.subtract(origin);
        var clip = HostProjection.withView(camera.projectionMatrix, camera.viewRotationMatrix)
                .translate((float) -eye.x, (float) -eye.y, (float) -eye.z);
        try {
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            if (lease.draw(client, encoder, host, origin, eye, clip, new TextCameraAngles(camera.yRot, camera.xRot))) {
                encoder.submit();
                lease.liveDrawFrame = worldFrames;
                liveChildFrames++;
            }
        } catch (RuntimeException unavailable) {
            closeHandoff(lease);
        }
    }

    private static void closeHandoff(NestedHandoff lease) {
        if (lease.closed) return;
        lease.closed = true;
        lease.fileCurrent.cancel(false);
        if (nestedHandoff == lease) nestedHandoff = null;
        RenderSystem.queueFencedTask(lease.scene::close);
    }

    static Object nestedSceneIdentity() {
        return nestedHandoff != null ? nestedHandoff.scene : active == null ? null : active.nestedChild;
    }
    static Object nestedTargetIdentity() {
        var scene = nestedHandoff != null ? nestedHandoff.scene : active == null ? null : active.nestedChild;
        return scene == null ? null : scene.target;
    }
    static Object nestedMeshIdentity(SectionPos section) {
        var scene = nestedHandoff != null ? nestedHandoff.scene : active == null ? null : active.nestedChild;
        return scene == null ? null : scene.resident.get(section);
    }
    static com.mojang.blaze3d.pipeline.RenderTarget heldChildOutput() {
        return nestedHandoff == null ? null : nestedHandoff.heldOutput;
    }
    static long nestedSceneLoadCount() { return nestedSceneLoads; }
    static long heldChildFrameCount() { return heldChildFrames; }
    static long liveChildFrameCount() { return liveChildFrames; }

    private static final class NestedHandoff {
        final Active scene;
        final CachedPortalRoute.PreparedNested prepared;
        final PortalCacheScope scope;
        final java.util.concurrent.CompletableFuture<Boolean> fileCurrent;
        ClientLevel liveLevel;
        boolean closed;
        long lastDraw;
        long liveDrawFrame;
        boolean heldVisible;
        com.mojang.blaze3d.pipeline.RenderTarget heldOutput;

        NestedHandoff(Active scene, CachedPortalRoute.PreparedNested prepared, PortalCacheScope scope) {
            this.scene = scene;
            this.prepared = prepared;
            this.scope = scope;
            fileCurrent = NestedPortalView.verifyHandoff(prepared);
        }

        boolean matchesScene(Minecraft client) {
            return !closed && scope.equals(PortalCacheScope.current(client))
                    && com.versyi.clientsideportals.config.PortalSettings.nestedPortalPreviews()
                    && scene.models == client.getModelManager().getBlockStateModelSet()
                    && scene.ambientOcclusion == client.options.ambientOcclusion().get()
                    && scene.biomeBlendRadius == client.options.biomeBlendRadius().get()
                    && scene.cutoutLeaves == client.options.cutoutLeaves().get();
        }

        boolean matchesLive(Minecraft client) {
            return liveLevel == client.level && client.player != null
                    && prepared.center().distanceToSqr(client.player.position()) <= RESIDENCY_DISTANCE * RESIDENCY_DISTANCE
                    && prepared.live(liveLevel) == CachedPortalRoute.PreparedNested.Live.EXACT;
        }

        void observeDestination(Minecraft client) {
            // Called only after the original server landing packet authenticated the held scene.
            if (!matchesScene(client) || !prepared.viewerDimension().equals(client.level.dimension().identifier().toString())
                    || fileCurrent.isDone() && !fileCurrent.getNow(false)) {
                closeHandoff(this);
                return;
            }
            if (liveLevel != null || !fileCurrent.getNow(false)) return;
            var proof = prepared.live(client.level);
            if (proof == CachedPortalRoute.PreparedNested.Live.DIFFERENT) {
                closeHandoff(this);
                return;
            }
            if (proof != CachedPortalRoute.PreparedNested.Live.EXACT) return;
            liveLevel = client.level;
            scene.level = liveLevel;
            // Only later/new sections should read the new client metadata. Already uploaded
            // meshes, in-flight immutable inputs and the target remain the same objects.
            scene.nativeMesher = PreviewMeshProbe.nativeMesher(client, liveLevel, prepared.region(), prepared.light());
        }

        boolean recentlyDrawn() { return System.nanoTime() - lastDraw < 200_000_000L; }

        boolean draw(Minecraft client, com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                     com.mojang.blaze3d.pipeline.RenderTarget output, Vec3 origin, Vec3 eye, Matrix4f clip,
                     TextCameraAngles angles) {
            var geometry = NestedPortalView.geometry(prepared, origin, scene.anchor, eye, clip,
                    new Vector4f(0, 0, 0, 1), ApertureSectionCull.Bounds.FULL, angles, client.options.fov().get(),
                    client.options.getEffectiveRenderDistance() * 64f);
            if (geometry == null || scene.plan == null) return false;
            lastDraw = System.nanoTime();
            var layers = scene.select(geometry.target(), geometry.bounds(), geometry.eye(),
                    client.options.getEffectiveRenderDistance(), geometry.exit());
            if (layers.isEmpty()) return false;
            // On motion outside the originally visible frustum, keep drawing the resident
            // sections while newly relevant sections stream, rather than restoring vanilla film.
            new Active.NestedDraw(scene, geometry, layers).draw(client, encoder, output);
            return true;
        }
    }

    private record PipWork(Object binding, Matrix4f projection, Vector4f plane, Vec3 eye, TextCameraAngles angles,
                           PipScreenMask screen, PipProjectiveWindow window) {}

    private record PipParent(Active scene, Matrix4f clip, Vector4f exit, Vec3 eye,
                             ApertureSectionCull.Bounds bounds, TextCameraAngles angles, PipScreenMask inherited,
                             PipProjectiveWindow window, PortalPixelPolicy.Framebuffer logicalViewport) {}

    private record PipView(PipEdge edge, NestedPortalView.Geometry geometry, PipScreenMask clip,
                           List<PreviewTarget.Layer> layers, PipProjectiveWindow window,
                           PortalPixelPolicy.Framebuffer logicalViewport) {}

    private static String pipDiagnosticIdentity(PipView view) {
        if (view == null) return "missing";
        var prepared = view.edge.prepared;
        Object opening = prepared == null ? "unprepared" : prepared.nether() == null ? prepared.end() : prepared.nether();
        return "parent:" + view.edge.scene.viewer + ";opening:" + opening;
    }

    private static final class PipAdmissionTrace {
        private static final int MAX_CHARS = 32_768;
        private final StringBuilder text = new StringBuilder();
        private boolean truncated;

        PipAdmissionTrace(String label) { add("PIPTRACE " + label); }

        void add(String line) {
            if (text.length() + line.length() + 1 > MAX_CHARS - 32) { truncated = true; return; }
            text.append(line).append('\n');
        }

        String finish() {
            if (truncated) text.append("truncated=true\n");
            return text.toString();
        }
    }

    private record PipDynamics(SnapshotAtmosphere atmosphere, SnapshotLighting lighting, SnapshotWeather weather,
                               LocalPreviewProps.View props, long animationStep,
                               NestedNativeParticles.Frame nativeParticles) {
        private static final Identifier PORTAL_SPRITE = Identifier.withDefaultNamespace("block/nether_portal");
        static PipDynamics observe(Minecraft client, PipView view, Set<PortalOpening> composedChildren, long now) {
            var scene = view.edge.scene;
            var eye = view.geometry.eye();
            var clock = scene.observeOverworld(client, eye, now);
            var weather = scene.weatherFor(client);
            var props = scene.propsForRender();
            var nativeParticles = view.edge.nativeParticles(client, view, now);
            // The conservative atlas palette still names the masked native exit.
            // Only a real remaining portal film can dirty a stationary PIP image.
            boolean atlas = scene.visibleSprites.stream().anyMatch(sprite -> !sprite.equals(PORTAL_SPRITE));
            boolean film = scene.visibleSprites.contains(PORTAL_SPRITE) && view.edge.uncoveredFilm(composedChildren);
            boolean animated = PipFilmPolicy.animated(film, atlas, weather.wet(),
                    Active.hasProps(props), scene.projectiles.animating(now), nativeParticles.visible());
            return new PipDynamics(scene.terrainAtmosphere(client, eye, clock),
                    clock == null ? scene.lighting : clock.lighting(), weather, props,
                    animated ? now / 33_333_333L : 0, nativeParticles);
        }
    }

    private record PipParticleProbe(ClientLevel level, String destination, Vec3 origin, Vec3 eye,
                                    Matrix4f clip, TextCameraAngles angles) {}

    private record PipPaint(PipWork work, PortalPixelPolicy.Target extent, List<PreviewTarget.Layer> visible,
                            PipDynamics dynamics) {
        PipPaint { visible = List.copyOf(visible); }
    }

    private record PipDirty(PipPaint paint, PipEdge childSource, long childRevision) {}

    /** The fixture uses the standard snapshot reader, but materializes one sightline per parent. */
    private static final class PipChain {
        private final boolean defaultEndRoot;
        PipChain(boolean defaultEndRoot) { this.defaultEndRoot = defaultEndRoot; }

        final ArrayList<PipEdge> edges = new ArrayList<>();
        final java.util.Map<Object, CachedPortalRoute.PreparedNested> index = new java.util.LinkedHashMap<>(16, .75f, true);
        PortalCacheScope indexedScope;
        final java.util.Map<Active, PipBranchBucket> branches = new java.util.LinkedHashMap<>();
        int branchCount;
        int branchPumpCursor;
        /**
         * One real-extent admission cursor per nested depth. This second guard shares its pixel
         * budget across parents, so cursors must rotate the whole equal-depth set, not only children
         * of one edge. State resets with the root scene and is bounded by the discovery depth.
         */
        Active rootFairnessScene;
        int rootDiscoveryCursor;
        final java.util.Map<Integer, Integer> rootDepthAdmitCursors = new java.util.HashMap<>();
        long nextAdmissionOrdinal;
        String proof = "not projected";

        private PipEdge admissionEdge(Active owner) { return new PipEdge(owner, nextAdmissionOrdinal++); }

        PipRenderFrame prepare(Minecraft client, Active root, Matrix4f clip, Vector4f exit, Vec3 eye, Matrix4f source,
                         List<? extends Vector3fc> mask, TextCameraAngles angles, long now) {
            var scope = refreshScope(client);
            var output = client.gameRenderer.mainRenderTarget();
            if (scope == null || output == null) return null;
            var frame = new PortalPixelPolicy.Framebuffer(output.width, output.height);
            // The test uses a rectangular straight-on outer film. Both stock faces
            // project to nested rectangles; use the larger (front) mask, never sum them.
            PipScreenMask outer = null;
            for (int i = 0; i + 4 <= mask.size(); i += 4) {
                var projected = PipScreenMask.project(source, mask.subList(i, i + 4), frame, null);
                if (outer == null || projected.coverage().coveredPixels() > outer.coverage().coveredPixels()) outer = projected;
            }
            var bounds = ApertureSectionCull.fromVisibleMask(source, mask);
            if (outer == null || bounds == null || !outer.coverage().onScreen()) {
                if (proof.equals("not projected")) proof = "faces=" + mask.size() / 4 + ", mask="
                        + (outer == null ? null : outer.coverage()) + ", vertices="
                        + mask.stream().limit(4).map(p -> new Vector4f(p, 1).mul(source).toString()).toList();
                return null;
            }
            proof = "clipped visible";
            var start = new PipWork(root, new Matrix4f(clip), new Vector4f(exit), eye, angles, outer, PipProjectiveWindow.ROOT);
            var first = new PipParent(root, clip, exit, eye, bounds, angles, outer, PipProjectiveWindow.ROOT, frame);
            if (PIP_BRANCH_FIXTURE || normalPipRoute(client, root))
                return prepareBranches(client, scope, first, start, frame, now);
            var available = new java.util.HashMap<PipWork, PipView>();
            long pixels = (long) frame.width() * frame.height();
            var graph = PortalViewGraph.build(frame, new PortalViewGraph.Budget(pixels * 4, PIP_DISCOVERY_WORK),
                    List.of(new PortalViewGraph.Projection<>(start, outer.coverage(), PortalViewGraph.Availability.RESIDENT)),
                    occurrence -> {
                        var chosen = available.get(occurrence.view().work());
                        PipParent parent = first;
                        if (occurrence.depth() != 1) {
                            var localBounds = chosen.window == PipProjectiveWindow.ROOT
                                    ? chosen.geometry.bounds() : chosen.clip.boundsIn(chosen.window, frame);
                            if (localBounds == null) return List.of();
                            parent = new PipParent(chosen.edge.scene, chosen.geometry.target(), chosen.geometry.exit(),
                                    chosen.geometry.eye(), localBounds, chosen.geometry.textCamera(), chosen.clip,
                                    chosen.window, chosen.logicalViewport);
                        }
                        var next = project(client, scope, parent, occurrence.depth() - 1, frame, now);
                        if (next == null) return List.of();
                        var key = new PipWork(next.edge.prepared.region(), next.geometry.target(), next.geometry.exit(),
                                next.geometry.eye(), next.geometry.textCamera(), next.clip, next.window);
                        available.putIfAbsent(key, next);
                        var state = !next.layers.isEmpty() && next.edge.scene.nestedReady()
                                ? PortalViewGraph.Availability.RESIDENT : PortalViewGraph.Availability.PREPARING;
                        return List.of(new PortalViewGraph.Projection<>(key, next.clip.coverage(), state));
                    });
            // Scissored area is the policy's paint charge, not the attachment allocation.
            // Budget the full normalized targets separately and never admit an orphaned child.
            var activeExtents = new java.util.HashMap<Integer, PortalPixelPolicy.Target>();
            long allocated = 0;
            for (var item : graph.occurrences()) {
                if (item.decision() != PortalViewGraph.Decision.RENDER
                        || item.parent() >= 0 && !activeExtents.containsKey(item.parent())) continue;
                var logical = item.depth() == 1 ? frame : available.get(item.view().work()).logicalViewport;
                var extent = fullExtent(logical, item.target(), item.view().mask(), item.depth());
                if (extent.pixels() > pixels * 4 - allocated) continue;
                activeExtents.put(item.id(), extent);
                allocated += extent.pixels();
            }
            var order = new ArrayList<PipRenderable>();
            for (var item : graph.renderOrder()) {
                var extent = activeExtents.get(item.id());
                if (item.depth() == 1 || extent == null) continue;
                var scene = available.get(item.view().work());
                tickNestedProjectiles(client, scene.edge.scene);
                // Hidden speculative uploads are not inputs to this paint. The
                // already selected immutable buffer references are the real geometry witness.
                var childOpening = order.isEmpty() ? null : order.getLast().view.edge.prepared.nether();
                var dynamics = PipDynamics.observe(client, scene, childOpening == null ? Set.of() : Set.of(childOpening), now);
                order.add(new PipRenderable(scene, item.depth(),
                        new PipPaint(item.view().work(), extent, scene.layers, dynamics)));
            }
            return order.isEmpty() ? null : new PipFrame(List.copyOf(order),
                    new PipDepth(1, frame.width(), frame.height()), outer);
        }

        private static void tickNestedProjectiles(Minecraft client, Active scene) {
            if (scene == null || client.level == null || scene.level != client.level
                    || scene.viewer == null || scene.destination == null) return;
            if (!scene.viewer.dimension().equals(client.level.dimension().identifier().toString())) return;
            scene.projectiles.tick(client, client.level, scene.viewer, scene.destination);
        }

        private PortalCacheScope refreshScope(Minecraft client) {
            var scope = PortalCacheScope.current(client);
            if (!Objects.equals(scope, indexedScope)) {
                closeTail(0);
                clearBranches();
                index.clear();
                indexedScope = scope;
            }
            return scope;
        }

        PipRenderFrame prepareEnd(Minecraft client, Active root, Matrix4f clip, Vector4f exit, Vec3 eye,
                Matrix4f source, List<List<Vector3fc>> tiles, Vec3 sourceEye, EndViewTransform.Aperture aperture,
                TextCameraAngles angles, int hostWidth, int hostHeight, long now) {
            var scope = refreshScope(client);
            if (scope == null) return null;
            var host = new PortalPixelPolicy.Framebuffer(hostWidth, hostHeight);
            var uvWindow = PipProjectiveWindow.ROOT.throughEnd(source, aperture, sourceEye);
            if (uvWindow == null) return null;
            var outer = PipScreenMask.projectTiles(source, tiles, host, null, PipProjectiveWindow.ROOT);
            if (outer == null || !outer.coverage().onScreen()) return null;
            var bounds = outer.boundsIn(uvWindow, host);
            if (bounds == null) return null;
            var extent = new PortalPixelPolicy.Framebuffer(aperture.width(hostWidth, hostHeight), aperture.height(hostWidth, hostHeight));
            proof = "exact projected End tiles=" + tiles.size() + " mask=" + outer.coverage();
            var start = new PipWork(root, new Matrix4f(clip), new Vector4f(exit), eye, angles, outer, uvWindow);
            var parent = new PipParent(root, clip, exit, eye, bounds, angles, outer, uvWindow, extent);
            return prepareBranches(client, scope, parent, start, host, now);
        }

        private PipRenderFrame prepareBranches(Minecraft client, PortalCacheScope scope, PipParent root,
                PipWork start, PortalPixelPolicy.Framebuffer frame, long now) {
            PipAdmissionTrace trace = pipDiagnosticRequest == null ? null : new PipAdmissionTrace(pipDiagnosticRequest);
            pipDiagnosticRequest = null;
            // Occurrence identity is distinct from render identity: an alias borrows
            // an exact render but still composites through its own physical aperture.
            var views = new java.util.IdentityHashMap<PortalViewGraph.Projection<PipWork>, PipView>();
            long pixels = (long) frame.width() * frame.height();
            if (root.scene != rootFairnessScene) {
                // A fresh literal root has no fairness history worth continuing; reset the
                // independent discovery cursor and the per-depth real-extent cursors.
                rootFairnessScene = root.scene;
                rootDiscoveryCursor = 0;
                rootDepthAdmitCursors.clear();
            }
            // Stable full parent occurrence/scene identity for THIS graph's OWN discovery/render-
            // pixel admission guard (the first of the two guards -- see PortalViewGraph#build's
            // siblingIdentity doc). The literal root occurrence (depth 1) has no cached PipEdge of
            // its own yet, so its OWN direct children are keyed by the root's stable scene identity
            // instead; every deeper parent is keyed by its own cached edge, exactly as before.
            java.util.function.Function<PortalViewGraph.Occurrence<PipWork>, Object> discoveryIdentity = occurrence -> {
                if (occurrence.depth() == 1) return root.scene;
                var parentView = views.get(occurrence.view());
                return parentView == null ? null : parentView.edge;
            };
            java.util.function.ToIntFunction<Object> discoveryCursor = identity ->
                    identity == root.scene ? rootDiscoveryCursor++ : ((PipEdge) identity).siblingDiscoveryCursor++;
            var graph = PortalViewGraph.build(frame, new PortalViewGraph.Budget(pixels * 8, PIP_DISCOVERY_WORK),
                    List.of(new PortalViewGraph.Projection<>(start, root.inherited.coverage(), PortalViewGraph.Availability.RESIDENT)),
                    occurrence -> {
                        var chosen = views.get(occurrence.view());
                        if (occurrence.depth() != 1 && chosen == null) return List.of();
                        var parent = root;
                        if (chosen != null) {
                            var bounds = chosen.window == PipProjectiveWindow.ROOT ? chosen.geometry.bounds()
                                    : chosen.clip.boundsIn(chosen.window, frame);
                            if (bounds == null) return List.of();
                            parent = new PipParent(chosen.edge.scene, chosen.geometry.target(), chosen.geometry.exit(),
                                    chosen.geometry.eye(), bounds, chosen.geometry.textCamera(), chosen.clip,
                                    chosen.window, chosen.logicalViewport);
                        }
                        return branchChildren(client, scope, parent, frame, now, views, chosen == null, trace);
                    },
                    projection -> {
                        // Reject anything stale or cross-branch: only this exact branch's own edge,
                        // still carrying the prior successful render this frame's own materialize()
                        // pass resolved it to (same work key, same mask -- a pose/geometry/snapshot/
                        // session change yields a different, unpublished edge and fails this check).
                        var view = views.get(projection);
                        if (view == null) return false;
                        var edge = view.edge;
                        return edge.scene != null && edge.sceneOwner != null && edge.scene.pipTargetOwner != null
                                && edge.prepared != null && edge.published > 0;
                    },
                    discoveryIdentity, discoveryCursor);
            if (trace != null) {
                trace.add("graph=examined:" + graph.examined() + ";deferred:" + graph.discoveryDeferred()
                        + ";renderedPixels:" + graph.renderedPixels() + ";nodes:" + graph.occurrences().size());
                for (var occurrence : graph.occurrences()) {
                    var view = views.get(occurrence.view());
                    trace.add("graph-node=id:" + occurrence.id() + ";parent:" + occurrence.parent()
                            + ";depth:" + occurrence.depth() + ";decision:" + occurrence.decision()
                            + ";target:" + occurrence.target().width() + "x" + occurrence.target().height()
                            + ";child:" + pipDiagnosticIdentity(view));
                }
            }
            if (PIP_BRANCH_FIXTURE) {
                pipDiscoveryDeferred = graph.discoveryDeferred();
                pipDiscoveryExamined = graph.examined();
                pipDiscoveryDeferredCount = graph.occurrences().stream()
                        .filter(occurrence -> occurrence.decision() == PortalViewGraph.Decision.DEFERRED_BUDGET).count();
            }

            var output = new java.util.HashMap<Integer, PipRenderable>();
            var admitted = new java.util.HashSet<Integer>();
            var parents = new java.util.HashMap<Integer, List<PipBorrow>>();
            long allocated = pixels; // Live root target is already native.
            admitted.add(0);
            // Real-extent admission shares one pixel cap across every branch at a given depth,
            // including branches with different parents. The per-depth cursor rotates tied-demand
            // candidates within their original slots, preserving unequal-extent positions; each
            // depth owns its own counter so ancestor/descendant phases cannot lock together.
            // Parent-admitted gating below still prevents orphaned children.
            var admissionOrder = PortalViewGraph.fairDepthAdmissionOrder(graph.occurrences(),
                    depth -> rootDepthAdmitCursors.merge(depth, 1, Integer::sum) - 1, occurrence -> {
                        var view = views.get(occurrence.view());
                        return view == null ? Long.MAX_VALUE : view.edge.admissionOrdinal;
                    }, occurrence -> {
                        var view = views.get(occurrence.view());
                        return view == null ? Long.MAX_VALUE
                                : fullExtent(view.logicalViewport, occurrence.target(), occurrence.view().mask(),
                                        occurrence.depth()).pixels();
                    });
            if (trace != null) trace.add("real-extent-cursor:depth:4;value:"
                    + rootDepthAdmitCursors.getOrDefault(4, 0));
            for (var occurrence : admissionOrder) {
                if (occurrence.parent() < 0 || !admitted.contains(occurrence.parent())) {
                    if (trace != null) trace.add("admission=id:" + occurrence.id() + ";parent:" + occurrence.parent()
                            + ";depth:" + occurrence.depth() + ";decision:" + occurrence.decision()
                            + ";outcome:parent-not-admitted");
                    continue;
                }
                var view = views.get(occurrence.view());
                if (view == null) {
                    if (trace != null) trace.add("admission=id:" + occurrence.id() + ";depth:" + occurrence.depth()
                            + ";decision:" + occurrence.decision() + ";outcome:view-missing");
                    continue;
                }
                if (occurrence.decision() == PortalViewGraph.Decision.RENDER) {
                    var extent = fullExtent(view.logicalViewport, occurrence.target(), occurrence.view().mask(), occurrence.depth());
                    long requestedPixels = extent.pixels();
                    long remaining = 8 * pixels - allocated;
                    if (requestedPixels > remaining) {
                        // These render-pixel caps are intentional and are not raised to fit every
                        // visible occurrence. Degrade a late candidate only to a usable floor; when
                        // no usable target fits and this exact edge has no valid prior content, omit
                        // it for this frame. Equal-demand rotation gives tied contenders later
                        // opportunities, but does not guarantee all offered portals render at once.
                        var degraded = extent.scaledToFit(Math.max(0, remaining));
                        if (remaining >= PortalPixelPolicy.Target.MIN_USABLE_PIXELS
                                && degraded.pixels() >= PortalPixelPolicy.Target.MIN_USABLE_PIXELS) {
                            extent = degraded;
                        } else {
                            // No room even for a bounded degrade: fall back to this exact branch's
                            // own still-valid prior content (same edge, so same work/mask/pose/
                            // geometry/snapshot/session as whatever it last actually rendered)
                            // rather than a blank. Never another branch's, never stale.
                            var edge = view.edge;
                            boolean retainable = edge.scene != null && edge.sceneOwner != null
                                    && edge.scene.pipTargetOwner != null && edge.prepared != null && edge.published > 0;
                            if (!retainable) {
                                if (trace != null) trace.add("admission=id:" + occurrence.id() + ";depth:" + occurrence.depth()
                                        + ";decision:RENDER;requested:" + requestedPixels + ";remaining:" + remaining
                                        + ";degraded:" + degraded.pixels() + ";outcome:real-extent-reject-no-retain");
                                continue; // genuinely no room and nothing to retain this frame
                            }
                            admitted.add(occurrence.id());
                            output.put(occurrence.id(), new PipRenderable(view, occurrence.depth(),
                                    new PipPaint(occurrence.view().work(), extent, view.layers, null)));
                            if (trace != null) trace.add("admission=id:" + occurrence.id() + ";depth:" + occurrence.depth()
                                    + ";decision:RENDER;requested:" + requestedPixels + ";remaining:" + remaining
                                    + ";degraded:" + degraded.pixels() + ";outcome:retain-fallback;child:"
                                    + pipDiagnosticIdentity(view));
                            continue; // zero marginal budget -- deliberately not added to `allocated`
                        }
                    }
                    allocated += extent.pixels();
                    admitted.add(occurrence.id());
                    output.put(occurrence.id(), new PipRenderable(view, occurrence.depth(),
                            new PipPaint(occurrence.view().work(), extent, view.layers, null)));
                    if (trace != null) trace.add("admission=id:" + occurrence.id() + ";depth:" + occurrence.depth()
                            + ";decision:RENDER;requested:" + requestedPixels + ";remaining:" + remaining
                            + ";admittedPixels:" + extent.pixels() + ";outcome:real-extent-admit;child:"
                            + pipDiagnosticIdentity(view));
                } else if (occurrence.decision() == PortalViewGraph.Decision.RETAIN) {
                    // Zero marginal pixel cost: this branch's own prior content, not a fresh render.
                    // The graph's retain predicate already confirmed it is this exact edge's own,
                    // still-valid work -- deliberately not added to `allocated`.
                    var extent = fullExtent(view.logicalViewport, occurrence.target(), occurrence.view().mask(), occurrence.depth());
                    admitted.add(occurrence.id());
                    output.put(occurrence.id(), new PipRenderable(view, occurrence.depth(),
                            new PipPaint(occurrence.view().work(), extent, view.layers, null)));
                    if (trace != null) trace.add("admission=id:" + occurrence.id() + ";depth:" + occurrence.depth()
                            + ";decision:RETAIN;outcome:graph-retain-admit;child:" + pipDiagnosticIdentity(view));
                } else if (trace != null) {
                    trace.add("admission=id:" + occurrence.id() + ";depth:" + occurrence.depth()
                            + ";decision:" + occurrence.decision() + ";outcome:not-rendered-by-admission");
                }
            }
            for (var occurrence : graph.occurrences()) {
                if (!admitted.contains(occurrence.parent())) continue;
                var source = output.get(occurrence.source());
                var aperture = views.get(occurrence.view());
                if (source == null || aperture == null
                        || occurrence.decision() != PortalViewGraph.Decision.RENDER
                        && occurrence.decision() != PortalViewGraph.Decision.REUSE
                        && occurrence.decision() != PortalViewGraph.Decision.RETAIN) continue;
                parents.computeIfAbsent(occurrence.parent(), ignored -> new ArrayList<>())
                        .add(new PipBorrow(source.view.edge, aperture.geometry, aperture.clip,
                                aperture.edge.prepared.nether(), occurrence.depth()));
            }
            var draws = new ArrayList<PipBranchDraw>();
            for (var occurrence : graph.renderOrder()) {
                var current = output.get(occurrence.id());
                if (current == null) continue;
                var children = List.copyOf(parents.getOrDefault(occurrence.id(), List.of()));
                var childFilms = new java.util.HashSet<PortalOpening>();
                for (var child : children) if (child.film != null) childFilms.add(child.film);
                tickNestedProjectiles(client, current.view.edge.scene);
                var paint = new PipPaint(current.paint.work, current.paint.extent, current.paint.visible,
                        PipDynamics.observe(client, current.view, Set.copyOf(childFilms), now));
                draws.add(new PipBranchDraw(new PipRenderable(current.view, current.depth, paint), children));
            }
            if (trace != null) {
                trace.add("outputs=ids:" + output.keySet().stream().sorted().toList()
                        + ";admitted:" + admitted.stream().sorted().toList());
                trace.add("draws=" + draws.stream().map(draw -> draw.current.depth + ":"
                        + pipDiagnosticIdentity(draw.current.view)).toList());
                pipDiagnosticSnapshot = trace.finish();
            }
            // Offscreen alone is not retirement. Under bounded slot pressure only
            // evict an older unrequested subtree; closing the host clears all.
            if (branchCount >= PIP_DISCOVERY_WORK * 3) evictBranches(now);
            return draws.isEmpty() ? null : new PipBranchFrame(List.copyOf(draws),
                    List.copyOf(parents.getOrDefault(0, List.of())), root.inherited, frame);
        }

        private List<PortalViewGraph.Projection<PipWork>> branchChildren(Minecraft client, PortalCacheScope scope,
                PipParent parent, PortalPixelPolicy.Framebuffer frame, long now,
                java.util.IdentityHashMap<PortalViewGraph.Projection<PipWork>, PipView> views, boolean liveRoot,
                PipAdmissionTrace trace) {
            var bucket = branches.computeIfAbsent(parent.scene, PipBranchBucket::new);
            var origin = sectionOrigin(parent.scene.anchor);
            var snapshot = parent.scene.snapshotForDisplay;
            if (bucket.region != snapshot) {
                for (var edge : List.copyOf(bucket.edges.values())) retireBranch(edge);
                bucket.edges.clear();
                bucket.region = snapshot;
            }
            var discovery = bucket.indexed.indexed(scope, snapshot, now);
            if (discovery == null) return List.of();
            var destination = parent.scene.destination;
            var skipped = destination == null ? null : new CachedPortalRoute.Sighting<>(CachedPortalRoute.NETHER, destination);
            var query = discovery.visible(scope, snapshot, 0, parent.scene, origin, parent.eye, parent.clip,
                    parent.exit, frame, parent.inherited, parent.window, skipped,
                    trace == null ? null : line -> {
                        int separator = line.indexOf('=');
                        trace.add(line.substring(0, separator + 1) + "scene:" + parent.scene.viewer + "@"
                                + parent.scene.anchor + ";" + line.substring(separator + 1));
                    });
            var visible = new ArrayList<>(query.candidates());
            visible.sort(java.util.Comparator.<PipApertureIndex.Projected>comparingDouble(item ->
                    item.mask().coverage().coveredPixels()).reversed());
            if (trace != null)
                trace.add("candidates=scene:" + parent.scene.viewer + ";complete:" + query.complete()
                        + ";count:" + visible.size());
            var result = new ArrayList<PortalViewGraph.Projection<PipWork>>();
            for (var child : visible) {
                if (result.size() >= PIP_DISCOVERY_WORK) {
                    if (trace != null) trace.add("candidate-skip=child:" + child.sighting() + ";reason:branch-list-cap");
                    break;
                }
                if (!child.mask().coverage().onScreen()) {
                    if (trace != null) trace.add("candidate-skip=child:" + child.sighting() + ";reason:offscreen");
                    continue;
                }
                var edge = bucket.edges.get(child.sighting());
                if (edge == null) {
                    if (branchCount >= PIP_DISCOVERY_WORK * 3) {
                        if (trace != null) trace.add("candidate-skip=child:" + child.sighting() + ";reason:branch-count-cap");
                        continue;
                    }
                    edge = admissionEdge(parent.scene);
                    bucket.edges.put(child.sighting(), edge);
                    branchCount++;
                }
                edge.touched = now;
                var view = materialize(client, scope, parent, edge, origin,
                        new NestedPortalView.Candidate(child.sighting(), child.witness()), frame, now, -1, liveRoot);
                if (trace != null)
                    trace.add("materialize=scene:" + parent.scene.viewer + ";child:" + child.sighting()
                            + ";view:" + (view != null) + ";layers:" + (view == null ? -1 : view.layers.size())
                            + ";ready:" + (view != null && view.edge.scene.nestedReady()));
                if (view == null) continue;
                var key = new PipWork(view.edge.prepared.region(), view.geometry.target(), view.geometry.exit(),
                        view.geometry.eye(), view.geometry.textCamera(), view.clip, view.window);
                var projection = new PortalViewGraph.Projection<>(key, view.clip.coverage(),
                        !view.layers.isEmpty() && view.edge.scene.nestedReady()
                                ? PortalViewGraph.Availability.RESIDENT : PortalViewGraph.Availability.PREPARING);
                views.put(projection, view);
                result.add(projection);
            }
            return List.copyOf(result);
        }

        private void retireBranch(PipEdge edge) {
            var bucket = branches.remove(edge.scene);
            if (bucket != null) {
                bucket.indexed.clearIndex();
                for (var child : bucket.edges.values()) retireBranch(child);
            }
            edge.reader.discard();
            edge.clearIndex();
            edge.release();
            branchCount--;
        }

        private void evictBranches(long now) {
            for (var member : List.copyOf(branches.entrySet())) {
                var bucket = member.getValue();
                if (branches.get(member.getKey()) != bucket) continue;
                var iterator = bucket.edges.values().iterator();
                while (iterator.hasNext()) {
                    var edge = iterator.next();
                    if (now - edge.touched < 800_000_000L) continue;
                    iterator.remove();
                    retireBranch(edge);
                }
            }
        }

        private PipView project(Minecraft client, PortalCacheScope scope, PipParent parent, int depth,
                                PortalPixelPolicy.Framebuffer frame, long now) {
            if (edges.size() <= depth) edges.add(admissionEdge(parent.scene));
            PipEdge edge = edges.get(depth);
            if (edge.owner != parent.scene) {
                closeTail(depth);
                edge = admissionEdge(parent.scene);
                edges.add(edge);
            }
            var origin = sectionOrigin(parent.scene.anchor);
            NestedPortalView.Candidate candidate;
            if (PIP_MIXED_FIXTURE) {
                var indexed = edge.indexed(scope, parent.scene.snapshotForDisplay, now);
                if (indexed == null) { edge.proof = "awaiting exact scene index"; return null; }
                var destination = parent.scene.destination;
                var skipped = destination == null ? null : new CachedPortalRoute.Sighting<>(CachedPortalRoute.NETHER, destination);
                var query = indexed.visible(scope, parent.scene.snapshotForDisplay, 0, parent.scene, origin,
                        parent.eye, parent.clip, parent.exit, frame, parent.inherited, parent.window, skipped);
                // The first mixed proof is one chain only. An unresolved or unobserved
                // winning candidate leaves its vanilla surface; never invent another route.
                var projected = query.candidates().stream()
                        .max(java.util.Comparator.comparingDouble(item -> item.mask().coverage().coveredPixels()))
                        .orElse(null);
                if (projected == null && !query.complete()) { edge.proof = "projected aperture work deferred"; return null; }
                candidate = projected == null ? null : new NestedPortalView.Candidate(projected.sighting(), projected.witness());
            } else {
                candidate = edge.reader.find(parent.scene.snapshotForDisplay, parent.scene.destination, origin,
                        parent.eye, parent.clip, parent.exit, parent.bounds, now);
            }
            if (candidate == null) {
                edge.proof = "no visible cached opening, origin=" + origin + ", eye=" + origin.add(parent.eye)
                        + ", clip=" + parent.clip + ", exit=" + parent.exit + ", bounds=" + parent.bounds;
                return null;
            }
            return materialize(client, scope, parent, edge, origin, candidate, frame, now, depth, false);
        }

        private static boolean returnsToLiveNetherRoot(PipParent parent, CachedPortalRoute.PreparedNested child) {
            var live = parent.scene.viewer;
            return live != null && live.equals(child.region().destination());
        }

        private PipView materialize(Minecraft client, PortalCacheScope scope, PipParent parent, PipEdge edge,
                Vec3 origin, NestedPortalView.Candidate candidate, PortalPixelPolicy.Framebuffer frame, long now, int depth, boolean liveRoot) {
            var opening = candidate.sighting().opening();
            edge.proof = "visible " + opening + " via " + candidate.witness();
            if (!(opening instanceof PortalOpening) && !(opening instanceof EndPortalPatch)) return null;
            if (edge.reader.setRequest(scope, parent.scene.snapshotForDisplay, candidate, now)) {
                edge.release();
                if (depth >= 0) closeTail(depth + 1);
            }
            if (edge.scene == null) {
                var prepared = index.get(candidate.sighting());
                boolean newlyRead = prepared == null;
                if (newlyRead) {
                    edge.reader.start(now);
                    prepared = edge.reader.takeReady(now);
                    if (prepared == null) { edge.proof += " (awaiting valid cache)"; return null; }
                }
                // The live root owns this physical opening. Its direct child must
                // not render a detached duplicate of the host. Deeper encounters
                // are still valid; do not remember this rejection as a route.
                if (liveRoot && returnsToLiveNetherRoot(parent, prepared)) {
                    edge.proof += " (exact live-root return suppressed)";
                    return null;
                }
                if (newlyRead) {
                    index.put(candidate.sighting(), prepared);
                    if (depth < 0 && index.size() > PIP_DISCOVERY_WORK * 4)
                        index.remove(index.keySet().iterator().next());
                    pipIndexedLinks++;
                }
                if (depth < 0 && !PIP_BRANCH_FIXTURE && !PortalGraphFeature.stockRoute(prepared.viewerDimension(),
                        prepared.region().destinationDimension(), prepared.end() != null)) return null;
                if (depth >= 0 && parent.scene.reversesParent(prepared)) { edge.proof += " (reverse suppressed)"; return null; }
                var scene = new Active(parent.scene.level, prepared.nether(), prepared.region().destination(),
                        prepared.end(), prepared.arrival());
                scene.nested = true;
                try {
                    queueNearby(scene, client, prepared.region(), prepared.light());
                    edge.scene = scene;
                    edge.prepared = prepared;
                    if (PortalGraphFeature.ownBranchResources(depth, defaultEndRoot,
                            PIP_END_ROOT_FIXTURE || PIP_NETHER_HANDOFF_FIXTURE)) {
                        scene.pipManaged = true;
                        edge.sceneOwner = new PortalCrossingResources.Resource<>(scene, RenderSystem::queueFencedTask, scene::close);
                    }
                } catch (RuntimeException unavailable) {
                    scene.close();
                    return null;
                }
            }
            var geometry = NestedPortalView.geometry(edge.prepared, origin, edge.scene.anchor, parent.eye,
                    parent.clip, parent.exit, parent.bounds, parent.angles, client.options.fov().get(),
                    client.options.getEffectiveRenderDistance() * 64f);
            if (geometry == null) { edge.proof += " (no native geometry)"; return null; }
            var pixels = PipScreenMask.projectTiles(geometry.source(), geometry.quads(), frame, parent.inherited, parent.window);
            if (pixels == null) { edge.proof += " (clip budget deferred)"; return null; }
            edge.proof += ", coverage=" + pixels.coverage();
            var window = parent.window;
            var viewport = parent.logicalViewport;
            var aperture = geometry.aperture();
            if (aperture != null) {
                window = window.throughEnd(geometry.source(), aperture, origin.add(parent.eye));
                if (window == null) { edge.proof += " (singular End mapping)"; return null; }
                viewport = new PortalPixelPolicy.Framebuffer(aperture.width(frame.width(), frame.height()),
                        aperture.height(frame.width(), frame.height()));
            }
            if (!pixels.coverage().onScreen()) return new PipView(edge, geometry, pixels, List.of(), window, viewport);
            edge.visible = now;
            var layers = edge.scene.select(geometry.target(), geometry.bounds(), geometry.eye(),
                    client.options.getEffectiveRenderDistance(), geometry.exit());
            return new PipView(edge, geometry, pixels, layers, window, viewport);
        }

        private static PortalPixelPolicy.Target fullExtent(PortalPixelPolicy.Framebuffer frame,
                PortalPixelPolicy.Target effective, PortalPixelPolicy.Mask mask, int depth) {
            if (depth <= 2) return new PortalPixelPolicy.Target(frame.width(), frame.height());
            double width = Math.ceil(mask.right()) - Math.floor(mask.left());
            double height = Math.ceil(mask.bottom()) - Math.floor(mask.top());
            double density = Math.min(1d, Math.min(effective.width() / width, effective.height() / height));
            return new PortalPixelPolicy.Target(Math.max(1, (int) Math.floor(density * frame.width())),
                    Math.max(1, (int) Math.floor(density * frame.height())));
        }

        void pump() {
            long start = System.nanoTime();
            if (!branches.isEmpty()) {
                var pending = new ArrayList<PipEdge>();
                for (var bucket : branches.values()) for (var edge : bucket.edges.values())
                    if (edge.scene != null && start - edge.visible < 200_000_000L) pending.add(edge);
                for (int count = 0; count < pending.size() && System.nanoTime() - start < 700_000L; count++) {
                    int cursor = Math.floorMod(branchPumpCursor++, pending.size());
                    var edge = pending.get(cursor);
                    try { edge.scene.pumpNative(); }
                    catch (RuntimeException unavailable) { edge.visible = 0; }
                }
            }
            for (int i = 0; i < edges.size(); i++) {
                if (System.nanoTime() - start >= 700_000L) break;
                var edge = edges.get(i);
                if (edge.scene == null || start - edge.visible >= 200_000_000L) continue;
                try { edge.scene.pumpNative(); }
                catch (RuntimeException unavailable) { closeTail(i); break; }
            }
        }

        void clearBranches() {
            if (PIP_BRANCH_FIXTURE) {
                pipBranchProofs = List.of();
                pipDiscoveryDeferred = false;
                pipDiscoveryExamined = 0;
                pipDiscoveryDeferredCount = 0;
            }
            // Root-level fairness state is scoped to whatever root this chain currently holds;
            // once every branch is discarded, there is no visible set left for it to describe.
            rootFairnessScene = null;
            rootDiscoveryCursor = 0;
            rootDepthAdmitCursors.clear();
            for (var bucket : branches.values()) {
                bucket.indexed.clearIndex();
                for (var edge : bucket.edges.values()) {
                    edge.reader.discard();
                    edge.clearIndex();
                    edge.release();
                }
            }
            branches.clear();
            branchCount = 0;
            branchPumpCursor = 0;
        }

        void closeTail(int from) {
            while (edges.size() > from) {
                var removed = edges.removeLast();
                removed.reader.discard();
                removed.clearIndex();
                removed.release();
            }
        }
    }

    private static final class PipEdge {
        final Active owner;
        final long admissionOrdinal;
        final NestedPortalView reader = new NestedPortalView();
        Active scene;
        CachedPortalRoute.PreparedNested prepared;
        PortalCrossingResources.Resource<Active> sceneOwner;
        PipDirty dirty;
        PipBranchDirty branchDirty;
        long touched;
        long visible;
        long published;
        /**
         * Round-robin cursor for fairness among this edge's OWN children at THIS graph's own
         * discovery/admission stage (see {@link PortalViewGraph#build}'s {@code siblingIdentity}
         * param) -- deliberately a SEPARATE counter from {@link #siblingAdmitCursor}. The two
         * guards must advance independently or their rotations correlate and re-starve the same
         * siblings they were each individually meant to stop starving (see that method's doc).
         */
        int siblingDiscoveryCursor;
        Set<SectionPos> checkedFilmSections;
        Set<PortalOpening> checkedChildFilm;
        boolean uncoveredFilm;
        NestedNativeParticles.Frame nativeParticleFrame;
        PipParticleProbe nativeParticleProbe;
        long nativeParticleCapturedAt;
        String proof = "unprepared";
        SnapshotRegion indexedSnapshot;
        java.util.concurrent.CompletableFuture<PipApertureIndex> indexWork;
        PipApertureIndex apertureIndex;
        long indexRetry;

        PipApertureIndex indexed(PortalCacheScope scope, SnapshotRegion snapshot, long now) {
            if (indexedSnapshot != snapshot) {
                clearIndex();
                indexedSnapshot = snapshot;
            }
            if (apertureIndex != null && apertureIndex.current(scope, snapshot, 0)) return apertureIndex;
            if (indexWork == null) {
                if (now < indexRetry) return null;
                indexWork = NestedPortalView.indexForPip(scope, snapshot);
            }
            if (indexWork.isDone()) {
                try { apertureIndex = indexWork.getNow(null); }
                catch (java.util.concurrent.CompletionException unavailable) { apertureIndex = null; }
                indexWork = null;
                indexRetry = now + 100_000_000L;
            }
            return apertureIndex;
        }

        void clearIndex() {
            if (indexWork != null) indexWork.cancel(false);
            indexWork = null;
            apertureIndex = null;
            indexRetry = 0;
        }

        boolean uncoveredFilm(Set<PortalOpening> paintedChild) {
            var sections = scene.selectedNativeSections;
            if (sections.equals(checkedFilmSections) && Objects.equals(paintedChild, checkedChildFilm))
                return uncoveredFilm;
            checkedFilmSections = sections;
            checkedChildFilm = paintedChild;
            uncoveredFilm = false;
            for (var section : sections) {
                var candidate = new boolean[1];
                scene.snapshotForDisplay.forEachSectionState(section, state -> {
                    if (state.is(Blocks.NETHER_PORTAL)) candidate[0] = true;
                });
                if (!candidate[0]) continue;
                var min = section.origin();
                for (var pos : BlockPos.betweenClosed(min, min.offset(15, 15, 15))) {
                    if (!PipFilmPolicy.uncovered(scene.destination, null, pos)
                            || paintedChild.stream().anyMatch(opening -> opening.contains(pos))) continue;
                    if (scene.snapshotForDisplay.blockState(pos).filter(state -> state.is(Blocks.NETHER_PORTAL)).isPresent())
                        return uncoveredFilm = true;
                }
            }
            return false;
        }

        NestedNativeParticles.Frame nativeParticles(Minecraft client, PipView view, long now) {
            var geometry = view.geometry;
            var probe = new PipParticleProbe(client.level, prepared.region().destinationDimension(),
                    sectionOrigin(scene.anchor), geometry.eye(), new Matrix4f(geometry.target()), geometry.textCamera());
            if (nativeParticleFrame == null || now - nativeParticleCapturedAt >= 33_333_333L
                    || !Objects.equals(nativeParticleProbe, probe)) {
                nativeParticleProbe = probe;
                nativeParticleCapturedAt = now;
                nativeParticleFrame = NestedNativeParticles.capture(client, probe.destination(), probe.origin(),
                        probe.eye(), probe.clip(), probe.angles());
            }
            return nativeParticleFrame;
        }

        PipEdge(Active owner) { this(owner, Long.MAX_VALUE); }
        PipEdge(Active owner, long admissionOrdinal) {
            this.owner = owner;
            this.admissionOrdinal = admissionOrdinal;
        }
        void release() {
            if (sceneOwner != null) sceneOwner.retire();
            else if (scene != null) RenderSystem.queueFencedTask(scene::close);
            sceneOwner = null;
            scene = null;
            prepared = null;
            dirty = null;
            branchDirty = null;
            checkedFilmSections = null;
            checkedChildFilm = null;
            nativeParticleFrame = null;
            nativeParticleProbe = null;
            nativeParticleCapturedAt = 0;
            published = 0;
        }
    }

    private interface PipRenderFrame {
        List<PipPaint> paint();
        default Object signature() { return paint(); }
        void draw(Minecraft client, com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                  com.mojang.blaze3d.pipeline.RenderTarget outerTarget);
    }

    private static final class PipBranchBucket {
        final PipEdge indexed;
        final java.util.Map<CachedPortalRoute.Sighting<?>, PipEdge> edges = new java.util.LinkedHashMap<>();
        SnapshotRegion region;
        PipBranchBucket(Active owner) { indexed = new PipEdge(owner); }
    }

    private record PipBorrow(PipEdge source, NestedPortalView.Geometry aperture, PipScreenMask mask,
                             PortalOpening film, int depth) {
        void draw(com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                  com.mojang.blaze3d.pipeline.RenderTarget host) {
            if (source.scene == null || source.scene.target == null) return;
            draw(encoder, host, source.scene.target.target());
        }

        void draw(com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                  RenderTarget host, RenderTarget texture) {
            if (texture == host) return; // Graph SCC filtering is the primary guard.
            DetachedPortalRenderer.compose(encoder, aperture.aperture() == null
                    ? PortalDrawRequest.screen(texture, host, aperture.source(), aperture.quads(), 0)
                    : PortalDrawRequest.stable(texture, host, aperture.source(), aperture.quads(), aperture.apertureUvs()));
            pipCompositeCalls++;
        }
    }

    private record PipBranchDirty(PipPaint paint, List<PipBranchInput> children) {}
    private record PipBranchInput(PipEdge source, long published, PipScreenMask mask,
                                  NestedPortalView.Geometry aperture) {}
    private record PipBranchDraw(PipRenderable current, List<PipBorrow> children) {}
    private record PipBranchSignature(List<PipPaint> paints, List<List<PipBorrow>> children, List<PipBorrow> roots) {}

    private record PipBranchFrame(List<PipBranchDraw> sorted, List<PipBorrow> roots, PipScreenMask outer,
                                  PortalPixelPolicy.Framebuffer frame) implements PipRenderFrame {
        @Override public List<PipPaint> paint() {
            return sorted.stream().map(draw -> draw.current.paint).toList();
        }

        @Override public Object signature() {
            return new PipBranchSignature(paint(), sorted.stream().map(PipBranchDraw::children).toList(), roots);
        }

        PipPresented presented(Minecraft client, Active root, Object opening, Vec3 eye, boolean qualifiedEnd) {
            // Retain one visible root and all its already composited descendants. A
            // normal return may show just the Nether aperture without any grandchild.
            if (roots.size() != 1 || sorted.size() < (qualifiedEnd ? 1 : 2)) return null;
            var scope = PortalCacheScope.current(client);
            if (scope == null) return null;
            var actual = new ArrayList<PortalCrossingResources.Presented<PipEdge, Active, RenderTarget>>();
            var topology = new ArrayList<PipSharpenNode>();
            var routes = new ArrayList<PipRetainFiles.Route>();
            for (var entry : sorted) {
                var edge = entry.current.view.edge;
                var scene = edge.scene;
                if (scene == null || edge.sceneOwner == null || scene.pipTargetOwner == null
                        || edge.prepared == null || edge.published <= 0)
                    return null;
                actual.add(new PortalCrossingResources.Presented<>(edge, edge.sceneOwner, scene.pipTargetOwner));
                topology.add(new PipSharpenNode(edge, entry.current.view.geometry, entry.current.view.layers, entry.children));
                var routeOpening = edge.prepared.nether() == null ? edge.prepared.end() : edge.prepared.nether();
                routes.add(new PipRetainFiles.Route(routeOpening, edge.prepared.stamp()));
            }
            return new PipPresented(scope, opening, eye, pipRevision(root), worldFrames, roots.getFirst(),
                    List.copyOf(actual), List.copyOf(topology), List.copyOf(routes));
        }


        @Override public void draw(Minecraft client, com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                                   com.mojang.blaze3d.pipeline.RenderTarget outerTarget) {
            var proofs = new ArrayList<PipBranchProof>();
            for (var draw : sorted) {
                var view = draw.current.view;
                var edge = view.edge;
                var scene = edge.scene;
                var extent = draw.current.paint.extent;
                var next = new PipBranchDirty(draw.current.paint, draw.children.stream()
                        .map(child -> new PipBranchInput(child.source, child.source.published, child.mask, child.aperture)).toList());
                if (!next.equals(edge.branchDirty)) {
                    scene.target(extent.width(), extent.height());
                    scene.terrainCache.invalidate();
                    var geometry = view.geometry;
                    boolean stable = geometry.aperture() != null;
                    scene.terrain(client, encoder, view.layers, geometry.target(), geometry.exit(), geometry.eye(),
                            stable ? geometry.target() : geometry.source(), stable ? List.of() : geometry.points(),
                            geometry.textCamera(), null, draw.current.paint.dynamics.nativeParticles());
                    for (var child : draw.children) child.draw(encoder, scene.target.target());
                    edge.branchDirty = next;
                    edge.published = ++pipDraws;
                }
                if (PIP_BRANCH_FIXTURE) proofs.add(new PipBranchProof(draw.current.depth, view.edge.prepared.viewerDimension(),
                        view.edge.prepared.region().destinationDimension(),
                        view.edge.prepared.nether() == null ? view.edge.prepared.end() : view.edge.prepared.nether(),
                        view.clip, new Matrix4f(view.geometry.target()), sectionOrigin(scene.anchor),
                        scene.target.target(), edge.published));
            }
            for (var child : roots) child.draw(encoder, outerTarget);
            if (PIP_BRANCH_FIXTURE) pipBranchProofs = List.copyOf(proofs);
        }
    }

    private record PipRenderable(PipView view, int depth, PipPaint paint) {
        void copyTo(com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                    com.mojang.blaze3d.pipeline.RenderTarget target) {
            var geometry = view.geometry;
            var texture = view.edge.scene.target.target();
            var request = geometry.aperture() == null
                    ? PortalDrawRequest.screen(texture, target, geometry.source(), geometry.quads(), 0)
                    : PortalDrawRequest.stable(texture, target, geometry.source(), geometry.quads(), geometry.apertureUvs());
            DetachedPortalRenderer.composePreservingDepth(encoder, request);
            pipCompositeCalls++;
        }
    }

    private record PipFrame(List<PipRenderable> sorted, PipDepth outer, PipScreenMask outerMask) implements PipRenderFrame {
        @Override public List<PipPaint> paint() { return sorted.stream().map(PipRenderable::paint).toList(); }

        @Override public void draw(Minecraft client, com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                  com.mojang.blaze3d.pipeline.RenderTarget outerTarget) {
            if (PIP_VERTICAL_FIXTURE) pipFrameDrawCalls++;
            PipRenderable child = null;
            var sizes = new ArrayList<PipDepth>();
            var changed = new java.util.StringJoiner("; ");
            for (var current : sorted) {
                var edge = current.view.edge;
                var scene = edge.scene;
                var extent = current.paint.extent;
                var childSource = child == null ? null : child.view.edge;
                var state = new PipDirty(current.paint, childSource, childSource == null ? 0 : childSource.published);
                if (!state.equals(edge.dirty)) {
                    var previous = edge.dirty;
                    var work = current.paint.work;
                    changed.add("depth=" + current.depth + ", new=" + (previous == null)
                            + (previous == null ? "" : ", projection=" + !work.projection.equals(previous.paint.work.projection)
                                + ", mask=" + !work.screen.equals(previous.paint.work.screen)
                                + ", eye=" + !work.eye.equals(previous.paint.work.eye)
                                + ", visible=" + !current.paint.visible.equals(previous.paint.visible)
                                + ", extent=" + !current.paint.extent.equals(previous.paint.extent)
                                + ", lighting=" + !current.paint.dynamics.lighting.equals(previous.paint.dynamics.lighting)
                                + ", atmosphere=" + !current.paint.dynamics.atmosphere.equals(previous.paint.dynamics.atmosphere)
                                + ", weather=" + !current.paint.dynamics.weather.equals(previous.paint.dynamics.weather)
                                + ", props=" + !Objects.equals(current.paint.dynamics.props, previous.paint.dynamics.props)
                                + ", animation=" + current.paint.dynamics.animationStep
                                    + "/" + previous.paint.dynamics.animationStep + ", sprites=" + scene.visibleSprites
                                + ", child=" + state.childRevision + "/" + previous.childRevision));
                    var geometry = current.view.geometry;
                    scene.target(extent.width(), extent.height());
                    boolean childOnly = previous != null && state.paint.equals(previous.paint)
                            && state.childSource != null && state.childSource == previous.childSource
                            && state.childRevision != previous.childRevision;
                    if (!childOnly) scene.terrainCache.invalidate();
                    long reusedBefore = reusedTerrainFrames;
                    boolean stable = geometry.aperture() != null;
                    scene.terrain(client, encoder, current.view.layers, geometry.target(), geometry.exit(),
                            geometry.eye(), stable ? geometry.target() : geometry.source(),
                            stable ? List.of() : geometry.points(), geometry.textCamera(), null,
                            current.paint.dynamics.nativeParticles());
                    if (childOnly && reusedTerrainFrames > reusedBefore && PIP_VERTICAL_FIXTURE)
                        pipChildUpdateTerrainReuseCalls++;
                    if (child != null) child.copyTo(encoder, scene.target.target());
                    edge.dirty = state;
                    edge.published = ++pipDraws;
                }
                child = current;
                sizes.add(new PipDepth(current.depth, extent.width(), extent.height()));
            }
            if (child != null) child.copyTo(encoder, outerTarget);
            if (changed.length() > 0) pipLastDirty = changed.toString();
            sizes.add(outer);
            pipLastDraw = List.copyOf(sizes.reversed());
            if (PIP_MIXED_FIXTURE || PIP_VERTICAL_FIXTURE) {
                var masks = new ArrayList<PipScreenMask>();
                masks.add(outerMask);
                for (var draw : sorted.reversed()) masks.add(draw.view.clip);
                pipLastMasks = List.copyOf(masks);
            }
        }
    }

    private static final class Active implements AutoCloseable {
        int arrivalReferences;
        boolean detached;
        ClientLevel level;
        final PortalOpening viewer;
        final PortalOpening destination;
        final EndPortalPatch endOpening;
        final SnapshotRegion.EndArrival endArrival;
        final List<List<org.joml.Vector2fc>> endTexels;
        final EndViewTransform endTransform;
        final SectionPos anchor;
        final boolean overworldView;
        final Vec3 localOpeningCenter;
        final AABB endBounds;
        final LinkedHashMap<SectionPos, Resident> resident = new LinkedHashMap<>();
        long residentBytes;
        int gpuResidentCount;
        long geometryRevision;
        long verifiedCoverageRevision = -1;
        Selection verifiedCoverageView;
        boolean lastNativeComplete;
        PreviewMeshProbe.NativeMesher nativeMesher;
        final LinkedHashMap<SectionPos, java.util.concurrent.CompletableFuture<PreviewMeshProbe.NativeMesh>>
                pendingNative = new LinkedHashMap<>();
        final Set<SectionPos> rejectedNative = new java.util.HashSet<>();
        Selection exhaustedNativePlan;
        Selection exhaustedOppositePlan;
        boolean finishedNativePlan;
        Selection oppositeWarmView;
        Selection lastCompleteView;
        Vec3 oppositeEye;
        long lastNearbyMotionNs;
        final Set<SectionPos> rejectedExact = new java.util.HashSet<>();
        Set<SectionPos> selectedNativeSections = Set.of();
        Set<SectionPos> lastNativeSections = Set.of();
        Selection view;
        long lastVisibleNs;
        Selection scanView;
        Selection turnView;
        boolean nearbyStandingTurn;
        Vec3 turnEye;
        Vec3 scanEye;
        Vec3 lastSelectedEye;
        boolean predictiveMargin;
        SectionPos blockingSection;
        boolean confirmedReturn;
        boolean nested;
        PipChain pip;
        Object lastPipPaint = List.of();
        NestedPortalView nestedView;
        CachedPortalRoute.PreparedNested nestedPrepared;
        Active nestedChild;
        long nestedVisibleNs;
        Active lastCompositedNested;
        long lastCompositedNestedRevision;
        List<PreviewTarget.Layer> visible = List.of();
        Set<Identifier> visibleSprites = Set.of();
        final ArrayList<SectionPos> nextVisibleSections = new ArrayList<>();
        final ResidentVisibility.Packed residentVisibility = new ResidentVisibility.Packed();
        List<SectionPos> publishedVisibleSections = List.of();
        boolean geometryChanged;
        final boolean ambientOcclusion = Minecraft.getInstance().options.ambientOcclusion().get();
        final int biomeBlendRadius = Minecraft.getInstance().options.biomeBlendRadius().get();
        boolean cutoutLeaves = Minecraft.getInstance().options.cutoutLeaves().get();
        final ApertureTraversal traversal = new ApertureTraversal();
        final PortalProjectiles projectiles = new PortalProjectiles();
        boolean lastTargetHadProjectile;
        NestedNativeParticles.Frame lastNativeParticleFrame;
        ApertureTraversal.Sample lastTraversal;
        Vec3 lastNetherCamera;
        net.minecraft.client.renderer.block.BlockStateModelSet models;
        PreviewTarget target;
        PipPresented pipPresented;
        PipRenderFrame pendingNetherPip;
        boolean pipManaged;
        PortalCrossingResources.Resource<RenderTarget> pipTargetOwner;
        SnapshotAtmosphere atmosphere = SnapshotAtmosphere.NEUTRAL;
        SnapshotRegion snapshotForDisplay;
        SnapshotBlockLight snapshotLight;
        int lastTerrainRenderDistance = -1;
        SnapshotLighting lighting;
        DestinationVisualEnvironment destinationEnvironment;
        SnapshotWeather lastTargetWeather = SnapshotWeather.DRY;
        SnapshotAtmosphere lastDrawnAtmosphere;
        SnapshotLighting lastDrawnLighting;
        LocalDimensionEnvironment.Reading renderedOverworld;
        SnapshotDecor decor = SnapshotDecor.EMPTY;
        List<PreviewChests.Chest> chests = List.of();
        List<BlockPos> frameCaps = List.of();
        List<PortalFrameCaps.InnerFace> frameInnerFaces = List.of();
        final TerrainFrameCache terrainCache = new TerrainFrameCache();
        final LocalPreviewProps localProps = new LocalPreviewProps();
        LocalPreviewProps.View historicalProps;
        LocalPreviewProps.View lastTargetProps;
        long lastPropsDrawNanos;
        boolean propFailureLogged;
        Matrix4f lastProjection;
        boolean establishedLive;
        Plan plan;

        Active(ClientLevel level, PortalOpening viewer, PortalOpening destination,
               EndPortalPatch endOpening, SnapshotRegion.EndArrival endArrival) {
            this.level = Objects.requireNonNull(level);
            this.viewer = viewer;
            this.destination = destination;
            this.endOpening = endOpening;
            this.endArrival = endArrival;
            this.endTransform = endOpening == null ? null
                    : new EndViewTransform(endOpening, endArrival);
            this.endTexels = endTransform == null ? List.of()
                    : endOpening.tiles().stream().map(endTransform.aperture()::uv).toList();
            this.anchor = SectionPos.of(destination == null ? endArrival.region().destinationAnchor() : destination.corner());
            this.overworldView = destination != null && destination.dimension().equals("minecraft:overworld");
            this.localOpeningCenter = (destination == null ? endArrival.position() : NetherViewTransform.center(destination))
                    .subtract(sectionOrigin(anchor));
            this.endBounds = endOpening == null ? null : endOpening.tiles().stream().map(AABB::new)
                    .reduce(AABB::minmax).orElseThrow();
        }

        void configureSnapshot(Minecraft client, SnapshotRegion region) {
            if (snapshotForDisplay == region) return;
            snapshotForDisplay = region;
            atmosphere = region.atmosphere();
            lighting = region.lighting();
            destinationEnvironment = new DestinationVisualEnvironment(level, region);
            var center = destination != null ? NetherViewTransform.center(destination)
                    : endArrival.position().add(0, 1.6, 0);
            // Start the destination observation while geometry is warming.
            destinationEnvironment.observe(client, center, System.nanoTime());
            decor = region.decor();
            historicalProps = decor.historical();
            chests = PreviewChests.capture(region);
            if (destination != null) frameCaps = PortalFrameCaps.capture(region, destination);
            models = client.getModelManager().getBlockStateModelSet();
        }

        void removeLeafMeshes() {
            // Drain completed buffers without allowing old-setting worker results
            // to enter the resident map after a rapid series of toggles.
            finishPlan();
            for (var it = resident.entrySet().iterator(); it.hasNext(); ) {
                var entry = it.next();
                if (!snapshotForDisplay.hasLeaves(entry.getKey())) continue;
                Resident old = entry.getValue();
                it.remove();
                residentBytes -= old.bytes;
                if (!old.layers.isEmpty()) gpuResidentCount--;
                RenderSystem.queueFencedTask(old::close);
            }
            geometryRevision++;
            geometryChanged = true;
            terrainCache.invalidate();
            blockingSection = null;
        }

        boolean unequal() {
            return viewer != null && (viewer.width() != destination.width() || viewer.height() != destination.height());
        }

        boolean hasTerrain() {
            return gpuResidentCount != 0;
        }

        void append(SectionPos section, PreviewAnimatedSprites.Compiled compiled) {
            var mesh = compiled.mesh();
            long bytes = 0;
            var buffers = new ArrayList<GpuBuffer>();
            var layers = new ArrayList<PreviewTarget.Layer>();
            try {
                for (var layer : ChunkSectionLayer.values()) {
                    var source = mesh.renderedLayers.get(layer);
                    if (source == null || layer.translucent() && mesh.transparencyState == null) continue;
                    var vertices = source.vertexBuffer();
                    bytes += vertices.remaining();
                    var buffer = RenderSystem.getDevice().createBuffer(() -> "Snapshot section " + layer.label(),
                            GpuBuffer.USAGE_VERTEX, vertices);
                    buffers.add(buffer);
                    layers.add(new PreviewTarget.Layer(buffer.slice(), source.drawState().indexCount(),
                            (section.x() - anchor.x()) * 16f,
                            (section.y() - anchor.y()) * 16f, (section.z() - anchor.z()) * 16f,
                            layer.translucent() ? mesh.transparencyState : null, false, layer));
                }
                resident.put(section, new Resident(buffers, layers, compiled.sprites(), bytes));
                residentBytes += bytes;
                if (!layers.isEmpty()) gpuResidentCount++;
                geometryRevision++;
                geometryChanged = true;
            } catch (RuntimeException e) {
                buffers.forEach(GpuBuffer::close);
                throw e;
            }
        }

        List<PreviewTarget.Layer> select(Matrix4f clip, ApertureSectionCull.Bounds bounds, Vec3 eye, int dist,
                                         Vector4f exit) {
            int x = anchor.x() + SectionPos.posToSectionCoord(eye.x);
            int z = anchor.z() + SectionPos.posToSectionCoord(eye.z);
            // Give a moving camera close to the aperture a larger hidden
            // safety margin. The exact draw mask/planes and build budget stay put.
            long now = System.nanoTime();
            double openingDistanceSq = eye.distanceToSqr(localOpeningCenter);
            boolean nearby = openingDistanceSq < 12 * 12;
            boolean displaced = lastSelectedEye != null && lastSelectedEye.distanceToSqr(eye) > 0.005 * 0.005;
            if (nearby && displaced) lastNearbyMotionNs = now;
            boolean movingNearby = nearby && now - lastNearbyMotionNs < MOTION_MARGIN_HOLD_NS;
            lastSelectedEye = eye;
            boolean previousMargin = predictiveMargin;
            predictiveMargin = movingNearby;
            boolean changed = view == null || !view.sameView(clip, bounds, x, z, dist, exit)
                    || previousMargin != movingNearby;
            lastVisibleNs = System.nanoTime();
            if (!changed && !geometryChanged) return visible;
            if (changed) {
                float warmMargin = movingNearby ? OVERWORLD_MOVING_WARM_MARGIN : OVERWORLD_WARM_MARGIN;
                view = new Selection(clip, bounds, x, z, dist, new Vector4f(exit),
                        ApertureSectionCull.compile(clip, bounds, exit),
                        ApertureSectionCull.compile(clip, bounds.expand(FIRST_WARM_MARGIN), exit),
                        ApertureSectionCull.compile(clip, bounds.expand(warmMargin), exit));
                // Per-frame exact culling does not restart the background cursor. Rescan
                // on a material movement/turn, not on ordinary bobbing every frame.
                if (scanView == null || scanEye.distanceToSqr(eye) > STREAM_REPRIORITIZE_SQ
                        || scanView.chunkX != x || scanView.chunkZ != z || scanView.distance != dist
                        || !scanView.exit.equals(exit) || previousMargin != movingNearby
                        || turned(scanView.clip, clip, 0.04f)
                        || Math.abs(scanView.bounds.left() - bounds.left()) > 0.08f
                        || Math.abs(scanView.bounds.right() - bounds.right()) > 0.08f
                        || Math.abs(scanView.bounds.bottom() - bounds.bottom()) > 0.08f
                        || Math.abs(scanView.bounds.top() - bounds.top()) > 0.08f) {
                    scanView = view;
                    scanEye = eye;
                    rejectedNative.clear();
                    rejectedExact.clear();
                }
            }
            return refreshResidentLayers();
        }

        // Uploads must not resample a duplicate camera pose: that would turn the
        // wider moving margin back off within the same rendered frame.
        List<PreviewTarget.Layer> refreshResidentLayers() {
            nextVisibleSections.clear();
            residentVisibility.collect(resident.keySet(), nextVisibleSections, anchor,
                    view.chunkX, view.chunkZ, view.distance, view.visiblePlanes, geometryRevision);
            // Small camera moves still run exact culling and redraw at their
            // real pose. Only the immutable layer/sprite selection is reused,
            // never framebuffer pixels or a margin-expanded selection.
            if (!geometryChanged && nextVisibleSections.equals(publishedVisibleSections)) {
                reusedSelectionPayloads++;
                return visible;
            }
            var selected = new ArrayList<PreviewTarget.Layer>();
            var selectedSections = new LinkedHashSet<SectionPos>();
            var sprites = new LinkedHashSet<Identifier>();
            for (var section : nextVisibleSections) {
                var mesh = resident.get(section);
                selected.addAll(mesh.layers);
                if (!mesh.layers.isEmpty()) selectedSections.add(section);
                sprites.addAll(mesh.sprites);
            }
            publishedVisibleSections = List.copyOf(nextVisibleSections);
            visibleSprites = Set.copyOf(sprites);
            visible = List.copyOf(selected);
            selectedNativeSections = Set.copyOf(selectedSections);
            geometryChanged = false;
            return visible;
        }

        private static boolean turned(Matrix4f before, Matrix4f after, float threshold) {
            // The world-facing W row is unchanged by position and responds to
            // rotations even when a near opening fills the same screen bounds.
            float x = before.m03() - after.m03();
            float y = before.m13() - after.m13();
            float z = before.m23() - after.m23();
            return x * x + y * y + z * z > threshold * threshold;
        }

        void seedLikelyViews(Minecraft client) {
            if (viewer == null || client.player == null || client.gameRenderer.mainCamera() == null) return;
            var camera = client.gameRenderer.mainCamera();
            var projection = camera.getViewRotationProjectionMatrix(new Matrix4f())
                    .mul(camera.getViewRotationMatrix(new Matrix4f()).invert());
            Vec3 eye = client.player.getEyePosition();
            predictTurn(client, eye, projection);
            Vec3 fromCenter = eye.subtract(NetherViewTransform.center(viewer));
            predictOpposite(client, eye, projection, viewer.axis() == Direction.Axis.X ? fromCenter.z : fromCenter.x);
        }

        void predictTurn(Minecraft client, Vec3 sourceEye, org.joml.Matrix4fc projection) {
            if (plan == null || viewer == null) return;
            Vec3 fromCenter = sourceEye.subtract(NetherViewTransform.center(viewer));
            if (fromCenter.lengthSqr() > 32 * 32) {
                turnView = null;
                nearbyStandingTurn = false;
                return;
            }
            var straight = unequal() ? NetherViewTransform.nearStandingTurn(viewer, sourceEye) : null;
            Vec3 futureEye = null;
            if (unequal() && client.player != null && fromCenter.lengthSqr() <= MAX_DISTANCE * MAX_DISTANCE
                    && client.options.getCameraType().isFirstPerson()) {
                // Ahead of an actual axial approach, cover the likely wider standing
                // view at the same horizontal/vertical position, not an upward center aim.
                // Only known prepared geometry ever reaches this scheduler.
                boolean normalZ = viewer.axis() == Direction.Axis.X;
                double offset = normalZ ? fromCenter.z : fromCenter.x;
                Vec3 motion = client.player.getDeltaMovement();
                double normalMotion = normalZ ? motion.z : motion.x;
                double sideMotion = normalZ ? motion.x : motion.z;
                if (Math.abs(offset) > 2 && normalMotion * Math.signum(offset) < -.025
                        && Math.abs(sideMotion) <= Math.abs(normalMotion) * .25) {
                    double advance = Math.copySign(2, offset) - offset;
                    var predictedEye = normalZ ? sourceEye.add(0, 0, advance) : sourceEye.add(advance, 0, 0);
                    var predictedLook = NetherViewTransform.nearStandingTurn(viewer, predictedEye);
                    if (predictedLook != null) {
                        futureEye = predictedEye;
                        straight = predictedLook;
                    }
                }
            }
            Vec3 forecastEye = futureEye == null ? sourceEye : futureEye;
            if (turnView != null && turnEye != null && forecastEye.distanceToSqr(turnEye) < 0.04
                    && nearbyStandingTurn == (straight != null)) return;
            // A distant aperture projects a small cone that is not useful for
            // the wide frustum we need when arriving near it. Predict a pose on
            // the same side and bearing, then apply the existing strict queue
            // and visibility budgets. Only real camera data ever reaches draw.
            double signed = viewer.axis() == Direction.Axis.X ? fromCenter.z : fromCenter.x;
            nearbyStandingTurn = straight != null;
            if (nearbyStandingTurn) {
                // Center-aim tilts/crops a wide close portal even when a standing turn
                // looks straight through it. Predict that exact, near level frustum.
                turnView = predictFacingOpening(client, forecastEye, projection,
                        forecastEye.subtract(NetherViewTransform.center(viewer)), straight);
            } else if (fromCenter.lengthSqr() > MAX_DISTANCE * MAX_DISTANCE && Math.abs(signed) > 6) {
                var approaching = fromCenter.scale(6 / Math.abs(signed));
                turnView = predictFacingOpening(client,
                        NetherViewTransform.center(viewer).add(approaching), projection, approaching);
            } else {
                turnView = predictFacingOpening(client, sourceEye, projection, fromCenter);
            }
            turnEye = forecastEye;
        }

        void predictOpposite(Minecraft client, Vec3 eye, org.joml.Matrix4fc projection, double signed) {
            Vec3 center = NetherViewTransform.center(viewer);
            if (eye.distanceToSqr(center) > 12 * 12) {
                oppositeWarmView = null;
                oppositeEye = null;
                return;
            }
            if (oppositeEye != null && oppositeEye.distanceToSqr(eye) < 0.25) return;
            boolean normalZ = viewer.axis() == Direction.Axis.X;
            // Mirror a nearby standing pose, not the thin in-portal camera.
            double offset = signed + Math.copySign(Math.max(1.6, Math.abs(signed)), signed);
            Vec3 across = normalZ ? eye.add(0, 0, -offset) : eye.add(-offset, 0, 0);
            oppositeWarmView = predictFacingOpening(client, across, projection, across.subtract(center));
            oppositeEye = eye;
        }

        private Selection predictFacingOpening(Minecraft client, Vec3 sourceEye, org.joml.Matrix4fc projection, Vec3 fromCenter) {
            return predictFacingOpening(client, sourceEye, projection, fromCenter, fromCenter.reverse().normalize());
        }

        private Selection predictFacingOpening(Minecraft client, Vec3 sourceEye, org.joml.Matrix4fc projection,
                                               Vec3 fromCenter, Vec3 direction) {
            boolean normalZ = viewer.axis() == Direction.Axis.X;
            double signed = normalZ ? fromCenter.z : fromCenter.x;
            if (Math.abs(signed) < 0.3) return null; // avoid ambiguous side inside film
            double sign = Math.copySign(1, signed);
            var source = new Matrix4f(projection).lookAt(0, 0, 0,
                    (float) direction.x, (float) direction.y, (float) direction.z, 0, 1, 0);
            var mapping = new NetherViewTransform(viewer, destination);
            var eye = mapping.mapPoint(sourceEye).subtract(sectionOrigin(anchor));
            var clip = mapping.orientForTarget(source).translate((float) -eye.x, (float) -eye.y, (float) -eye.z);
            var normal = mapping.mapVector(normalZ ? new Vec3(0, 0, -sign) : new Vec3(-sign, 0, 0));
            var exit = new Vector4f((float) normal.x, 0, (float) normal.z,
                    (float) (-normal.dot(localOpeningCenter) - (unequal() ? 0.15 : 0.001)));
            var points = maskFaces(viewer, sourceEye, signed, sign).stream().flatMap(List::stream).toList();
            var bounds = ApertureSectionCull.fromMask(source, points);
            // This selection never reaches the draw path. Its wider aperture only
            // chooses cached sections to build using the normal tick/mesh budget.
            return new Selection(clip, bounds, anchor.x() + SectionPos.posToSectionCoord(eye.x),
                    anchor.z() + SectionPos.posToSectionCoord(eye.z), client.options.getEffectiveRenderDistance(),
                    exit, ApertureSectionCull.compile(clip, bounds, exit),
                    ApertureSectionCull.compile(clip, bounds.expand(FIRST_WARM_MARGIN), exit),
                    ApertureSectionCull.compile(clip, bounds.expand(OVERWORLD_MOVING_WARM_MARGIN), exit));
        }

        private boolean hasLandingForeground(Matrix4f clip, ApertureSectionCull.Bounds bounds, Vec3 eye,
                                             int distance, Vector4f exit) {
            if (plan == null) return true;
            var planes = ApertureSectionCull.compile(clip, bounds, exit);
            var landingView = new Selection(clip, bounds,
                    anchor.x() + SectionPos.posToSectionCoord(eye.x),
                    anchor.z() + SectionPos.posToSectionCoord(eye.z), distance, exit, planes, planes, planes);
            // Only known saved sections in the immediate landing frustum can
            // veto the freeze. Never look up or force-load distant world chunks.
            for (SectionPos section : plan.candidates) {
                if (resident.containsKey(section)) continue;
                Vec3 offset = sectionOrigin(section).subtract(sectionOrigin(anchor)).subtract(eye);
                double dx = Math.max(0, Math.max(offset.x, -offset.x - 16));
                double dy = Math.max(0, Math.max(offset.y, -offset.y - 16));
                double dz = Math.max(0, Math.max(offset.z, -offset.z - 16));
                if (dx * dx + dy * dy + dz * dz <= 24 * 24 && landingView.includes(anchor, section, false)) {
                    return false;
                }
            }
            return true;
        }

        private List<SectionPos> visibleMissingSections() {
            if (plan == null || view == null) return List.of();
            var missing = new ArrayList<SectionPos>();
            for (SectionPos section : plan.candidates) {
                if (!resident.containsKey(section) && view.includes(anchor, section, false)) missing.add(section);
            }
            return missing;
        }

        private boolean hasCompleteNativeAperture() {
            if (plan == null) return lastNativeComplete = true;
            if (verifiedCoverageView == view && verifiedCoverageRevision == geometryRevision) {
                if (!lastNativeComplete) pendingCoverageFrames++;
                return lastNativeComplete;
            }
            verifiedCoverageView = view;
            verifiedCoverageRevision = geometryRevision;
            // Keep the proof tied to the exact draw frustum and revision; a
            // completed earlier pose must not release a newly exposed sky hole.
            if (blockingSection == null || resident.containsKey(blockingSection)
                    || !view.includes(anchor, blockingSection, false)) {
                blockingSection = null;
                for (SectionPos section : plan.candidates) {
                    if (!resident.containsKey(section) && view.includes(anchor, section, false)) {
                        blockingSection = section;
                        break;
                    }
                }
            }
            lastNativeComplete = blockingSection == null;
            if (!lastNativeComplete) pendingCoverageFrames++;
            return lastNativeComplete;
        }

        boolean readyToComposite() {
            return hasCompleteNativeAperture();
        }

        // Preparation runs off the render thread. Submit visible sections first,
        // then the hidden margin and nearby geometry on either face, including when
        // the player is rounding the frame and the old aperture is off-screen.
        void pumpNative() {
            if (nativeMesher == null || plan == null) return;
            long deadline = System.nanoTime() + (nested ? 300_000L : NATIVE_UPLOAD_BUDGET_NS);
            var ready = pendingNative.entrySet().iterator();
            while (ready.hasNext() && System.nanoTime() < deadline) {
                var entry = ready.next();
                if (!entry.getValue().isDone()) continue;
                SectionPos section = entry.getKey();
                var future = entry.getValue();
                ready.remove();
                try (var mesh = future.join()) {
                    PreviewTiming.sectionDuration(mesh.compileNanos());
                    if (reserveNative(section, mesh.compiled())) append(section, mesh.compiled());
                    else {
                        rejectedNative.add(section);
                        if (turnView == null && view != null && view.includes(anchor, section, false))
                            rejectedExact.add(section);
                    }
                }
            }
            int inFlightLimit = nested ? 2 : NATIVE_IN_FLIGHT;
            int speculativeLimit = nested ? 1 : NATIVE_SPECULATIVE_IN_FLIGHT;
            if (pendingNative.size() >= inFlightLimit) return;
            // A confirmed arrival's predicted look-back is more useful than
            // optional margin jobs, but still never eligible for compositing.
            // A nearby standing turn with exact cached geometry can use the already
            // reserved top-level visible slots, but never grows the in-flight cap.
            boolean urgentTurn = !nested && (nearbyStandingTurn || confirmedReturn && !establishedLive);
            var exact = turnView == null ? view : urgentTurn ? turnView : null;
            var priority = turnView == null ? scanView : turnView;
            // The exact current aperture gets first use of freed buffers; speculative
            // scanning cannot force newly visible sections to wait behind a new batch.
            if (exact != null && (verifiedCoverageView != exact || !lastNativeComplete
                    || verifiedCoverageRevision != geometryRevision)) {
                for (SectionPos section : plan.candidates) {
                    if (resident.containsKey(section) || pendingNative.containsKey(section)
                            || (turnView != null ? rejectedNative : rejectedExact).contains(section)
                            || !exact.includes(anchor, section, false)) continue;
                    var nativeJob = nativeMesher.submit(section);
                    if (nativeJob == null) return;
                    pendingNative.put(section, nativeJob);
                    if (pendingNative.size() >= inFlightLimit) return;
                }
            }
            if (pendingNative.size() >= speculativeLimit
                    || finishedNativePlan && exhaustedNativePlan == priority && exhaustedOppositePlan == oppositeWarmView) return;
            finishedNativePlan = false;
            // Exact predicted apertures win over their hidden guard rings and
            // distance alone. A far section in the likely opposite view must
            // not wait behind an entire halo of disjoint, nearer sections.
            // Deduplicate through pending/resident and keep the existing budgets.
            for (int pass = 0; pass < 7; pass++) {
                if ((pass == 0 || pass == 2 || pass == 4) && priority == null
                        || (pass == 1 || pass == 3 || pass == 5) && oppositeWarmView == null) continue;
                for (SectionPos section : plan.candidates) {
                    candidateChecks++;
                    if (resident.containsKey(section) || pendingNative.containsKey(section) || rejectedNative.contains(section))
                        continue;
                    boolean wanted = switch (pass) {
                        case 0 -> priority != null && priority.includes(anchor, section, false);
                        case 1 -> oppositeWarmView != null && oppositeWarmView.includes(anchor, section, false);
                        case 2 -> priority != null && priority.includesFirstWarm(anchor, section);
                        case 3 -> oppositeWarmView != null && oppositeWarmView.includesFirstWarm(anchor, section);
                        case 4 -> priority != null && priority.includes(anchor, section, true);
                        case 5 -> oppositeWarmView != null && oppositeWarmView.includes(anchor, section, true);
                        default -> nearEitherFace(section);
                    };
                    if (!wanted) continue;
                    var submitted = nativeMesher.submit(section);
                    if (submitted == null) return;
                    pendingNative.put(section, submitted);
                    if (pendingNative.size() >= speculativeLimit) return;
                }
            }
            exhaustedNativePlan = priority;
            exhaustedOppositePlan = oppositeWarmView;
            finishedNativePlan = true;
        }

        private boolean nearEitherFace(SectionPos section) {
            return Math.abs(anchor.x() - section.x()) <= NATIVE_NEAR_WARM_RADIUS
                    && Math.abs(anchor.y() - section.y()) <= 2
                    && Math.abs(anchor.z() - section.z()) <= NATIVE_NEAR_WARM_RADIUS;
        }

        private boolean reserveNative(SectionPos section, PreviewAnimatedSprites.Compiled candidate) {
            long bytes = 0;
            for (var layer : ChunkSectionLayer.values()) {
                var mesh = candidate.mesh().renderedLayers.get(layer);
                if (mesh != null && (!layer.translucent() || candidate.mesh().transparencyState != null))
                    bytes += mesh.vertexBuffer().remaining();
            }
            if (bytes == 0) return true;
            var priority = turnView == null ? view : turnView;
            boolean visibleNow = priority != null && priority.includes(anchor, section, false);
            int sectionLimit = nested ? NESTED_MAX_SECTIONS : MAX_NATIVE_SECTIONS;
            long byteLimit = nested ? NESTED_MAX_BYTES : MAX_NATIVE_BYTES;
            while (gpuResidentCount >= sectionLimit || residentBytes + bytes > byteLimit) {
                SectionPos victim = null;
                for (var entry : resident.entrySet()) {
                    SectionPos available = entry.getKey();
                    if (entry.getValue().layers.isEmpty() || available.equals(anchor)
                            || priority != null && priority.includes(anchor, available, false)
                            || !visibleNow && lastCompleteView != null
                                && lastCompleteView.includes(anchor, available, true)
                            || !visibleNow && oppositeWarmView != null
                                && oppositeWarmView.includesFirstWarm(anchor, available)) continue;
                    if (priority == null || !priority.includes(anchor, available, true)) {
                        if (visibleNow || !nearEitherFace(available)) { victim = available; break; }
                    }
                    if (visibleNow && victim == null) victim = available;
                }
                if (victim == null) return false;
                Resident removed = resident.remove(victim);
                residentBytes -= removed.bytes;
                gpuResidentCount--;
                geometryRevision++;
                geometryChanged = true;
                RenderSystem.queueFencedTask(removed::close);
            }
            return true;
        }

        void finishPlan() {
            plan = null;
            // Completed results carry a privately leased CPU buffer, even if a
            // portal vanished while work was in progress.
            pendingNative.values().forEach(future -> future.thenAccept(PreviewMeshProbe.NativeMesh::close));
            pendingNative.clear();
            rejectedNative.clear();
            rejectedExact.clear();
            finishedNativePlan = false;
            exhaustedNativePlan = null;
            exhaustedOppositePlan = null;
            lastCompleteView = null;
            nativeMesher = null;
        }

        void tickProps(Minecraft client) {
            var destinationDimension = destination != null ? destination.dimension()
                    : endArrival.region().destinationDimension();
            var position = destination != null ? NetherViewTransform.center(destination) : endArrival.position();
            localProps.tick(client, destinationDimension, position);
        }

        LocalPreviewProps.View propsForRender() {
            var local = localProps.view();
            return local == null ? historicalProps : local;
        }

        void drawProps(Minecraft client, com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                       Vec3 eye, Matrix4f clip, Vector4f plane, LocalPreviewProps.View props,
                       TextCameraAngles textCamera) {
            Vec3 origin = sectionOrigin(anchor);
            if (props == null) {
                dropDraws += PreviewDrops.draw(client, encoder, target.target(), decor, origin, eye, clip, plane);
                return;
            }
            try {
                dropDraws += NativePreviewProps.draw(client, encoder, target.target(), props, origin, eye, clip, plane,
                        snapshotForDisplay.cardinalLightType() == net.minecraft.world.level.CardinalLighting.Type.NETHER,
                        target.lightmap(client), textCamera.yaw(), textCamera.pitch());
                PortalTexts.drawDetached(client, encoder, target.target(), clip, plane, origin, eye,
                        target.lightmap(client), props.texts(), textCamera);
            } catch (RuntimeException failure) {
                // A broken or unsupported prop must never turn off the aperture.
                if (!propFailureLogged) {
                    LoggerFactory.getLogger("client_side_portals").warn("Detached prop rendering unavailable", failure);
                    propFailureLogged = true;
                }
            }
        }

        private LocalDimensionEnvironment.Reading observeOverworld(Minecraft client, Vec3 localEye, long now) {
            return destinationEnvironment == null ? null
                    : destinationEnvironment.observe(client, localEye.add(sectionOrigin(anchor)), now);
        }

        private SnapshotAtmosphere terrainAtmosphere(Minecraft client, Vec3 localEye,
                                                      LocalDimensionEnvironment.Reading clock) {
            return destinationEnvironment == null ? atmosphere
                    : destinationEnvironment.atmosphere(client, localEye.add(sectionOrigin(anchor)), clock);
        }

        private SnapshotWeather weatherFor(Minecraft client) {
            return destinationEnvironment == null ? SnapshotWeather.DRY : destinationEnvironment.weather(client);
        }

        int drawWeather(Minecraft client, com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                        SnapshotAtmosphere atmosphere, Vec3 eye, Matrix4f clip, Vector4f plane,
                        PortalRasterWindow window, long now) {
            return drawWeather(client, encoder, atmosphere, eye, clip, plane, window, now, null);
        }

        private int drawWeather(Minecraft client, com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                        SnapshotAtmosphere atmosphere, Vec3 eye, Matrix4f clip, Vector4f plane,
                        PortalRasterWindow window, long now, PortalWeather.Timing matchingTime) {
            var weather = weatherFor(client);
            if (!weather.wet()) return 0;
            return PortalWeather.draw(client, encoder, target, weather, atmosphere,
                    sectionOrigin(anchor), eye, clip, plane, window, now, matchingTime);
        }

        void terrain(Minecraft client, com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                     List<PreviewTarget.Layer> layers, Matrix4f clip, Vector4f plane, Vec3 eye,
                     Matrix4f sourceClip, List<? extends Vector3fc> mask, TextCameraAngles textCamera) {
            terrain(client, encoder, layers, clip, plane, eye, sourceClip, mask, textCamera, null);
        }

        void terrain(Minecraft client, com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                     List<PreviewTarget.Layer> layers, Matrix4f clip, Vector4f plane, Vec3 eye,
                     Matrix4f sourceClip, List<? extends Vector3fc> mask, TextCameraAngles textCamera,
                     PipRenderFrame endGraph) {
            terrain(client, encoder, layers, clip, plane, eye, sourceClip, mask, textCamera, endGraph, null);
        }

        void terrain(Minecraft client, com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                     List<PreviewTarget.Layer> layers, Matrix4f clip, Vector4f plane, Vec3 eye,
                     Matrix4f sourceClip, List<? extends Vector3fc> mask, TextCameraAngles textCamera,
                     PipRenderFrame endGraph, NestedNativeParticles.Frame nativeParticleFrame) {
            PreviewAnimatedSprites.markActive(client, visibleSprites);
            long now = System.nanoTime();
            var window = PortalRasterWindow.fromMask(sourceClip, mask, target.target().width, target.target().height);
            boolean movingProjectile = projectiles.animating(now);
            var props = propsForRender();
            boolean present = hasProps(props);
            boolean propsChanged = (present || hasProps(lastTargetProps)) && !Objects.equals(props, lastTargetProps);
            // On a stationary camera, refresh animated props at up to 30 Hz. Movement
            // always reprojects at full frame rate, and appearance/removal is immediate.
            boolean propsFrameDue = present && now - lastPropsDrawNanos >= 33_333_333L;
            int renderDistance = client.options.getEffectiveRenderDistance();
            var clock = observeOverworld(client, eye, now);
            // Snapshot coverage controls when terrain is shown, never the destination fog.
            var drawAtmosphere = terrainAtmosphere(client, eye, clock);
            var drawLighting = clock == null ? lighting : clock.lighting();
            var weather = weatherFor(client);
            PipRenderFrame pipFrame = endGraph;
            boolean netherFixture = PortalSettings.nestedPortalPreviews()
                    && (PIP_VERTICAL_FIXTURE || normalPipRoute(client, this))
                    && !nested && viewer != null && nestedHandoff == null
                    && snapshotForDisplay != null && !mask.isEmpty();
            if (netherFixture) {
                if (pip == null) pip = new PipChain(false);
                pipFrame = pip.prepare(client, this, clip, plane, eye, sourceClip, mask, textCamera, now);
            }
            if (PIP_NETHER_HANDOFF_FIXTURE && !nested && viewer != null) pendingNetherPip = pipFrame;
            var pipPaint = pipFrame == null ? List.of() : pipFrame.signature();
            var child = netherFixture || !nested && endOpening != null && (PIP_END_ROOT_FIXTURE || normalPipRoute(client, this))
                    ? null : nestedDraw(client, clip, plane, eye, sourceClip, mask, textCamera, now);
            boolean sameNested = child == null ? lastCompositedNested == null
                    : child.scene() == lastCompositedNested && child.scene().geometryRevision == lastCompositedNestedRevision;
            boolean nativeParticlesChanged = nativeParticleFrame != lastNativeParticleFrame;
            if (sameNested && lastPipPaint.equals(pipPaint) && !movingProjectile && !lastTargetHadProjectile && weather == lastTargetWeather
                    && !nativeParticlesChanged
                    && !propsFrameDue && !propsChanged
                    && renderDistance == lastTerrainRenderDistance
                    && Objects.equals(drawAtmosphere, lastDrawnAtmosphere)
                    && Objects.equals(drawLighting, lastDrawnLighting)
                    && terrainCache.usable(clip, plane, layers, window, now)) {
                reusedTerrainFrames++;
                return;
            }
            long record = PreviewTiming.start();
            target.setLighting(drawLighting);
            List<PreviewTarget.Layer> drawLayers = layers;
            if (!frameInnerFaces.isEmpty()) {
                float travel = destination.axis() == Direction.Axis.X ? plane.z : plane.x;
                var strip = PortalFrameCaps.bridgeDepth(travel, (float) (PORTAL_FACE + PORTAL_DEPTH_BIAS), 0.001f);
                var bridge = PortalFrameCaps.bridge(client, encoder, destination, frameInnerFaces, sectionOrigin(anchor), strip);
                if (bridge != null) {
                    drawLayers = new ArrayList<>(layers);
                    drawLayers.add(bridge);
                }
            }
            target.drawUploaded(client, encoder, drawLayers, clip, plane, eye, window, drawAtmosphere);
            if (nativeParticleFrame != null && nativeParticleFrame.visible())
                NestedNativeParticles.draw(client, encoder, target.target(), nativeParticleFrame);
            lastCompositedNested = null;
            lastPipPaint = List.of();
            if (pipFrame != null) {
                pipFrame.draw(client, encoder, target.target());
                lastPipPaint = pipPaint;
            }
            if (child != null) {
                try {
                    child.draw(client, encoder, target.target());
                    lastCompositedNested = child.scene();
                    lastCompositedNestedRevision = child.scene().geometryRevision;
                } catch (RuntimeException failure) {
                    LoggerFactory.getLogger("client_side_portals").debug("Nested preview render unavailable", failure);
                    discardNested();
                }
            }
            lastTerrainRenderDistance = renderDistance;
            lastDrawnAtmosphere = drawAtmosphere;
            lastDrawnLighting = drawLighting;
            renderedOverworld = clock;
            PreviewTiming.terrain(record);
            long decorations = PreviewTiming.start();
            drawProps(client, encoder, eye, clip, plane, props, textCamera);
            lastTargetProps = props;
            lastPropsDrawNanos = now;
            PreviewChests.draw(client, encoder, target, chests, sectionOrigin(anchor), eye, clip, plane, snapshotLight,
                    snapshotForDisplay.cardinalLightType() == net.minecraft.world.level.CardinalLighting.Type.NETHER,
                    drawAtmosphere);
            if (destination != null && unequal()) {
                // A size mismatch still exposes the cross-section of the other frame.
                double edgeOffset = (plane.x + plane.z) * 0.173;
                Vec3 localOrigin = sectionOrigin(anchor);
                PortalFrameCaps.draw(client, encoder, target.target(), destination, frameCaps, localOrigin, clip, plane,
                        edgeOffset);
                PortalSeam.draw(encoder, target.target(), clip, destination, localOrigin,
                        edgeOffset - (plane.x + plane.z) * 0.002, 0, true);
            }
            if (movingProjectile) projectiles.draw(client, encoder, target.target(), sectionOrigin(anchor), eye,
                    clip, plane, now, snapshotLight,
                    snapshotForDisplay.cardinalLightType() == net.minecraft.world.level.CardinalLighting.Type.NETHER,
                    target.lightmap(client));
            lastTargetHadProjectile = movingProjectile;
            lastNativeParticleFrame = nativeParticleFrame;
            lastTargetWeather = weather;
            if (weather.wet())
                drawWeather(client, encoder, drawAtmosphere, eye, clip, plane, window, now);
            PreviewTiming.decor(decorations);
            terrainCache.capture(clip, plane, layers, window, now);
        }

        private record NestedDraw(Active scene, NestedPortalView.Geometry view, List<PreviewTarget.Layer> layers) {
            void draw(Minecraft client, com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                      com.mojang.blaze3d.pipeline.RenderTarget parent) {
                var aperture = view.aperture();
                // All phases choose the same render-target dimensions. An End parent
                // uses a smaller UV canvas, but its child must not resize at the crossing.
                var viewport = client.gameRenderer.mainRenderTarget();
                int width = viewport == null ? parent.width : viewport.width;
                int height = viewport == null ? parent.height : viewport.height;
                if (aperture == null) {
                    scene.target(width, height);
                    scene.terrain(client, encoder, layers, view.target(), view.exit(), view.eye(), view.source(),
                            view.points(), view.textCamera());
                    DetachedPortalRenderer.compose(encoder, PortalDrawRequest.screen(scene.target.target(), parent,
                            view.source(), view.quads(), 0));
                } else {
                    scene.target(aperture.width(width, height), aperture.height(width, height));
                    scene.terrain(client, encoder, layers, view.target(), view.exit(), view.eye(), view.target(),
                            List.of(), view.textCamera());
                    DetachedPortalRenderer.compose(encoder, PortalDrawRequest.stable(scene.target.target(), parent,
                            view.source(), view.quads(), view.apertureUvs()));
                }
                nestedCompositeFrames++;
            }
        }

        private NestedDraw nestedDraw(Minecraft client, Matrix4f clip, Vector4f plane, Vec3 eye,
                                      Matrix4f sourceClip, List<? extends Vector3fc> mask, TextCameraAngles textCamera, long now) {
            if (nested || nestedHandoff != null || snapshotForDisplay == null
                    || !com.versyi.clientsideportals.config.PortalSettings.nestedPortalPreviews()) {
                discardNested();
                return null;
            }
            var scope = PortalCacheScope.current(client);
            if (scope == null) {
                discardNested();
                return null;
            }
            if (nestedView == null) nestedView = new NestedPortalView();
            var bounds = ApertureSectionCull.fromVisibleNetherMask(sourceClip, mask);
            var origin = sectionOrigin(anchor);
            var choice = nestedView.find(snapshotForDisplay, destination, origin, eye, clip, plane, bounds, now);
            // Invalidate resources when the link/scope changed, but retain an offscreen
            // scene until a new, different sighting supersedes it.
            if (choice == null) return null;
            if (nestedView.setRequest(scope, snapshotForDisplay, choice, now)
                    || nestedChild != null && nestedChild.cutoutLeaves != cutoutLeaves) closeNestedChild();
            if (nestedChild == null) {
                nestedView.start(now);
                var prepared = nestedView.takeReady(now);
                if (prepared == null || reversesParent(prepared)) return null;
                var scene = new Active(level, prepared.nether(), prepared.region().destination(), prepared.end(), prepared.arrival());
                scene.nested = true;
                try {
                    queueNearby(scene, client, prepared.region(), prepared.light());
                    nestedChild = scene;
                    nestedPrepared = prepared;
                    nestedSceneLoads++;
                } catch (RuntimeException unavailable) {
                    scene.close();
                    return null;
                }
            }
            var scene = nestedChild;
            var geometry = NestedPortalView.geometry(nestedPrepared, origin, scene.anchor, eye, clip, plane, bounds, textCamera,
                    client.options.fov().get(), client.options.getEffectiveRenderDistance() * 64f);
            if (geometry == null || scene.plan == null) return null;
            nestedVisibleNs = now;
            var layers = scene.select(geometry.target(), geometry.bounds(), geometry.eye(),
                    client.options.getEffectiveRenderDistance(), geometry.exit());
            if (layers.isEmpty() || !scene.nestedReady()) return null;
            return new NestedDraw(scene, geometry, layers);
        }

        private boolean reversesParent(CachedPortalRoute.PreparedNested child) {
            if (viewer != null && viewer.equals(child.region().destination())) return true;
            return endOpening != null && child.arrival() != null
                    && endOpening.dimension().equals(child.region().destinationDimension())
                    && EndViewTransform.center(endOpening).distanceToSqr(child.arrival().position()) <= 16;
        }

        private boolean nestedReady() {
            int count = 0;
            for (var section : plan.candidates) {
                if (!view.includes(anchor, section, false)) continue;
                if (++count > NESTED_MAX_SECTIONS || !resident.containsKey(section)) return false;
            }
            return count != 0;
        }

        private void pumpNested() {
            if (nestedChild == null || System.nanoTime() - nestedVisibleNs >= 200_000_000L) return;
            try {
                nestedChild.pumpNative();
            } catch (RuntimeException failure) {
                LoggerFactory.getLogger("client_side_portals").debug("Nested preview preparation unavailable", failure);
                discardNested();
            }
        }

        private void closeNestedChild() {
            if (nestedChild != null) RenderSystem.queueFencedTask(nestedChild::close);
            nestedChild = null;
            nestedPrepared = null;
        }

        private void discardNested() {
            if (nestedView != null) nestedView.discard();
            nestedView = null;
            closeNestedChild();
        }

        private static boolean hasProps(LocalPreviewProps.View props) {
            return props != null && (!props.items().isEmpty() || !props.boats().isEmpty()
                    || !props.fallingBlocks().isEmpty() || !props.primedTnts().isEmpty()
                    || !props.paintings().isEmpty() || !props.experienceOrbs().isEmpty()
                    || !props.lightnings().isEmpty() || !props.generic().isEmpty()
                    || !props.texts().isEmpty());
        }

        void target(int width, int height) {
            // Match the host render target pixel for pixel (including Retina).
            // PortalRasterWindow limits raster work, not the texture's resolution.
            int w = Math.max(1, width);
            int h = Math.max(1, height);
            if (target != null && target.target().width == w && target.target().height == h) return;
            if (pipTargetOwner != null) pipTargetOwner.retire();
            else if (target != null) {
                PreviewTarget old = target;
                RenderSystem.queueFencedTask(old::close);
            }
            target = new PreviewTarget(w, h, lighting);
            if (pipManaged) {
                PreviewTarget owned = target;
                pipTargetOwner = new PortalCrossingResources.Resource<>(owned.target(), RenderSystem::queueFencedTask, () -> {
                    if (trackedPipRetirement.remove(owned.target())) pipSharpenOldRetired++;
                    owned.close();
                });
            }
            terrainCache.invalidate();
        }

        @Override public void close() {
            discardNested();
            if (pip != null) { pip.closeTail(0); pip.clearBranches(); }
            finishPlan();
            resident.values().forEach(Resident::close);
            if (pipTargetOwner != null) pipTargetOwner.retire();
            else if (target != null) target.close();
        }
    }
}
