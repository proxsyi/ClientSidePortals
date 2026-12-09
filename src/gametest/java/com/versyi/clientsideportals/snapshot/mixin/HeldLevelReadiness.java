package com.versyi.clientsideportals.snapshot.mixin;

import net.minecraft.client.multiplayer.LevelLoadTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Test mod only: let native tracking finish, then hold its reported readiness until released. */
@Mixin(LevelLoadTracker.class)
abstract class HeldLevelReadiness {
    @Unique private static final String CSP_HOLD = "clientSidePortals.testHoldLevelReadiness";

    @Inject(method = "isLevelReady", at = @At("RETURN"), cancellable = true)
    private void clientSidePortals$hold(CallbackInfoReturnable<Boolean> ci) {
        if (ci.getReturnValueZ() && Boolean.getBoolean(CSP_HOLD)) ci.setReturnValue(false);
    }
    @Inject(method = "getPlayerCompiledSectionCallback", at = @At("RETURN"), cancellable = true)
    private void clientSidePortals$holdArrivalMesh(CallbackInfoReturnable<Runnable> ci) {
        if (ci.getReturnValue() != null && Boolean.getBoolean("clientSidePortals.testHoldArrivalSectionCallback")) {
            ci.setReturnValue(() -> {});
        }
    }
}
