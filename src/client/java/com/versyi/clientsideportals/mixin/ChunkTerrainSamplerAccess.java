package com.versyi.clientsideportals.mixin;

import com.mojang.renderpearl.api.textures.GpuSampler;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LevelRenderer.class)
public interface ChunkTerrainSamplerAccess {
    @Accessor("chunkLayerSampler")
    GpuSampler csp$chunkTerrainSampler();
}
