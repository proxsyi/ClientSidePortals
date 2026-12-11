package com.versyi.clientsideportals.transition;

import com.mojang.blaze3d.pipeline.RenderTarget;
import org.slf4j.LoggerFactory;
import com.versyi.clientsideportals.config.PortalSettings;
import com.versyi.clientsideportals.snapshot.HostProjection;
import com.versyi.clientsideportals.snapshot.PreviewMeshProbe;
import net.minecraft.world.phys.Vec3;
import com.versyi.clientsideportals.snapshot.NetherLanding;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.Level;

/** Developer-only destination view; never changes the server teleport or collision state. */
public final class PortalTransitions {
    private static final long TIMED_PEEL_NS = 220_000_000L;
    private static final long DISSOLVE_NS = 480_000_000L;
    private static final long TIMEOUT_NS = 30_000_000_000L;
    private static final long LOADING_TEXT_NS = 1_000_000_000L;
    private static final long STATUS_GRACE_NS = 350_000_000L;
    private static final long SCENE_QUIET_NS = 180_000_000L;
    private static final long ARRIVAL_HOLD_LIMIT_NS = 2_500_000_000L;
    private static final int PIXELS_X = 26;
    private static final int PIXELS_Y = 15;

    private static Crossing crossing;
    private static long completed;
    private static long coverFrames;
    private static long revealFrames;
    private static long sampledFrames;
    private static long frozenRevealFrames;
    private static long frozenCoverFrames;
    private static long rejectedArrivals;
    private static long quietLoadingFrames;
    private static long nativeLoadingTextFrames;
    private static long deferredHudCoverFrames;
    private static long instantCommits;
    private static long instantPreviewCommits;
    private static long instantPreviewFrames;
    private static long instantPreviewBlends;
    private static long instantFallbacks;
    private static long instantReadyReturns;
    private static long instantWaitingForSceneFrames;
    private static long movingSnapshotFrames;
    private static long movingTransformedSnapshotFrames;
    private static long snapshotFrames;
    private static long earlySnapshotInputs;
    private static long endSnapshotCommits;
    private static long endSnapshotFrames;
    private static long endSnapshotBlends;
    private static long nearbyChunkArrivals;
    private static long nearbyBlockArrivals;
    private static long nearbyEntityArrivals;
    private static long survivalNativeFallbacks;
    private static long survivalSnapshotLoadingFrames;
    private static long survivalBackgroundCueFrames;
    private static long survivalPixelFadeFrames;
    private static long survivalTerrainBlendFrames;
    private static SurvivalArrivalTiming lastSurvivalArrival;

    public record SurvivalArrivalTiming(long poseMs, long inputMs, long blendMs, long finishedMs,
                                       boolean overlappedPacketQuiet) {}

    private PortalTransitions() {}

