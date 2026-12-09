package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.SodiumQuadTrace;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer", remap = false)
abstract class SodiumProvenanceBlockMixin {
    @Inject(method = "renderModel", at = @At("HEAD"), require = 0)
    private void csp$begin(BlockStateModel model, BlockState state, BlockPos pos, BlockPos offset, CallbackInfo ci) {
        SodiumQuadTrace.startBlock(pos, state);
    }

    @Inject(method = "renderModel", at = @At("RETURN"), require = 0)
    private void csp$end(CallbackInfo ci) { SodiumQuadTrace.endBlock(); }
}
