package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.IrisRenderBridge;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Optional diagnostic bracket around the pinned Iris shadow pass. No renderer writes. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.shadows.ShadowRenderer", remap = false)
abstract class IrisShadowMatrixTraceMixin {
    @Inject(method = "renderShadows", at = @At("HEAD"), require = 0)
    private void csp$traceShadowEntry(@Coerce Object levelRenderer, Camera camera,
                                      CameraRenderState state, CallbackInfo ci) {
        IrisRenderBridge.traceShadowMatrix(true, state);
    }

    @Inject(method = "renderShadows", at = @At("RETURN"), require = 0)
    private void csp$traceShadowRestore(@Coerce Object levelRenderer, Camera camera,
                                        CameraRenderState state, CallbackInfo ci) {
        IrisRenderBridge.traceShadowMatrix(false, state);
    }
}
