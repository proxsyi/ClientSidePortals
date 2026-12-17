package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.PreviewStartupGate;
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

    // First-playable-frame gate: when the player spawns already facing a
    // portal and its JOIN preview session has not drawn its first native
    // frame yet, keep the loading screen up instead of flashing the vanilla
    // portal for the opening frames. Releases immediately once drawn (or on
    // the gate's failsafe); ordinary worlds are never held.
    @Inject(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/LevelLoadingScreen;onClose()V"),
            cancellable = true)
    private void clientSidePortals$holdForFirstPreview(CallbackInfo ci) {
        if (PreviewStartupGate.holdLoadingScreen()) ci.cancel();
    }
}
