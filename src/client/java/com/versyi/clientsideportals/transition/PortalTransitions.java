package com.versyi.clientsideportals.transition;

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;

/** Developer-only visual cover. It observes the teleport; it never drives or delays it. */
public final class PortalTransitions {
    private static final long DISSOLVE_NS = 480_000_000L;
    private static final long TIMEOUT_NS = 30_000_000_000L;
    private static final int PIXELS_X = 26;
    private static final int PIXELS_Y = 15;

    private static Crossing crossing;
    private static long completed;
    private static long coverFrames;
    private static long revealFrames;

    private PortalTransitions() {}

    public static void register() {
        if (!FabricLoader.getInstance().isDevelopmentEnvironment()) return;
        LevelRenderEvents.END_MAIN.register(context -> {
            var client = Minecraft.getInstance();
            Crossing state = crossing;
            if (state == null || state.destination != client.level || state.ready != 0
                    || client.gui.screen() instanceof LevelLoadingScreen) return;
            if (context.levelState().cameraRenderState != null
                    && context.levelState().cameraRenderState.initialized) state.ready = System.nanoTime();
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

    public static void commit(ClientLevel destination) {
        if (!FabricLoader.getInstance().isDevelopmentEnvironment() || destination == null) return;
        crossing = new Crossing(destination, System.nanoTime());
    }

    public static boolean loading(Minecraft client, GuiGraphicsExtractor graphics,
                                  LevelLoadingScreen.Reason reason) {
        Crossing state = crossing;
        if (state == null || state.destination != client.level
                || reason != LevelLoadingScreen.Reason.NETHER_PORTAL || state.ready != 0
                || System.nanoTime() - state.committed > TIMEOUT_NS) return false;
        pixels(graphics, 0);
        coverFrames++;
        return true;
    }

    private static void reveal(Minecraft client, GuiGraphicsExtractor graphics) {
        Crossing state = crossing;
        if (state == null || client.level != state.destination || state.ready == 0
                || client.gui.screen() instanceof LevelLoadingScreen) return;
        long elapsed = System.nanoTime() - state.ready;
        if (elapsed >= DISSOLVE_NS) {
            crossing = null;
            completed++;
            return;
        }
        float t = Math.max(0, elapsed / (float) DISSOLVE_NS);
        pixels(graphics, t * t * (3 - 2 * t));
        revealFrames++;
    }

    private static void pixels(GuiGraphicsExtractor graphics, float reveal) {
        int w = graphics.guiWidth(), h = graphics.guiHeight();
        if (w <= 0 || h <= 0) return;
        for (int y = 0; y < PIXELS_Y; y++) {
            for (int x = 0; x < PIXELS_X; x++) {
                int hash = hash(x + y * PIXELS_X);
                if ((((hash >>> 8) & 1023) + 1) / 1024f <= reveal) continue;
                int shade = (hash & 31);
                int color = 0xFF000000 | ((55 + shade) << 16) | ((15 + shade / 3) << 8) | (89 + shade * 2);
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

    private static final class Crossing {
        final ClientLevel destination;
        final long committed;
        long ready;

        Crossing(ClientLevel destination, long now) {
            this.destination = destination;
            this.committed = now;
        }
    }
}
