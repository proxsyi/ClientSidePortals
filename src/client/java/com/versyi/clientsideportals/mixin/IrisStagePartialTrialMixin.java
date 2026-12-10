package com.versyi.clientsideportals.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.versyi.clientsideportals.compat.IrisScopedStageTrial;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.programs.PartialShader", remap = false)
abstract class IrisStagePartialTrialMixin {
    @WrapWithCondition(method = "detachIfValid", at = @At(value = "INVOKE", target =
            "Lcom/mojang/renderpearl/backend/opengl/GlStateManager;glDeleteShader(I)V"))
    private static boolean csp$deleteOnlyUnborrowedStage(int shader) {
        return IrisScopedStageTrial.normalDelete(shader);
    }
}
