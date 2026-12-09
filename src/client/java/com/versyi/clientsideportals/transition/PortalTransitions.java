package com.versyi.clientsideportals.transition;

import com.mojang.blaze3d.pipeline.RenderTarget;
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
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** Developer-only visual cover. It observes the teleport; it never drives or delays it. */
public final class PortalTransitions {
    private static final long DISSOLVE_NS = 480_000_000L;
    private static final long TIMEOUT_NS = 30_000_000_000L;
    private static final long LOADING_TEXT_NS = 1_000_000_000L;
    private static final long CREATIVE_SETTLE_NS = 100_000_000L;
    private static final long CREATIVE_HOLD_LIMIT_NS = 900_000_000L;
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
    private static long creativeReturns;
    private static long creativeReadyReturns;
    private static long creativeWaitingForSceneFrames;

    private PortalTransitions() {}

    public static void register() {
        if (!FabricLoader.getInstance().isDevelopmentEnvironment()) return;
        LevelRenderEvents.END_MAIN.register(context -> {
            var client = Minecraft.getInstance();
            Crossing state = crossing;
            if (state == null || state.destination != client.level || state.ready != 0
                    || client.gui.screen() instanceof LevelLoadingScreen) return;
            var camera = context.levelState().cameraRenderState;
            if (camera == null || !camera.initialized || camera.blockPos == null || client.player == null) return;
            // Native loading can time out before a section compiles. Keep observing the renderer;
            // never delay the transfer itself or reopen Minecraft's loading screen.
            boolean withinTerrain = !state.destination.isOutsideBuildHeight(camera.blockPos.getY())
                    && !client.player.isSpectator() && client.player.isAlive();
            boolean cameraReady = !withinTerrain
                    || client.levelRenderer.isSectionCompiledAndVisible(camera.blockPos, 0L);
            long now = System.nanoTime();
            if (state.creative) {
                if (!creativeReadyToReveal(state, client, camera.blockPos.getX() >> 4,
                        camera.blockPos.getZ() >> 4, withinTerrain, cameraReady, now)) return;
            } else if (!cameraReady) return;
            confirmPosition(state, client);
            state.ready = now;
        });
        HudElementRegistry.addFirst(Identifier.fromNamespaceAndPath("client_side_portals", "nether_dissolve"),
                (graphics, delta) -> reveal(Minecraft.getInstance(), graphics));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            Crossing state = crossing;
            if (state == null) return;
            if (client.level != state.destination || System.nanoTime() - state.committed > TIMEOUT_NS) {
                crossing = null;
            }
        });
    }

    // Creative keeps vanilla's loading screen and instant movement. Only bridge the
    // frame gap around it, without using a snapshot of a possibly incomplete view.
    public static void commitCreativeReturn(ClientLevel destination) {
        if (!FabricLoader.getInstance().isDevelopmentEnvironment() || destination == null) return;
        crossing = new Crossing(destination, System.nanoTime(), null, true);
        creativeReturns++;
    }

    private static boolean creativeReadyToReveal(Crossing state, Minecraft client, int chunkX, int chunkZ,
                                                  boolean withinTerrain, boolean cameraReady, long now) {
        if (state.firstHudFrame == 0) state.firstHudFrame = now;
        // An active renderer can continuously rebuild. Never hold the player's view
        // indefinitely, nor require a world/chunk/tick action to satisfy this visual check.
        if (now - state.firstHudFrame >= CREATIVE_HOLD_LIMIT_NS) return true;
        boolean sceneReady = state.confirmed && cameraReady && (!withinTerrain
                || (hasNearbyColumns(state.destination, chunkX, chunkZ) && client.levelRenderer.hasRenderedAllSections()));
        int loadedColumns = state.destination.getChunkSource().getLoadedChunksCount();
        if (!sceneReady || loadedColumns != state.lastLoadedColumns) {
            state.lastLoadedColumns = loadedColumns;
            state.quietSince = 0;
        }
        if (sceneReady && state.quietSince == 0) state.quietSince = now;
        if (sceneReady && now - state.quietSince >= CREATIVE_SETTLE_NS) {
            creativeReadyReturns++;
            return true;
        }
        creativeWaitingForSceneFrames++;
        return false;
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
        crossing = state;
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
        int[] confirmedColors = state.confirmed && !state.rejectPreview ? state.pixels : null;
        pixels(graphics, 0, confirmedColors);
        if (confirmedColors != null) frozenCoverFrames++;
        coverFrames++;
        return true;
    }

    public static boolean hideLoadingText(Minecraft client, LevelLoadingScreen.Reason reason) {
        Crossing state = loadingState(client, reason);
        if (state == null) return false;
        boolean hide = System.nanoTime() - state.committed < LOADING_TEXT_NS;
        if (hide) quietLoadingFrames++;
        else nativeLoadingTextFrames++;
        return hide;
    }

    private static Crossing loadingState(Minecraft client, LevelLoadingScreen.Reason reason) {
        Crossing state = crossing;
        return state != null && !state.creative && state.destination == client.level
                && reason == LevelLoadingScreen.Reason.NETHER_PORTAL && state.ready == 0
                && System.nanoTime() - state.committed <= TIMEOUT_NS ? state : null;
    }

    /** Observe the first server-applied movement packet; do not expose unconfirmed pixels while loading. */
    public static void onServerPosition(Minecraft client) {
        Crossing state = crossing;
        if (state != null && state.destination == client.level && state.ready == 0 && !state.confirmed
                && !state.rejectPreview && client.player != null) confirmPosition(state, client);
    }

    private static void confirmPosition(Crossing state, Minecraft client) {
        if (state.rejectPreview) return;
        if (state.expected != null && !state.expected.matches(client.player)) {
            state.pixels = null;
            state.rejectPreview = true;
            rejectedArrivals++;
        } else {
            state.confirmed = true;
        }
    }

    private static void reveal(Minecraft client, GuiGraphicsExtractor graphics) {
        Crossing state = crossing;
        if (state == null || client.level != state.destination || client.gui.screen() != null) return;
        long now = System.nanoTime();
        if (state.ready == 0 && state.creative) {
            if (state.firstHudFrame == 0) state.firstHudFrame = now;
            if (now - state.firstHudFrame >= CREATIVE_HOLD_LIMIT_NS) state.ready = now;
        }
        if (state.ready == 0) {
            long elapsed = now - state.committed;
            if (elapsed >= TIMEOUT_NS) return;
            pixels(graphics, 0, state.confirmed && !state.rejectPreview ? state.pixels : null);
            if (!state.creative && elapsed >= LOADING_TEXT_NS)
                graphics.centeredText(client.font, Component.translatable("multiplayer.downloadingTerrain"),
                        graphics.guiWidth() / 2, graphics.guiHeight() / 2, 0xffffffff);
            deferredHudCoverFrames++;
            return;
        }
        long elapsed = now - state.ready;
        if (elapsed >= DISSOLVE_NS) {
            crossing = null;
            completed++;
            return;
        }
        float t = Math.max(0, elapsed / (float) DISSOLVE_NS);
        state.revealStarted = true;
        pixels(graphics, t * t * (3 - 2 * t), state.pixels);
        revealFrames++;
        if (state.pixels != null) frozenRevealFrames++;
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

    public static long creativeReturnCount() { return creativeReturns; }
    public static long creativeReadyReturnCount() { return creativeReadyReturns; }
    public static long creativeWaitingForSceneFrameCount() { return creativeWaitingForSceneFrames; }

    private static final class Crossing {
        final ClientLevel destination;
        final long committed;
        final NetherLanding expected;
        final boolean creative;
        long firstHudFrame;
        long quietSince;
        int lastLoadedColumns = -1;
        long ready;
        int[] pixels;
        boolean revealStarted;
        boolean confirmed;
        boolean rejectPreview;

        Crossing(ClientLevel destination, long now, NetherLanding expected, boolean creative) {
            this.destination = destination;
            this.committed = now;
            this.expected = expected;
            this.creative = creative;
        }
    }
}
