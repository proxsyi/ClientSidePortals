package com.versyi.clientsideportals.snapshot.mixin;

import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(CreateWorldScreen.class)
abstract class CustomDimensionWorldCreation {
    // A freshly generated disposable fourth dimension has an experimental registry
    // lifecycle. Allow only this opt-in fixture's world to proceed; never ship this mixin.
    @ModifyArg(method = "onCreate", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/gui/screens/worldselection/WorldOpenFlows;confirmWorldCreation("
            + "Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/gui/screens/worldselection/CreateWorldScreen;"
            + "Lcom/mojang/serialization/Lifecycle;Ljava/lang/Runnable;Z)V"), index = 4)
    private boolean allowCustomDimensionFixture(boolean vanilla) {
        return vanilla || Boolean.getBoolean("clientSidePortals.testCustomDimension");
    }
}
