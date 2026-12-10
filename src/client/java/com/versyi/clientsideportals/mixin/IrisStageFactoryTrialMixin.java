package com.versyi.clientsideportals.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.versyi.clientsideportals.compat.IrisScopedStageTrial;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

import java.util.function.Function;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.PipelineManager", remap = false)
abstract class IrisStageFactoryTrialMixin {
    @WrapOperation(method = "preparePipeline", at = @At(value = "INVOKE", target =
            "Ljava/util/function/Function;apply(Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object csp$scopedIrisFactory(Function<?, ?> factory, Object destination, Operation<Object> original) {
        return IrisScopedStageTrial.construct(destination, () -> original.call(factory, destination));
    }
}
