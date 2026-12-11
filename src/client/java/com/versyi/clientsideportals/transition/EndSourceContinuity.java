package com.versyi.clientsideportals.transition;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.versyi.clientsideportals.snapshot.PortalCacheScope;
import com.versyi.clientsideportals.snapshot.PreviewMeshProbe;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;

import java.util.List;
import java.util.UUID;

/**
 * A short, presentation-only copy of the actual outgoing End gameplay frame.
 * Never an arrival camera, level, readiness witness, or texture borrowed from
 * Minecraft's mutable host. One color copy only on an accepted transfer.
 */
public final class EndSourceContinuity {
    private static final boolean ENABLED = FabricLoader.getInstance().isDevelopmentEnvironment()
            && !FabricLoader.getInstance().isModLoaded("iris");
    private static final long MAX_PIXELS = 3840L * 2160;
    private static boolean rendering;
    private static long epoch;
    private static Source candidate, completed;
    private static TextureTarget retiring;
    private static boolean outstanding;
    private static long copies, presentations;

    private record Source(PortalCacheScope scope, ClientLevel level, UUID player, Object modelSet,
                          GpuDevice device, RenderTarget host, GpuTexture color, int width, int height,
                          List<BlockPos> tiles, long epoch, long renderedAt) {}

    static final class Bridge {
        private final Source source;
        private final TextureTarget color;
        private final long copiedAt;
        private long drawEpoch = -1;
        private GuiGraphicsExtractor drawExtractor;

        Bridge(Source source, TextureTarget color, long copiedAt) {
            this.source = source;
            this.color = color;
            this.copiedAt = copiedAt;
        }
    }

    private EndSourceContinuity() {}

    public static void beforeRender() {
        if (!ENABLED) return;
        epoch++;
        rendering = true;
        candidate = null;
        completed = null;
    }

    public static void afterRender(Minecraft client, GameRenderer renderer) {
        if (!ENABLED) return;
        rendering = false;
        if (candidate != null && renderer.gameRenderState().shouldRenderLevel && client.gui.screen() == null
                && sameSource(client, candidate)) completed = candidate;
        candidate = null;
        drainRetirement();
    }

    public static void rendererClosed() {
        candidate = completed = null;
        rendering = false;
        drainRetirement();
    }

    static void noteDrawable(Minecraft client, RenderTarget host, List<BlockPos> tiles) {
        if (!ENABLED || !rendering || outstanding || client.level == null || client.player == null
                || !client.player.isAlive() || client.gui.screen() != null
                || host != client.gameRenderer.mainRenderTarget()) return;
        var server = client.getSingleplayerServer();
        var color = host.getColorTexture();
        int width = host.width, height = host.height;
        if (server == null || server.isPublished() || color == null || color.isClosed()
                || color.getFormat() != GpuFormat.RGBA8_UNORM || (color.usage() & GpuTexture.USAGE_COPY_SRC) == 0
                || width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS
                || client.getWindow().getWidth() != width || client.getWindow().getHeight() != height) return;
        var scope = PortalCacheScope.current(client);
        if (scope == null) return;
        candidate = new Source(scope, client.level, client.player.getUUID(),
                client.getModelManager().getBlockStateModelSet(), RenderSystem.getDevice(), host, color, width, height,
                tiles, epoch, System.nanoTime());
    }

    static Bridge capture(Minecraft client, BlockPos entry) {
        Source source = completed;
        completed = null;
        long now = System.nanoTime();
        if (!ENABLED || rendering || outstanding || source == null || !RenderSystem.isOnRenderThread()
                || source.epoch != epoch || !EndSourceBridgeBudget.recent(now - source.renderedAt)
                || !sameSource(client, source) || !source.tiles.contains(entry)
                || !PreviewMeshProbe.sameEndSourceOpening(client, source.tiles)) return null;
        TextureTarget target = null;
        try {
            target = new TextureTarget("End crossing continuity (source only)",
                    source.width, source.height, GpuFormat.RGBA8_UNORM, null);
            outstanding = true;
            var encoder = source.device.createCommandEncoder();
            encoder.copyTextureToTexture(source.color, target.getColorTexture(), 0, 0, 0, 0, 0,
                    source.width, source.height);
            encoder.submit();
            copies++;
            return new Bridge(source, target, now);
        } catch (RuntimeException unavailable) {
            if (target != null) retiring = target;
            return null;
        }
    }

    static boolean queue(Bridge bridge, Minecraft client, GuiGraphicsExtractor graphics) {
        if (!usable(bridge, client)) return false;
        try {
            if (!ArrivalOverlay.draw(bridge.color, graphics, 255)) return false;
        } catch (RuntimeException unavailable) {
            return false;
        }
        if (bridge.drawEpoch != epoch) presentations++;
        bridge.drawEpoch = epoch;
        bridge.drawExtractor = graphics;
        return true;
    }

    static boolean queued(Bridge bridge, GuiGraphicsExtractor graphics) {
        return bridge != null && EndSourceBridgeBudget.sameExtraction(bridge.drawEpoch, bridge.drawExtractor,
                epoch, graphics);
    }

    static boolean queuedThisFrame(Bridge bridge) {
        return bridge != null && bridge.drawEpoch == epoch && bridge.drawExtractor != null;
    }

    static boolean usable(Bridge bridge, Minecraft client) {
        long now = System.nanoTime();
        if (bridge == null || !EndSourceBridgeBudget.permits(epoch - bridge.source.epoch, now - bridge.copiedAt)
                || !EndSourceBridgeBudget.recent(now - bridge.source.renderedAt)) return false;
        return displayIdentity(client, bridge.source) && client.level != bridge.source.level
                && client.player != null && bridge.source.player.equals(client.player.getUUID())
                && bridge.source.scope.equals(PortalCacheScope.current(client))
                && bridge.color.getColorTexture() != null && !bridge.color.getColorTexture().isClosed();
    }

    static void retire(Bridge bridge) {
        if (bridge != null) {
            bridge.drawExtractor = null;
            retiring = bridge.color;
        }
    }

    private static boolean sameSource(Minecraft client, Source source) {
        return client.level == source.level && client.player != null && source.player.equals(client.player.getUUID())
                && client.gui.screen() == null && source.scope.equals(PortalCacheScope.current(client))
                && displayIdentity(client, source);
    }

    private static boolean displayIdentity(Minecraft client, Source source) {
        if (!RenderSystem.isOnRenderThread()) return false;
        var server = client.getSingleplayerServer();
        var host = client.gameRenderer.mainRenderTarget();
        return server != null && !server.isPublished() && source.device == RenderSystem.getDevice()
                && source.modelSet == client.getModelManager().getBlockStateModelSet()
                && source.host == host && source.color == host.getColorTexture() && !source.color.isClosed()
                && source.width == host.width && source.height == host.height
                && source.width == client.getWindow().getWidth() && source.height == client.getWindow().getHeight();
    }

    private static void drainRetirement() {
        // May have been retired after extraction but before GUI consumed its
        // BlitRenderState. Fence only after GameRenderer.last GUI submission.
        var target = retiring;
        if (target == null) return;
        retiring = null;
        RenderSystem.queueFencedTask(() -> {
            try { target.destroyBuffers(); }
            finally { outstanding = false; }
        });
    }

    static long copies() { return copies; }
    static long presentations() { return presentations; }
}