    public static void register() {
        if (!FabricLoader.getInstance().isDevelopmentEnvironment()) return;
        ArrivalOverlay.register();
        LevelRenderEvents.END_MAIN.register(context -> {
            var client = Minecraft.getInstance();
            Crossing state = crossing;
            if (state == null || state.destination != client.level) return;
            state.frame = null;
            var camera = context.levelState().cameraRenderState;
            if (camera == null || !camera.initialized || camera.blockPos == null || client.player == null) return;
            if (state.snapshot != null && state.confirmed && camera.isFirstPerson && !camera.isPanoramicMode) {
                try {
                    // GameRenderer applies native view bob and screen effects after extracting the raw camera
                    // projection. Match the live render during the overlap rather than doubling its edges.
                    var projection = HostProjection.copyEffective(camera.projectionMatrix);
                    state.frame = state.snapshot.draw(client, camera.pos, camera.yRot, camera.xRot, projection,
                            ArrivalSkyFrame.matching(client, camera, context.levelState().skyRenderState));
                    if (state.frame != null) {
                        closeSourceBridge(state);
                        snapshotFrames++;
                        if (state.endRoute) endSnapshotFrames++;
                        if (state.lastSnapshotEye != null && state.lastSnapshotEye.distanceToSqr(camera.pos) > 1e-6) {
                            movingSnapshotFrames++;
                            if (!projection.equals(camera.projectionMatrix, 1e-6f))
                                movingTransformedSnapshotFrames++;
                        }
                        state.lastSnapshotEye = camera.pos;
                    } else {
                        replace(null);
                        return;
                    }
                } catch (RuntimeException failure) {
                    LoggerFactory.getLogger("client_side_portals").debug("Could not render snapshot arrival", failure);
                    replace(null);
                    return;
                }
            }
            if (state.ready != 0 || client.gui.screen() instanceof LevelLoadingScreen) return;
            // Native loading can time out before a section compiles. Keep observing the renderer;
            // never delay the transfer itself or reopen Minecraft's loading screen.
            boolean withinTerrain = !state.destination.isOutsideBuildHeight(camera.blockPos.getY())
                    && !client.player.isSpectator() && client.player.isAlive();
            boolean cameraReady = !withinTerrain
                    || client.levelRenderer.isSectionCompiledAndVisible(camera.blockPos, 0L);
            long now = System.nanoTime();
            if (state.instant || state.snapshot != null) {
                if (!readyToReveal(state, client, camera, withinTerrain, cameraReady, now)) return;
            } else if (!cameraReady) return;
            // The End path must never authenticate a camera from a visible
            // frame; only the first actual position packet may approve it.
            if (state.endRoute && !state.confirmed) {
                replace(null);
                return;
            }
            confirmPosition(state, client);
            state.ready = now;
        });
        HudElementRegistry.addFirst(Identifier.fromNamespaceAndPath("client_side_portals", "nether_dissolve"),
                (graphics, delta) -> {
                    var client = Minecraft.getInstance();
                    if (!client.gui.hud.isHidden()) reveal(client, graphics);
                });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            Crossing state = crossing;
            if (state == null) return;
            if (client.level != state.destination || System.nanoTime() - state.committed > TIMEOUT_NS) {
                replace(null);
            } else if (state.snapshot != null && state.ready == 0) {
                if (state.sourceBridge != null && !EndSourceContinuity.usable(state.sourceBridge, client))
                    closeSourceBridge(state);
                try {
                    state.snapshot.warm();
                } catch (RuntimeException failure) {
                    LoggerFactory.getLogger("client_side_portals").debug("Could not prepare snapshot arrival terrain", failure);
                    replace(null);
                }
            }
        });
    }

    /** Retain a validated destination view before the source ClientLevel is detached. */
    public static boolean commitSnapshot(Minecraft client, ClientLevel destination, NetherLanding expected,
                                         boolean instant) {
        return commitSnapshot(client, destination, expected, instant, false, LevelLoadingScreen.Reason.NETHER_PORTAL,
                () -> PreviewMeshProbe.retainArrival(client, destination, expected));
    }

    /** A stock End crossing is instant; use the same held renderer, without the timed Nether peel. */
    public static boolean commitEndSnapshot(Minecraft client, ClientLevel destination, LocalPortalCommit commit) {
        if (commit == null || commit.kind() != LocalPortalCommit.Kind.END || !commit.instant()
                || client.level == null || destination == null) return false;
        // Vanilla uses a Nether loading-screen label if either level is the
        // Nether, even when the witnessed portal block is an End portal.
        var reason = client.level.dimension().equals(Level.NETHER) || destination.dimension().equals(Level.NETHER)
                ? LevelLoadingScreen.Reason.NETHER_PORTAL : LevelLoadingScreen.Reason.END_PORTAL;
        boolean accepted = commitSnapshot(client, destination, commit.landing(), true, true, reason,
                () -> PreviewMeshProbe.retainEndArrival(client, destination, commit.entryTile(), commit.landing()));
        if (accepted) crossing.sourceBridge = EndSourceContinuity.capture(client, commit.entryTile());
        return accepted;
    }

    private static boolean commitSnapshot(Minecraft client, ClientLevel destination, NetherLanding expected,
            boolean instant, boolean endRoute, LevelLoadingScreen.Reason reason,
            java.util.function.Supplier<SnapshotArrival> prepare) {
        if (!FabricLoader.getInstance().isDevelopmentEnvironment() || !PortalSettings.snapshotArrival()
                || destination == null || expected == null || !client.hasSingleplayerServer()) return false;
        long committed = System.nanoTime();
        SnapshotArrival snapshot;
        try {
            snapshot = prepare.get();
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger("client_side_portals").debug("Could not retain observed portal arrival", failure);
            return false;
        }
        if (snapshot == null) return false;
        var state = new Crossing(destination, committed, expected, instant, endRoute, reason);
        state.snapshot = snapshot;
        replace(state);
        if (endRoute) endSnapshotCommits++;
        if (instant) {
            instantCommits++;
            instantPreviewCommits++;
        }
        return true;
    }

    public static void useNativeSurvivalArrival(ClientLevel destination) {
        if (!FabricLoader.getInstance().isDevelopmentEnvironment() || destination == null) return;
        survivalNativeFallbacks++;
        replace(null);
    }

    public static void useNativeInstantArrival(ClientLevel destination) {
        if (!FabricLoader.getInstance().isDevelopmentEnvironment() || destination == null) return;
        instantCommits++;
        instantFallbacks++;
        replace(null);
    }

    private static void replace(Crossing following) {
        Crossing previous = crossing;
        crossing = following;
        if (previous != null) {
            closeSourceBridge(previous);
            if (previous.snapshot != null) previous.snapshot.close();
        }
    }

    private static void closeSourceBridge(Crossing state) {
        EndSourceContinuity.retire(state.sourceBridge);
        state.sourceBridge = null;
    }

    public static void closeEndSourcePresentation() {
        if (crossing != null) closeSourceBridge(crossing);
        EndSourceContinuity.rendererClosed();
    }

    public static void noteDrawableEndSource(Minecraft client, RenderTarget host,
                                            java.util.List<net.minecraft.core.BlockPos> tiles) {
        if (crossing == null) EndSourceContinuity.noteDrawable(client, host, tiles);
    }

    private static boolean readyToReveal(Crossing state, Minecraft client, CameraRenderState camera,
                                         boolean withinTerrain, boolean cameraReady, long now) {
        if (state.firstHudFrame == 0) state.firstHudFrame = now;
        // Rendering stability may never settle if a player keeps moving. Neither
        // the countdown nor input/collision waits for this presentation decision.
        if (now - state.firstHudFrame >= ARRIVAL_HOLD_LIMIT_NS) return true;
        var block = camera.blockPos;
        boolean localData = !withinTerrain
                || hasNearbyColumns(state.destination, block.getX() >> 4, block.getZ() >> 4);
        boolean sceneReady = state.confirmed && cameraReady && localData
                && (state.snapshot == null || state.snapshot.canReveal());
        if (!state.instant) {
            // Count the packet quiet interval while native meshes are compiling.
            // A complete native scene is still required; never reveal a clear
            // nearby landing over obviously missing farther visible terrain.
            boolean full = sceneReady && (!withinTerrain || client.levelRenderer.hasRenderedAllSections());
            state.completeSceneFrames = full ? state.completeSceneFrames + 1 : 0;
            state.stillRendering = !full;
            if (state.completeSceneFrames == 1)
                state.overlappedPacketQuiet = now - state.lastNearbyArrival >= SCENE_QUIET_NS;
            if (state.completeSceneFrames >= 2 && now - state.lastNearbyArrival >= SCENE_QUIET_NS) {
                instantReadyReturns++;
                return true;
            }
        } else {
            sceneReady &= !withinTerrain || client.levelRenderer.hasRenderedAllSections();
            int loadedColumns = state.destination.getChunkSource().getLoadedChunksCount();
            if (!sceneReady || loadedColumns != state.lastLoadedColumns) {
                state.lastLoadedColumns = loadedColumns;
                state.quietSince = 0;
            }
            if (sceneReady && state.quietSince == 0) state.quietSince = now;
            if (sceneReady && now - state.quietSince >= SCENE_QUIET_NS) {
                instantReadyReturns++;
                return true;
            }
        }
        instantWaitingForSceneFrames++;
        return false;
    }

    public enum VisualArrival { CHUNK, BLOCK, ENTITY }

    /** Only new arrivals before the reveal can restart the quiet interval; movement never does. */
    public static void onVisualArrival(Minecraft client, int chunkX, int chunkZ, VisualArrival kind) {
        var state = crossing;
        if (state == null || state.snapshot == null || state.ready != 0 || state.destination != client.level
                || client.player == null) return;
        var position = client.player.blockPosition();
        int dx = Math.abs(chunkX - (position.getX() >> 4));
        int dz = Math.abs(chunkZ - (position.getZ() >> 4));
        int radius = kind == VisualArrival.CHUNK
                ? (state.instant ? client.options.getEffectiveRenderDistance() : 2) : 2;
        if (dx > radius || dz > radius) return;
        state.quietSince = 0;
        state.lastNearbyArrival = System.nanoTime();
        state.completeSceneFrames = 0;
        switch (kind) {
            case CHUNK -> nearbyChunkArrivals++;
            case BLOCK -> nearbyBlockArrivals++;
            case ENTITY -> nearbyEntityArrivals++;
        }
    }

    /**
     * Vanilla has received the world packets by the time it asks whether the player's mesh compiled.
     * Close only this render gate, and only after the matching snapshot drew and actual collision columns
     * arrived. Movement and interactions always use the real level; the preview is never installed.
     */
    public static boolean canUseAuthoritativeTerrain(Minecraft client) {
        var state = crossing;
        if (state == null || state.snapshot == null || !state.confirmed || state.frame == null
                || state.destination != client.level || client.player == null || !client.player.isAlive()
                || !client.hasSingleplayerServer() || !(client.gui.screen() instanceof LevelLoadingScreen)) return false;
        var pos = client.player.blockPosition();
        if (!hasNearbyColumns(state.destination, pos.getX() >> 4, pos.getZ() >> 4)) return false;
        earlySnapshotInputs++;
        return true;
    }

    private static boolean hasNearbyColumns(ClientLevel level, int centerX, int centerZ) {
        for (int z = centerZ - 1; z <= centerZ + 1; z++) {
            for (int x = centerX - 1; x <= centerX + 1; x++) {
                if (!level.hasChunk(x, z)) return false;
            }
        }
        return true;
    }

    public static void commit(ClientLevel destination, RenderTarget lastPreview, NetherLanding expected) {
        if (!FabricLoader.getInstance().isDevelopmentEnvironment() || destination == null) return;
        Crossing state = new Crossing(destination, System.nanoTime(), expected, false, false, LevelLoadingScreen.Reason.NETHER_PORTAL);
        replace(state);
        if (lastPreview == null) return;
        try {
            Screenshot.takeScreenshot(lastPreview, image -> {
                try (image) {
                    // One in-memory read per committed transition. Reuse the same colored tiles
                    // throughout loading and reveal, without storing screenshots or touching the world.
                    int[] pixels = new int[PIXELS_X * PIXELS_Y];
                    for (int y = 0; y < PIXELS_Y; y++) {
                        for (int x = 0; x < PIXELS_X; x++) {
                            int sampleX = Math.min(image.getWidth() - 1, (2 * x + 1) * image.getWidth() / (2 * PIXELS_X));
                            int sampleY = Math.min(image.getHeight() - 1, (2 * y + 1) * image.getHeight() / (2 * PIXELS_Y));
                            pixels[y * PIXELS_X + x] = image.getPixel(sampleX, sampleY) | 0xff000000;
                        }
                    }
                    Minecraft.getInstance().execute(() -> {
                        if (crossing != state || state.revealStarted || state.rejectPreview) return;
                        state.pixels = pixels;
                        sampledFrames++;
                    });
                }
            });
        } catch (RuntimeException ignored) {
            // The generated veil remains usable if the renderer resets or readback fails.
        }
    }

    public static boolean loading(Minecraft client, GuiGraphicsExtractor graphics,
                                  LevelLoadingScreen.Reason reason) {
        Crossing state = loadingState(client, reason);
        if (state == null) return false;
        if (state.snapshot != null) {
            if (state.frame == null) {
                if (!state.endRoute || state.rejectPreview || state.sourceBridge == null) return false;
                if (!EndSourceContinuity.usable(state.sourceBridge, client)) {
                    closeSourceBridge(state);
                    return false;
                }
                if (EndSourceContinuity.queue(state.sourceBridge, client, graphics)) return true;
                closeSourceBridge(state);
                return false;
            }
            drawSnapshot(state, graphics, 255, System.nanoTime());
            if (state.instant) instantPreviewFrames++;
            else survivalSnapshotLoadingFrames++;
            return true;
        }
        int[] confirmedColors = state.confirmed && !state.rejectPreview ? state.pixels : null;
        pixels(graphics, 0, confirmedColors);
        if (confirmedColors != null) frozenCoverFrames++;
        coverFrames++;
        return true;
    }

    public static boolean replaceLoadingForeground(Minecraft client, GuiGraphicsExtractor graphics,
                                                   LevelLoadingScreen.Reason reason) {
        Crossing state = loadingState(client, reason);
        if (state == null) return false;
        if (state.instant) return endLoadingPhase(state) == EndLoadingPhase.COVERED
                || state.endRoute && !state.rejectPreview && EndSourceContinuity.queued(state.sourceBridge, graphics);
        if (state.snapshot != null) {
            if (state.frame == null) return false;
            if (System.nanoTime() - state.committed >= STATUS_GRACE_NS) {
                graphics.text(client.font, Component.translatable("client_side_portals.arrival.preparing"),
                        8, 8, 0xffdadada);
            }
            return true;
        }
        boolean hide = System.nanoTime() - state.committed < LOADING_TEXT_NS;
        if (hide) quietLoadingFrames++;
        else nativeLoadingTextFrames++;
        return hide;
    }

    /** Read-only presentation phase; native timing and readiness are unchanged. */
    public enum EndLoadingPhase { NO_MATCHING_HOLD, AWAITING_POSE, AWAITING_FRAME, SOURCE_CONTINUITY, COVERED }

    public static EndLoadingPhase endLoadingPhase(Minecraft client, LevelLoadingScreen.Reason reason) {
        var state = loadingState(client, reason);
        if (state != null && state.endRoute && !state.rejectPreview && state.frame == null
                && EndSourceContinuity.queuedThisFrame(state.sourceBridge)) return EndLoadingPhase.SOURCE_CONTINUITY;
        return endLoadingPhase(state);
    }

    private static EndLoadingPhase endLoadingPhase(Crossing state) {
        return classifyEndLoading(state != null && state.endRoute && state.instant && state.snapshot != null,
                state != null && state.rejectPreview, state != null && state.confirmed,
                state != null && state.frame != null);
    }

    static EndLoadingPhase classifyEndLoading(boolean matchingHold, boolean rejected, boolean confirmed,
                                              boolean submitted) {
        if (!matchingHold || rejected) return EndLoadingPhase.NO_MATCHING_HOLD;
        if (!confirmed) return EndLoadingPhase.AWAITING_POSE;
        return submitted ? EndLoadingPhase.COVERED : EndLoadingPhase.AWAITING_FRAME;
    }

    private static Crossing loadingState(Minecraft client, LevelLoadingScreen.Reason reason) {
        Crossing state = crossing;
        return state != null && state.destination == client.level
                && reason == state.reason && state.ready == 0
                && System.nanoTime() - state.committed <= TIMEOUT_NS ? state : null;
    }

    /** Observe the first server-applied movement packet; do not expose unconfirmed pixels while loading. */
    public static void onServerPosition(Minecraft client) {
        Crossing state = crossing;
        if (state != null && state.destination == client.level && state.ready == 0 && !state.confirmed
                && !state.rejectPreview && client.player != null) confirmPosition(state, client);
    }

    private static void confirmPosition(Crossing state, Minecraft client) {
        // Authentication describes the original landing, not the position after the
        // player starts to move. Rechecking at reveal would abandon valid walking
        // arrivals and abruptly replace the snapshot instead of fading it.
        if (state.confirmed || state.rejectPreview) return;
        boolean agrees = state.expected == null || (state.endRoute
                ? matchesExactEndPosition(state.expected, client.player) : state.expected.matches(client.player));
        if (!agrees) {
            state.pixels = null;
            state.rejectPreview = true;
            rejectedArrivals++;
            if (state.instant || state.snapshot != null) {
                if (state.instant) instantFallbacks++;
                replace(null);
            }
        } else {
            state.confirmed = true;
            state.firstAuthoritative = System.nanoTime();
        }
    }

    private static boolean matchesExactEndPosition(NetherLanding expected, net.minecraft.world.entity.Entity player) {
        return expected.position().distanceToSqr(player.position()) <= 0.04
                && Math.abs(net.minecraft.util.Mth.wrapDegrees(expected.yaw() - player.getYRot())) <= 1
                && Math.abs(expected.pitch() - player.getXRot()) <= 1;
    }

    public static void revealWithHiddenHud(Minecraft client, GuiGraphicsExtractor graphics) {
        var state = crossing;
        if (state != null && state.snapshot != null && client.gui.hud.isHidden()) reveal(client, graphics);
    }

    private static void reveal(Minecraft client, GuiGraphicsExtractor graphics) {
        Crossing state = crossing;
        if (state == null || client.level != state.destination || client.gui.screen() != null) return;
        long now = System.nanoTime();
        if (state.firstInteractive == 0) state.firstInteractive = now;
        if (state.ready == 0 && (state.instant || state.snapshot != null)) {
            if (state.firstHudFrame == 0) state.firstHudFrame = now;
            if (now - state.firstHudFrame >= ARRIVAL_HOLD_LIMIT_NS) state.ready = now;
        }
        if (state.ready == 0) {
            long elapsed = now - state.committed;
            if (elapsed >= TIMEOUT_NS) return;
            if (state.snapshot != null) {
                if (state.frame == null) return;
                drawSnapshot(state, graphics, 255, now);
                if (state.instant) instantPreviewFrames++;
                else if (!client.gui.hud.isHidden() && state.stillRendering
                        && now - state.firstInteractive >= STATUS_GRACE_NS) {
                    graphics.text(client.font, Component.translatable("client_side_portals.arrival.finishing"),
                            8, 8, 0xffdadada);
                    survivalBackgroundCueFrames++;
                }
            } else {
                pixels(graphics, 0, state.confirmed && !state.rejectPreview ? state.pixels : null);
                if (elapsed >= LOADING_TEXT_NS)
                    graphics.centeredText(client.font, Component.translatable("multiplayer.downloadingTerrain"),
                            graphics.guiWidth() / 2, graphics.guiHeight() / 2, 0xffffffff);
            }
            deferredHudCoverFrames++;
            return;
        }
        if (state.snapshot != null) {
            int alpha = state.frame == null ? 0 : state.blend.sample(state.ready, now);
            if (alpha == 0) {
                if (!state.instant && state.firstAuthoritative != 0) {
                    lastSurvivalArrival = new SurvivalArrivalTiming(
                            (state.firstAuthoritative - state.committed) / 1_000_000,
                            (state.firstInteractive - state.committed) / 1_000_000,
                            (state.ready - state.committed) / 1_000_000,
                            (now - state.committed) / 1_000_000, state.overlappedPacketQuiet);
                }
                replace(null);
                completed++;
                return;
            }
            drawSnapshot(state, graphics, alpha, now);
            if (state.instant) {
                instantPreviewBlends++;
                if (alpha < 255 && state.endRoute) endSnapshotBlends++;
            } else if (alpha < 255) survivalTerrainBlendFrames++;
            return;
        }
        long elapsed = now - state.ready;
        if (elapsed >= DISSOLVE_NS) {
            replace(null);
            completed++;
            return;
        }
        float t = Math.max(0, elapsed / (float) DISSOLVE_NS);
        state.revealStarted = true;
        pixels(graphics, t * t * (3 - 2 * t), state.pixels);
        revealFrames++;
        if (state.pixels != null) frozenRevealFrames++;
    }

    private static void drawSnapshot(Crossing state, GuiGraphicsExtractor graphics, int alpha, long now) {
        if (!ArrivalOverlay.draw(state.frame, graphics, alpha) || state.instant) return;
        if (state.firstPresentedTimedFrame == 0) {
            state.firstPresentedTimedFrame = now;
            if (Boolean.getBoolean("clientSidePortals.testHoldLevelReadiness")) {
                org.slf4j.LoggerFactory.getLogger("client_side_portals").info(
                        "Timed arrival's first drawable snapshot was {} ms after commit; old clock remaining {}",
                        (now - state.committed) / 1_000_000, timedPeelRemaining(state.committed, now));
            }
        }
        // Start on the first visible destination snapshot, not while Iris / the
        // renderer still has no usable frame. The retained frame stays continuous
        // across loading → HUD; neither screen restart nor input renews the film.
        int remaining = timedPeelRemaining(state.firstPresentedTimedFrame, now);
        if (remaining > 0) {
            ArrivalOverlay.drawTimedPixels(state.frame, graphics, remaining);
            if (state.ready == 0) survivalPixelFadeFrames++;
        }
    }

    static int timedPeelRemaining(long start, long now) {
        long elapsed = Math.clamp(now - start, 0, TIMED_PEEL_NS);
        return (int) ((TIMED_PEEL_NS - elapsed) * 255 / TIMED_PEEL_NS);
    }

    private static void pixels(GuiGraphicsExtractor graphics, float reveal, int[] frozenColors) {
        int w = graphics.guiWidth(), h = graphics.guiHeight();
        if (w <= 0 || h <= 0) return;
        for (int y = 0; y < PIXELS_Y; y++) {
            for (int x = 0; x < PIXELS_X; x++) {
                int hash = hash(x + y * PIXELS_X);
                if ((((hash >>> 8) & 1023) + 1) / 1024f <= reveal) continue;
                int shade = (hash & 31);
                int color = frozenColors == null
                        ? 0xFF000000 | ((55 + shade) << 16) | ((15 + shade / 3) << 8) | (89 + shade * 2)
                        : frozenColors[y * PIXELS_X + x];
                graphics.fill(x * w / PIXELS_X, y * h / PIXELS_Y,
                        (x + 1) * w / PIXELS_X, (y + 1) * h / PIXELS_Y, color);
            }
        }
    }

    static int hash(int n) {
        n = (n ^ (n >>> 16)) * 0x7feb352d;
        n = (n ^ (n >>> 15)) * 0x846ca68b;
        return n ^ (n >>> 16);
    }

    public static long completedCount() { return completed; }
    public static long coverFrameCount() { return coverFrames; }
    public static long revealFrameCount() { return revealFrames; }
    public static long sampledFrameCount() { return sampledFrames; }
    public static long frozenRevealFrameCount() { return frozenRevealFrames; }
    public static long frozenCoverFrameCount() { return frozenCoverFrames; }
    public static long rejectedArrivalCount() { return rejectedArrivals; }
    public static long quietLoadingFrameCount() { return quietLoadingFrames; }
    public static long nativeLoadingTextFrameCount() { return nativeLoadingTextFrames; }
    public static long deferredHudCoverFrameCount() { return deferredHudCoverFrames; }

    public static long instantCommitCount() { return instantCommits; }
    public static long instantPreviewCommitCount() { return instantPreviewCommits; }
    public static long instantPreviewFrameCount() { return instantPreviewFrames; }
    public static long instantPreviewBlendCount() { return instantPreviewBlends; }
    public static long instantFallbackCount() { return instantFallbacks; }
    public static long instantReadyReturnCount() { return instantReadyReturns; }
    public static long instantWaitingForSceneFrameCount() { return instantWaitingForSceneFrames; }

    public static long survivalTerrainBlendFrameCount() { return survivalTerrainBlendFrames; }
    public static long survivalPixelFadeFrameCount() { return survivalPixelFadeFrames; }
    public static long survivalNativeFallbackCount() { return survivalNativeFallbacks; }
    public static long survivalSnapshotLoadingFrameCount() { return survivalSnapshotLoadingFrames; }
    public static long survivalBackgroundCueFrameCount() { return survivalBackgroundCueFrames; }
    public static SurvivalArrivalTiming lastSurvivalArrivalTiming() { return lastSurvivalArrival; }
    public static long nearbyBlockArrivalCount() { return nearbyBlockArrivals; }
    public static long nearbyEntityArrivalCount() { return nearbyEntityArrivals; }
    public static long nearbyChunkArrivalCount() { return nearbyChunkArrivals; }
    public static long earlySnapshotInputCount() { return earlySnapshotInputs; }
    public static long snapshotFrameCount() { return snapshotFrames; }
    public static long endSourceBridgeCopyCount() { return EndSourceContinuity.copies(); }
    public static long endSourceBridgePresentationCount() { return EndSourceContinuity.presentations(); }
    public static long endSnapshotCommitCount() { return endSnapshotCommits; }
    public static long endSnapshotFrameCount() { return endSnapshotFrames; }
    public static long endSnapshotBlendCount() { return endSnapshotBlends; }
    public static long movingSnapshotFrameCount() { return movingSnapshotFrames; }
    public static long movingTransformedSnapshotFrameCount() { return movingTransformedSnapshotFrames; }

    private static final class Crossing {
        final ClientLevel destination;
        final long committed;
        final NetherLanding expected;
        final boolean instant;
        final boolean endRoute;
        final LevelLoadingScreen.Reason reason;
        long firstHudFrame;
        long firstAuthoritative;
        long firstInteractive;
        long firstPresentedTimedFrame;
        long lastNearbyArrival;
        int completeSceneFrames;
        boolean stillRendering;
        boolean overlappedPacketQuiet;
        long quietSince;
        int lastLoadedColumns = -1;
        long ready;
        int[] pixels;
        SnapshotArrival snapshot;
        EndSourceContinuity.Bridge sourceBridge;
        final ArrivalBlend blend = new ArrivalBlend();
        RenderTarget frame;
        Vec3 lastSnapshotEye;
        boolean revealStarted;
        boolean confirmed;
        boolean rejectPreview;

        Crossing(ClientLevel destination, long now, NetherLanding expected, boolean instant,
                 boolean endRoute, LevelLoadingScreen.Reason reason) {
            this.destination = destination;
            this.committed = now;
            this.lastNearbyArrival = now;
            this.expected = expected;
            this.instant = instant;
            this.endRoute = endRoute;
            this.reason = reason;
        }
    }
}
