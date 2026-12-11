package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.EndLoadingWitness;
import com.versyi.clientsideportals.transition.PortalTransitions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PortalTransitions.class)
abstract class EndLoadingExtractionWitness {
    @Inject(method = "loading", at = @At("RETURN"))
    private static void clientSidePortals$observeBackground(Minecraft client, GuiGraphicsExtractor graphics,
                                                            LevelLoadingScreen.Reason reason,
                                                            CallbackInfoReturnable<Boolean> ci) {
        observe(client, reason, false, ci.getReturnValueZ());
    }

    @Inject(method = "replaceLoadingForeground", at = @At("RETURN"))
    private static void clientSidePortals$observeForeground(Minecraft client, GuiGraphicsExtractor graphics,
                                                            LevelLoadingScreen.Reason reason,
                                                            CallbackInfoReturnable<Boolean> ci) {
        observe(client, reason, true, ci.getReturnValueZ());
    }

    @org.spongepowered.asm.mixin.Unique
    private static void observe(Minecraft client, LevelLoadingScreen.Reason reason, boolean foreground,
                                boolean replaced) {
        if (reason != LevelLoadingScreen.Reason.END_PORTAL || client.level == null) return;
        EndLoadingWitness.observe(client.level.dimension(), PortalTransitions.endLoadingPhase(client, reason),
                foreground, replaced);
    }
}
