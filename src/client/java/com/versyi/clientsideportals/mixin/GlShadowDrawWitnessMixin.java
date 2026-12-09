package com.versyi.clientsideportals.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.versyi.clientsideportals.snapshot.SodiumShadowIndexCandidate;
import org.lwjgl.PointerBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import java.nio.IntBuffer;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.gpu.device.batch.GLDrawBatch", remap = false)
abstract class GlShadowDrawWitnessMixin {
    @WrapOperation(method = "draw", at = @At(value = "INVOKE", remap = false, target =
            "Lcom/mojang/renderpearl/api/commands/RenderPass;multiDrawIndexed(Lorg/lwjgl/PointerBuffer;Ljava/nio/IntBuffer;Ljava/nio/IntBuffer;I)V"),
            require = 0)
    private void csp$observeActualBatch(RenderPass pass, PointerBuffer offsets, IntBuffer counts, IntBuffer bases,
                                        int draws, Operation<Void> original) {
        SodiumShadowIndexCandidate.auditActualBatch(pass, offsets, counts, bases, draws);
        if (!SodiumShadowIndexCandidate.tryFixtureSingletonDraw(pass, draws))
            original.call(pass, offsets, counts, bases, draws);
    }
}
