package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.PreviewMeshProbe;
import com.versyi.clientsideportals.transition.PortalTransitions;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Hud.class)
abstract class HudPortalCueMixin {
    // F1 skips the normal Fabric HUD layer, not the in-world arrival image.
    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void clientSidePortals$drawArrivalWithoutHud(GuiGraphicsExtractor graphics, DeltaTracker delta,
                                                        CallbackInfo ci) {
        PortalTransitions.revealWithHiddenHud(Minecraft.getInstance(), graphics);
    }

    @ModifyVariable(method = "extractPortalOverlay", argsOnly = true, at = @At("HEAD"), ordinal = 0)
    private float clientSidePortals$keepFaintCue(float intensity) {
        return PreviewMeshProbe.preparedLocalCrossing(Minecraft.getInstance()) ? Math.min(intensity, 0.18f) : intensity;
    }
}
