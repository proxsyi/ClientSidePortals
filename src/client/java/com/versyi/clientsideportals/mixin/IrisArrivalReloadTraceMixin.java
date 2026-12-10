package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.compat.IrisCompileDuplicateTrace;
import com.versyi.clientsideportals.transition.PortalTransitions;
import com.versyi.clientsideportals.transition.PortalTransitions.ReloadStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.PipelineManager", remap = false)
abstract class IrisArrivalReloadTraceMixin {
    @Inject(method = "destroyPipeline", at = @At("HEAD"))
    private void csp$beforeDestroy(CallbackInfo ci) { PortalTransitions.traceReloadStage(ReloadStage.IRIS_DESTROY, true); }

    @Inject(method = "destroyPipeline", at = @At("RETURN"))
    private void csp$afterDestroy(CallbackInfo ci) { PortalTransitions.traceReloadStage(ReloadStage.IRIS_DESTROY, false); }

    @Inject(method = "preparePipeline", at = @At("HEAD"))
    private void csp$beforePrepare(@Coerce Object dimension, CallbackInfoReturnable<?> cir) {
        PortalTransitions.traceReloadStage(ReloadStage.IRIS_PREPARE, true);
        if (PortalTransitions.hasArrivalReloadPacketTrace()) IrisCompileDuplicateTrace.beginScope(dimension);
    }

    @Inject(method = "preparePipeline", at = @At("RETURN"))
    private void csp$afterPrepare(CallbackInfoReturnable<?> cir) {
        IrisCompileDuplicateTrace.endScope();
        PortalTransitions.traceReloadStage(ReloadStage.IRIS_PREPARE, false);
    }
}
