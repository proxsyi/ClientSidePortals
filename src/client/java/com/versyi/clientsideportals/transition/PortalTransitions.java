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

/** Developer-only destination view; never changes the server teleport or collision state. */
public final class PortalTransitions {
    private static final long TIMED_PEEL_NS = 220_000_000L;
    private static final boolean EARLY_LOADING_BACKGROUND = com.versyi.clientsideportals.compat.IrisArrivalMixinGate.arrivalEnabled()
            && Boolean.getBoolean("clientSidePortals.probeEarlyArrivalBackground");
    private static final long EARLY_LOADING_LIMIT_NS = 650_000_000L;
    private static final boolean TRACE_ARRIVAL = FabricLoader.getInstance().isDevelopmentEnvironment()
            && Boolean.getBoolean("clientSidePortals.traceArrivalTiming");
    private static long tracedArrivalDisplays;
    private static final boolean RETIME_PINNED_IRIS = com.versyi.clientsideportals.compat.IrisArrivalMixinGate.arrivalEnabled();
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
            if (TRACE_ARRIVAL && state.timing != null && state.timing.firstWorld == 0)
                state.timing.firstWorld = System.nanoTime();
            var camera = context.levelState().cameraRenderState;
            if (camera == null || !camera.initialized || camera.blockPos == null || client.player == null) return;
            if (state.snapshot != null && state.confirmed && camera.isFirstPerson && !camera.isPanoramicMode) {
                if (TRACE_ARRIVAL && state.timing != null && state.timing.firstEligible == 0)
                    state.timing.firstEligible = System.nanoTime();
                try {
                    // GameRenderer applies native view bob and screen effects after extracting the raw camera
                    // projection. Match the live render during the overlap rather than doubling its edges.
                    var projection = HostProjection.copyEffective(camera.projectionMatrix);
                    state.frame = state.snapshot.draw(client, camera.pos, camera.yRot, camera.xRot, projection);
                    if (state.frame != null) {
                        if (TRACE_ARRIVAL && state.timing != null && state.timing.firstSubmitted == 0)
                            state.timing.firstSubmitted = System.nanoTime();
                        snapshotFrames++;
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
            confirmPosition(state, client, false);
            state.ready = now;
        });
        HudElementRegistry.addFirst(Identifier.fromNamespaceAndPath("client_side_portals", "nether_dissolve"),
                (graphics, delta) -> reveal(Minecraft.getInstance(), graphics));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            Crossing state = crossing;
            if (state == null) return;
            if (client.level != state.destination || System.nanoTime() - state.committed > TIMEOUT_NS) {
                replace(null);
            } else if (state.snapshot != null && state.ready == 0) {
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
        if (!FabricLoader.getInstance().isDevelopmentEnvironment() || !PortalSettings.snapshotArrival()
                || destination == null || expected == null || !client.hasSingleplayerServer()) return false;
        long committed = System.nanoTime();
        SnapshotArrival snapshot = PreviewMeshProbe.retainArrival(client, expected);
        if (snapshot == null) return false;
        var state = new Crossing(destination, committed, expected, instant);
        state.snapshot = snapshot;
        if (TRACE_ARRIVAL) state.timing = new ArrivalTimingTrace();
        if (EARLY_LOADING_BACKGROUND) {
            state.earlyEye = expected.position().add(0, client.player.getEyeHeight(), 0);
            state.earlyFov = client.options.fov().get();
        }
        replace(state);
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
        if (previous != null && previous.snapshot != null) {
            if (TRACE_ARRIVAL && previous.timing != null && !previous.timing.reported)
                previous.timing.report(previous, "not-shown");
            previous.snapshot.close();
        }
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
        boolean sceneReady = state.confirmed && cameraReady && localData;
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
        Crossing state = new Crossing(destination, System.nanoTime(), expected, false);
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

    /** Background-only view from the private integrated server's resolved pose.
     *  Never enters the authoritative frame field, world renderer, input or collision gates. */
    public static void drawBeforeClientPose(Minecraft client) {
        if (!EARLY_LOADING_BACKGROUND || !com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread()) return;
        var state = crossing;
        if (state == null) return;
        state.earlyFrame = null; // GUI must never reuse a previously captured image.
        if (state.earlyEye == null || state.confirmed || state.rejectPreview || state.ready != 0
                || state.destination != client.level || !(client.gui.screen() instanceof LevelLoadingScreen)
                || client.player == null || client.player.isSpectator() || !client.player.isAlive()
                || !client.options.getCameraType().isFirstPerson() || client.options.fov().get() != state.earlyFov
                || client.getSingleplayerServer() == null || client.getSingleplayerServer().isPublished()
                || System.nanoTime() - state.committed >= EARLY_LOADING_LIMIT_NS) return;
        try {
            if (state.timing != null) state.timing.earlyAttempts++;
            state.earlyFrame = state.snapshot.drawBeforeClientPose(client, state.earlyEye,
                    state.expected.yaw(), state.expected.pitch());
            if (state.timing != null && state.earlyFrame != null) state.timing.earlyDraws++;
        } catch (RuntimeException failure) {
            state.earlyEye = null; // Keep the native screen; do not retry a broken draw on every frame.
        }
    }

    public static boolean loading(Minecraft client, GuiGraphicsExtractor graphics,
                                  LevelLoadingScreen.Reason reason) {
        Crossing state = loadingState(client, reason);
        if (state == null) return false;
        if (state.snapshot != null) {
            if (state.frame == null) {
                var early = state.earlyFrame;
                state.earlyFrame = null; // Single extraction consumes only a freshly submitted standalone draw.
                if (!EARLY_LOADING_BACKGROUND || state.confirmed || early == null) return false;
                ArrivalOverlay.draw(early, graphics, 255);
                if (state.timing != null && state.timing.firstEarlyUi == 0)
                    state.timing.firstEarlyUi = System.nanoTime();
                return true; // Preserve native progress widgets and narration.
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
        if (state == null || state.instant) return false;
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

    private static Crossing loadingState(Minecraft client, LevelLoadingScreen.Reason reason) {
        Crossing state = crossing;
        return state != null && state.destination == client.level
                && reason == LevelLoadingScreen.Reason.NETHER_PORTAL && state.ready == 0
                && System.nanoTime() - state.committed <= TIMEOUT_NS ? state : null;
    }

    /** Observe the first server-applied movement packet; do not expose unconfirmed pixels while loading. */
    public static void onServerPosition(Minecraft client) {
        Crossing state = crossing;
        if (state != null && state.destination == client.level && state.ready == 0 && !state.confirmed
                && !state.rejectPreview && client.player != null) confirmPosition(state, client, true);
    }

    private static void confirmPosition(Crossing state, Minecraft client, boolean positionPacket) {
        // Authentication describes the original landing, not the position after the
        // player starts to move. Rechecking at reveal would abandon valid walking
        // arrivals and abruptly replace the snapshot instead of fading it.
        if (state.confirmed || state.rejectPreview) return;
        if (EARLY_LOADING_BACKGROUND) {
            state.earlyFrame = null;
            if (state.timing != null && state.timing.firstEarlyUi != 0 && state.expected != null) {
                Vec3 actualEye = client.player.position().add(0, client.player.getEyeHeight(), 0);
                state.timing.earlyEyeDelta = state.earlyEye == null ? -1 : state.earlyEye.distanceTo(actualEye);
                state.timing.earlyYawDelta = Math.abs(net.minecraft.util.Mth.wrapDegrees(state.expected.yaw() - client.player.getYRot()));
                state.timing.earlyPitchDelta = Math.abs(state.expected.pitch() - client.player.getXRot());
            }
        }
        if (state.expected != null && !state.expected.matches(client.player)) {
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
            if (TRACE_ARRIVAL && state.timing != null) {
                state.timing.authority = positionPacket ? "server-position-packet" : "render-ready-confirmation";
            }
        }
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
                else if (state.stillRendering && now - state.firstInteractive >= STATUS_GRACE_NS) {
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
            if (state.instant) instantPreviewBlends++;
            else if (alpha < 255) survivalTerrainBlendFrames++;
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
        ArrivalOverlay.draw(state.frame, graphics, alpha);
        if (TRACE_ARRIVAL && state.timing != null && !state.timing.reported) {
            state.timing.firstUi = System.nanoTime();
            state.timing.report(state, Minecraft.getInstance().gui.screen() instanceof LevelLoadingScreen
                    ? "loading-ui-overlay-enqueued" : "hud-overlay-enqueued");
            tracedArrivalDisplays++;
        }
        if (state.instant) return;
        if (RETIME_PINNED_IRIS && state.firstPresentedTimedFrame == 0) {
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
        int remaining = timedPeelRemaining(RETIME_PINNED_IRIS ? state.firstPresentedTimedFrame : state.committed, now);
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
    public static long movingSnapshotFrameCount() { return movingSnapshotFrames; }
    public static long movingTransformedSnapshotFrameCount() { return movingTransformedSnapshotFrames; }

    public static long tracedArrivalDisplayCount() { return tracedArrivalDisplays; }

    private static final class ArrivalTimingTrace {
        final long leaseReady = System.nanoTime();
        final boolean held = Boolean.getBoolean("clientSidePortals.testHoldLevelReadiness")
                || Boolean.getBoolean("clientSidePortals.testHoldCreativeArrivalScene")
                || Boolean.getBoolean("clientSidePortals.testHoldArrivalSectionCallback");
        long firstWorld, firstEligible, firstSubmitted, firstUi, firstEarlyUi;
        int earlyAttempts, earlyDraws;
        double earlyEyeDelta = -1, earlyYawDelta = -1, earlyPitchDelta = -1;
        String authority = "none";
        boolean reported;

        void report(Crossing state, String outcome) {
            reported = true;
            LoggerFactory.getLogger("client_side_portals").info(
                    "Arrival timing (ms from commit; -1 = unreached) instant={} held={} outcome={} lease={} authority={} at={} firstDestinationMain={} firstEligibleMain={} drawSubmitted={} uiEnqueued={} earlyUiEnqueued={} earlyAttempts={} earlyDraws={} earlyEyeDelta={} earlyYawDelta={} earlyPitchDelta={}",
                    state.instant, held, outcome, millis(state, leaseReady), authority, millis(state, state.firstAuthoritative),
                    millis(state, firstWorld), millis(state, firstEligible), millis(state, firstSubmitted), millis(state, firstUi),
                    millis(state, firstEarlyUi), earlyAttempts, earlyDraws, earlyEyeDelta, earlyYawDelta, earlyPitchDelta);
        }

        private static long millis(Crossing state, long time) {
            return time == 0 ? -1 : (time - state.committed) / 1_000_000L;
        }
    }

    private static final class Crossing {
        final ClientLevel destination;
        final long committed;
        final NetherLanding expected;
        final boolean instant;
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
        ArrivalTimingTrace timing;
        final ArrivalBlend blend = new ArrivalBlend();
        RenderTarget frame;
        RenderTarget earlyFrame;
        Vec3 earlyEye;
        int earlyFov;
        Vec3 lastSnapshotEye;
        boolean revealStarted;
        boolean confirmed;
        boolean rejectPreview;

        Crossing(ClientLevel destination, long now, NetherLanding expected, boolean instant) {
            this.destination = destination;
            this.committed = now;
            this.lastNearbyArrival = now;
            this.expected = expected;
            this.instant = instant;
        }
    }
}
