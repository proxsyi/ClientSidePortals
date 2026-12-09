package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.transition.PortalTransitions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelLoadingScreen.class)
abstract class LevelLoadingScreenMixin {
    @Shadow private LevelLoadingScreen.Reason reason;

    @Inject(method = "extractBackground", at = @At("HEAD"), cancellable = true)
    private void clientSidePortals$veil(GuiGraphicsExtractor graphics, int x, int y, float tick, CallbackInfo ci) {
        if (PortalTransitions.loading(Minecraft.getInstance(), graphics, reason)) ci.cancel();
    }

    // Preserve vanilla widget extraction and accessibility narration. If a confirmed
    // snapshot is actually visible, use its status instead of the native centered UI.
    @Inject(method = "extractRenderState", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/LevelLoadTracker;statusView()Lnet/minecraft/server/level/progress/ChunkLoadStatusView;"),
            cancellable = true)
    private void clientSidePortals$quietFastCrossing(GuiGraphicsExtractor graphics, int x, int y, float tick,
                                                     CallbackInfo ci) {
        if (PortalTransitions.replaceLoadingForeground(Minecraft.getInstance(), graphics, reason)) ci.cancel();
    }
}
