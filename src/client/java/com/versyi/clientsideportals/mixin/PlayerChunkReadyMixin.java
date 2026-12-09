package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.transition.PortalTransitions;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Bypass only the player-section mesh gate, never the server-packet gate before it. */
@Mixin(targets = "net.minecraft.client.multiplayer.LevelLoadTracker$WaitingForPlayerChunk")
abstract class PlayerChunkReadyMixin {
    @Inject(method = "isReady", at = @At("RETURN"), cancellable = true)
    private void clientSidePortals$renderLoading(CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && PortalTransitions.canUseAuthoritativeTerrain(Minecraft.getInstance())) {
            cir.setReturnValue(true);
        }
    }
}
