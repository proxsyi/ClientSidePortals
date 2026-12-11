package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.DefaultEndNestedCrossingTest;
import com.versyi.clientsideportals.snapshot.NetherLanding;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "com.versyi.clientsideportals.snapshot.PreviewSession")
abstract class DefaultEndNestedRetention {
    @Inject(method = "retainEndArrival", at = @At("HEAD"))
    private static void csp$testEndRetentionStart(Minecraft client, ClientLevel destination, BlockPos tile,
                                                   NetherLanding landing, CallbackInfoReturnable<Object> info) {
        DefaultEndNestedCrossingTest.retentionEvent("End retention input", client, destination, landing, false);
    }

    @Inject(method = "retainEndArrival", at = @At("RETURN"))
    private static void csp$testEndRetentionResult(Minecraft client, ClientLevel destination, BlockPos tile,
                                                    NetherLanding landing, CallbackInfoReturnable<Object> info) {
        DefaultEndNestedCrossingTest.retentionEvent("End retention result", client, destination, landing, info.getReturnValue() != null);
    }

    @Inject(method = "retainPip", at = @At("RETURN"))
    private static void csp$testEndGraphRetentionResult(CallbackInfoReturnable<Object> info) {
        DefaultEndNestedCrossingTest.retentionEvent("Graph retention result", Minecraft.getInstance(),
                null, null, info.getReturnValue() != null);
    }
}
