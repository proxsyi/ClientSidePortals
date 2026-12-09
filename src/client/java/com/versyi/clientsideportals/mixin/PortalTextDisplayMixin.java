package com.versyi.clientsideportals.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.versyi.clientsideportals.snapshot.PortalTexts;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.TextDisplayEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(targets = "net.minecraft.client.renderer.entity.DisplayRenderer$TextDisplayRenderer")
abstract class PortalTextDisplayMixin {
    @WrapMethod(method = "submitInner(Lnet/minecraft/client/renderer/entity/state/TextDisplayEntityRenderState;"
            + "Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;IF)V")
    private void csp$deferText(TextDisplayEntityRenderState state, PoseStack pose, SubmitNodeCollector collector,
                               int light, float progress, Operation<Void> original) {
        if (!PortalTexts.defer(state, pose, collector, target -> original.call(state, pose, target, light, progress)))
            original.call(state, pose, collector, light, progress);
    }
}
