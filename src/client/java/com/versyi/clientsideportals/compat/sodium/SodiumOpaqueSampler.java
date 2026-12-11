package com.versyi.clientsideportals.compat.sodium;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.versyi.clientsideportals.mixin.ChunkTerrainSamplerAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

import java.lang.ref.WeakReference;

/** Same-atlas compatibility adapter for the pinned development profile only. */
public final class SodiumOpaqueSampler {
    public static final String DEV_OPT_OUT = "clientSidePortals.devDisableSodiumOpaqueSampler";

    // Render-thread only. These do not retain or own stock GPU resources or the level.
    private static Binding observed;

    private SodiumOpaqueSampler() {}

    // Resolve only when drawing/observing, not during the mixin initialization gate.
    private static final class Policy {
        private static final boolean PINNED = SodiumAtlasProfile.current();
    }

    static boolean enabled(boolean pinned, boolean optOut, boolean cutoutLeaves,
                           TextureFilteringMethod method) {
        return pinned && !optOut && cutoutLeaves && method == TextureFilteringMethod.NONE;
    }

    public static void observe(GpuTextureView atlas, GpuSampler sampler) {
        if (!RenderSystem.isOnRenderThread()) return;
        var client = Minecraft.getInstance();
        if (atlas == null || sampler == null || client.level == null) return;
        if (observed == null || !observed.matches(client.levelRenderer, client.level, atlas, sampler))
            observed = new Binding(new WeakReference<>(client.levelRenderer), new WeakReference<>(client.level),
                    new WeakReference<>(atlas), new WeakReference<>(sampler));
    }

    public static GpuSampler actual(Minecraft client, GpuTextureView detachedAtlas) {
        if (!RenderSystem.isOnRenderThread() || !enabled(Policy.PINNED, Boolean.getBoolean(DEV_OPT_OUT),
                client.options.cutoutLeaves().get(), client.options.textureFiltering().get())) return null;
        var binding = observed;
        if (binding == null || detachedAtlas == null || detachedAtlas.isClosed()
                || detachedAtlas.texture().isClosed()) return null;
        var sampler = ((ChunkTerrainSamplerAccess) client.levelRenderer).csp$chunkTerrainSampler();
        if (!binding.matches(client.levelRenderer, client.level, detachedAtlas, sampler)
                || !compatible(sampler)) return null;
        return sampler;
    }

    static boolean compatible(GpuSampler sampler) {
        return sampler != null && !sampler.isClosed()
                && sampler.getAddressModeU() == AddressMode.CLAMP_TO_EDGE
                && sampler.getAddressModeV() == AddressMode.CLAMP_TO_EDGE
                && sampler.getMinFilter() == FilterMode.NEAREST && sampler.getMagFilter() == FilterMode.NEAREST
                && sampler.getMaxAnisotropy() == 1 && sampler.getMaxLod().isEmpty();
    }

    static boolean sameIdentity(Object observed, Object current) {
        return current != null && observed == current;
    }

    static boolean owns(Object oldRenderer, Object oldLevel, Object oldAtlas, Object oldSampler,
                        Object renderer, Object level, Object atlas, Object sampler) {
        return sameIdentity(oldRenderer, renderer) && sameIdentity(oldLevel, level)
                && sameIdentity(oldAtlas, atlas) && sameIdentity(oldSampler, sampler);
    }

    private record Binding(WeakReference<LevelRenderer> renderer, WeakReference<ClientLevel> level,
                           WeakReference<GpuTextureView> atlas, WeakReference<GpuSampler> sampler) {
        boolean matches(LevelRenderer renderer, ClientLevel level, GpuTextureView atlas, GpuSampler sampler) {
            return owns(this.renderer.get(), this.level.get(), this.atlas.get(), this.sampler.get(),
                    renderer, level, atlas, sampler);
        }
    }

    public static GpuSampler forLayer(GpuSampler detached, GpuSampler live, ChunkSectionLayer layer, boolean frameBridge) {
        return live != null && layer == ChunkSectionLayer.SOLID && !frameBridge ? live : detached;
    }
}
