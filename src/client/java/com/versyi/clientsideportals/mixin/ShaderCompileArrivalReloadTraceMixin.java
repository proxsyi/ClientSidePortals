package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.compat.IrisCompileDuplicateTrace;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.programs.ShaderCreator", remap = false)
abstract class ShaderCompileArrivalReloadTraceMixin {
    @Inject(method = "createShader", at = @At(value = "INVOKE", target =
            "Lcom/mojang/renderpearl/backend/opengl/GlStateManager;glCompileShader(I)V"))
    private static void csp$beforeCompile(String name, @Coerce Object type, String source,
                                          CallbackInfoReturnable<Integer> cir) {
        IrisCompileDuplicateTrace.beginCompile(type, source);
    }

    @Inject(method = "createShader", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lcom/mojang/renderpearl/backend/opengl/GlStateManager;glCompileShader(I)V"))
    private static void csp$afterCompile(CallbackInfoReturnable<Integer> cir) {
        IrisCompileDuplicateTrace.endCompile();
    }
}
