package com.versyi.clientsideportals.compat.sodium.mixin;

import com.versyi.clientsideportals.compat.sodium.SodiumOpaqueSampler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

/** Observe exact stock binding arguments; never replace a native binding. */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer", remap = false)
abstract class LiveSodiumAtlasBinding {
    @ModifyArgs(method = "render", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/commands/RenderPass;setUniform(Ljava/lang/String;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuSampler;)V"),
            require = 0, remap = false)
    private void csp$observeActualBlockAtlas(Args args) {
        if ("u_BlockTex".equals(args.get(0))) SodiumOpaqueSampler.observe(args.get(1), args.get(2));
    }
}
