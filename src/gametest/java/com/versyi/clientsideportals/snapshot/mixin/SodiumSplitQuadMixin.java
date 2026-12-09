package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.SodiumQuadTrace;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.quad.FullTQuad", remap = false)
abstract class SodiumSplitQuadMixin implements SodiumQuadTrace.Quad {
    @Shadow private int writeToIndex;
    @Unique private SodiumQuadTrace.Lineage csp$lineage;

    @Override public void traceLineage(SodiumQuadTrace.Lineage lineage) { csp$lineage = lineage; }
    @Override public SodiumQuadTrace.Lineage traceLineage() { return csp$lineage; }

    @Inject(method = "fromVertices", at = @At("RETURN"), require = 0)
    private static void csp$owner(CallbackInfoReturnable<?> result) {
        var owner = SodiumQuadTrace.owner();
        if (owner != null && result.getReturnValue() instanceof SodiumQuadTrace.Quad quad)
            quad.traceLineage(new SodiumQuadTrace.Lineage(owner, 0));
    }

    @Inject(method = "splittingCopy", at = @At("RETURN"), require = 0)
    private static void csp$inherit(@Coerce Object source, CallbackInfoReturnable<?> result) {
        if (!SodiumQuadTrace.enabled()) return;
        if (source instanceof SodiumQuadTrace.Quad parent && parent.traceLineage() != null
                && result.getReturnValue() instanceof SodiumQuadTrace.Quad child) {
            var lineage = parent.traceLineage();
            SodiumQuadTrace.copied();
            child.traceLineage(new SodiumQuadTrace.Lineage(lineage.owner(), lineage.copies() + 1));
        }
    }

    @Inject(method = "writeToBuffer", at = @At("RETURN"), require = 0)
    private void csp$observeWrittenSlot(CallbackInfo ci) { SodiumQuadTrace.markRewrite(writeToIndex, csp$lineage); }
}
