package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.transition.PortalTransitions;
import com.versyi.clientsideportals.transition.PortalTransitions.ReloadStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.gl.shader.ProgramCreator", remap = false)
abstract class ProgramArrivalReloadTraceMixin {
    @Inject(method = "create", at = @At(value = "INVOKE", target =
            "Lcom/mojang/renderpearl/backend/opengl/GlStateManager;glLinkProgram(I)V"))
    private static void csp$beforeLink(CallbackInfoReturnable<Integer> cir) {
        PortalTransitions.traceReloadStage(ReloadStage.GL_PROGRAM_LINK, true);
    }

    @Inject(method = "create", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lcom/mojang/renderpearl/backend/opengl/GlStateManager;glLinkProgram(I)V"))
    private static void csp$afterLink(CallbackInfoReturnable<Integer> cir) {
        PortalTransitions.traceReloadStage(ReloadStage.GL_PROGRAM_LINK, false);
    }

    @Inject(method = "create", at = @At(value = "INVOKE", target =
            "Lnet/irisshaders/iris/gl/IrisRenderSystem;getProgramInfoLog(I)Ljava/lang/String;"))
    private static void csp$beforeInfoLog(CallbackInfoReturnable<Integer> cir) {
        PortalTransitions.traceReloadStage(ReloadStage.GL_PROGRAM_STATUS, true);
    }

    @Inject(method = "create", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/irisshaders/iris/gl/IrisRenderSystem;getProgramInfoLog(I)Ljava/lang/String;"))
    private static void csp$afterInfoLog(CallbackInfoReturnable<Integer> cir) {
        PortalTransitions.traceReloadStage(ReloadStage.GL_PROGRAM_STATUS, false);
    }

    @Inject(method = "create", at = @At(value = "INVOKE", target =
            "Lcom/mojang/renderpearl/backend/opengl/GlStateManager;glGetProgrami(II)I"))
    private static void csp$beforeStatus(CallbackInfoReturnable<Integer> cir) {
        PortalTransitions.traceReloadStage(ReloadStage.GL_PROGRAM_STATUS, true);
    }

    @Inject(method = "create", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lcom/mojang/renderpearl/backend/opengl/GlStateManager;glGetProgrami(II)I"))
    private static void csp$afterStatus(CallbackInfoReturnable<Integer> cir) {
        PortalTransitions.traceReloadStage(ReloadStage.GL_PROGRAM_STATUS, false);
    }
}
