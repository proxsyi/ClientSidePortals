package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.compat.IrisScopedStageTrial;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.programs.ShaderCreator", remap = false)
abstract class IrisStageCreatorTrialMixin {
    @Inject(method = "link", at = @At(value = "INVOKE", target =
            "Lcom/mojang/renderpearl/backend/opengl/GlStateManager;glCreateProgram()I"))
    private static void csp$observeNewProgram(CallbackInfoReturnable<?> cir) {
        IrisScopedStageTrial.programWitness(false);
    }

    @Inject(method = "link", at = @At(value = "INVOKE", target =
            "Lcom/mojang/renderpearl/backend/opengl/GlStateManager;glLinkProgram(I)V"))
    private static void csp$observeLink(CallbackInfoReturnable<?> cir) {
        IrisScopedStageTrial.programWitness(true);
    }

    @Inject(method = "createShader", at = @At("HEAD"), cancellable = true)
    private static void csp$borrowStage(String name, @Coerce Object type, String source, CallbackInfoReturnable<Integer> cir) {
        int shader = IrisScopedStageTrial.lookup(type, source);
        if (shader > 0) cir.setReturnValue(shader);
    }

    @Inject(method = "createShader", at = @At("RETURN"))
    private static void csp$ownCompiledStage(String name, @Coerce Object type, String source, CallbackInfoReturnable<Integer> cir) {
        IrisScopedStageTrial.compiled(type, source, cir.getReturnValueI());
    }

    @Inject(method = "attachIfValid", at = @At("HEAD"))
    private static void csp$recordAttach(int program, int shader, CallbackInfo ci) {
        IrisScopedStageTrial.beforeAttach(program, shader);
    }
}
