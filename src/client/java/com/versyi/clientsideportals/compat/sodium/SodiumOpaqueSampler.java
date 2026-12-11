package com.versyi.clientsideportals.compat.sodium;

import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.versyi.clientsideportals.mixin.ChunkTerrainSamplerAccess;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

/** Opt-in diagnostic compatibility boundary, not general terrain sampler parity. */
public final class SodiumOpaqueSampler {
    public static final String TEST_PROPERTY = "clientSidePortals.devSodiumOpaqueSampler";
    private static final FabricLoader LOADER = FabricLoader.getInstance();
    private static final boolean PINNED = LOADER.isDevelopmentEnvironment() && !LOADER.isModLoaded("iris")
            && LOADER.getModContainer("sodium").map(mod ->
                "0.9.4+mc26.3".equals(mod.getMetadata().getVersion().getFriendlyString())).orElse(false);

    private SodiumOpaqueSampler() {}

    public static GpuSampler actual(Minecraft client) {
        if (!PINNED || !Boolean.getBoolean(TEST_PROPERTY) || !client.options.cutoutLeaves().get()
                || client.options.textureFiltering().get() != TextureFilteringMethod.NONE) return null;
        var sampler = ((ChunkTerrainSamplerAccess) client.levelRenderer).csp$chunkTerrainSampler();
        if (sampler == null || sampler.isClosed()
                || sampler.getAddressModeU() != AddressMode.CLAMP_TO_EDGE
                || sampler.getAddressModeV() != AddressMode.CLAMP_TO_EDGE
                || sampler.getMinFilter() != FilterMode.NEAREST || sampler.getMagFilter() != FilterMode.NEAREST
                || sampler.getMaxAnisotropy() != 1 || sampler.getMaxLod().isPresent()) return null;
        // Borrow only for this immediate pass. Do not retain, mutate, or close the stock sampler.
        return sampler;
    }

    public static GpuSampler forLayer(GpuSampler detached, GpuSampler live, ChunkSectionLayer layer, boolean frameBridge) {
        return live != null && layer == ChunkSectionLayer.SOLID && !frameBridge ? live : detached;
    }
}
