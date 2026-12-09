package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.PreviewMeshProbe;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(Hud.class)
abstract class HudPortalCueMixin {
    @ModifyVariable(method = "extractPortalOverlay", argsOnly = true, at = @At("HEAD"), ordinal = 0)
    private float clientSidePortals$keepFaintCue(float intensity) {
        return PreviewMeshProbe.preparedLocalCrossing(Minecraft.getInstance()) ? Math.min(intensity, 0.18f) : intensity;
    }
}
