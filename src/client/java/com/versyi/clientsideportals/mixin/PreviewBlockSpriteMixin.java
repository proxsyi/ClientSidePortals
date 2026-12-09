package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.PreviewAnimatedSprites;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Capture what is actually emitted, including when a renderer replaces vanilla tessellation. */
@Mixin(SectionCompiler.class)
abstract class PreviewBlockSpriteMixin {
    @ModifyArg(method = "compile", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;tesselateBlock(Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFFLnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V"), index = 0)
    private BlockQuadOutput csp$captureBlockSprite(BlockQuadOutput output) {
        return PreviewAnimatedSprites.trackOutput(output);
    }
}
