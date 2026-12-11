package com.versyi.clientsideportals.compat.sodium;

import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import java.lang.reflect.Proxy;
import java.util.OptionalDouble;
import net.minecraft.client.TextureFilteringMethod;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

public final class SodiumAtlasAdapterCheck {
    private SodiumAtlasAdapterCheck() {}

    public static void verify() {
        Object renderer = new Object(), level = new Object(), atlas = new Object(), sampler = new Object();
        require(SodiumOpaqueSampler.owns(renderer,level,atlas,sampler,renderer,level,atlas,sampler), "current host");
        require(!SodiumOpaqueSampler.owns(renderer,level,atlas,sampler,renderer,level,new Object(),sampler), "old atlas still open at reload");
        require(!SodiumOpaqueSampler.owns(renderer,level,atlas,sampler,renderer,new Object(),atlas,sampler), "same atlas stale world");
        require(!SodiumOpaqueSampler.owns(renderer,level,atlas,sampler,new Object(),level,atlas,sampler), "same atlas stale renderer");
        require(!SodiumOpaqueSampler.owns(renderer,level,atlas,sampler,renderer,level,atlas,new Object()), "sampler replacement");
        require(!SodiumOpaqueSampler.owns(null,null,null,null,renderer,level,atlas,sampler), "absent observation");
        require(!SodiumOpaqueSampler.owns(null,null,null,null,null,null,null,null), "null isn't a matching resource");
        GpuSampler live = sampler(FilterMode.NEAREST, false), linear = sampler(FilterMode.LINEAR, false);
        require(SodiumOpaqueSampler.compatible(live), "live exact descriptor");
        require(!SodiumOpaqueSampler.compatible(sampler(FilterMode.NEAREST, true)), "closed sampler");
        require(!SodiumOpaqueSampler.compatible(linear), "stock linear config");
        require(!SodiumOpaqueSampler.compatible(null), "absent sampler");
        require(SodiumAtlasProfile.matches(true,false,"26.3","0.9.4+mc26.3"), "pinned dev profile");
        require(!SodiumAtlasProfile.matches(true,false,"26.3",""), "vanilla");
        require(!SodiumAtlasProfile.matches(true,false,"26.3","0.9.5+mc26.3"), "different Sodium");
        require(!SodiumAtlasProfile.matches(true,false,"26.4","0.9.4+mc26.3"), "different Minecraft");
        require(!SodiumAtlasProfile.matches(true,true,"26.3","0.9.4+mc26.3"), "Iris present");
        require(!SodiumAtlasProfile.matches(false,false,"26.3","0.9.4+mc26.3"), "public mode");
        require(SodiumOpaqueSampler.enabled(true,false,true,TextureFilteringMethod.NONE), "default qualified");
        require(!SodiumOpaqueSampler.enabled(true,true,true,TextureFilteringMethod.NONE), "explicit opt-out");
        require(!SodiumOpaqueSampler.enabled(true,false,false,TextureFilteringMethod.NONE), "Fast Leaves");
        require(!SodiumOpaqueSampler.enabled(true,false,true,TextureFilteringMethod.RGSS), "RGSS");
        require(!SodiumOpaqueSampler.enabled(true,false,true,TextureFilteringMethod.ANISOTROPIC), "anisotropic");
        require(SodiumOpaqueSampler.forLayer(linear,live,ChunkSectionLayer.SOLID,false)==live, "ordinary SOLID");
        require(SodiumOpaqueSampler.forLayer(linear,live,ChunkSectionLayer.SOLID,true)==linear, "frame bridge");
        require(SodiumOpaqueSampler.forLayer(linear,live,ChunkSectionLayer.CUTOUT,false)==linear, "CUTOUT");
        require(SodiumOpaqueSampler.forLayer(linear,live,ChunkSectionLayer.TRANSLUCENT,false)==linear, "TRANSLUCENT");
        require(SodiumOpaqueSampler.forLayer(linear,null,ChunkSectionLayer.SOLID,false)==linear, "missing observation fallback");
    }

    private static GpuSampler sampler(FilterMode filter, boolean closed) {
        return (GpuSampler) Proxy.newProxyInstance(GpuSampler.class.getClassLoader(), new Class<?>[]{GpuSampler.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "isClosed" -> closed;
                    case "getMinFilter", "getMagFilter" -> filter;
                    case "getAddressModeU", "getAddressModeV" -> AddressMode.CLAMP_TO_EDGE;
                    case "getMaxAnisotropy" -> 1;
                    case "getMaxLod" -> OptionalDouble.empty();
                    default -> throw new AssertionError("Unexpected sampler action " + method.getName());
                });
    }

    private static void require(boolean result, String mode) {
        if (!result) throw new AssertionError("Sodium atlas adapter guard: " + mode);
    }
}
