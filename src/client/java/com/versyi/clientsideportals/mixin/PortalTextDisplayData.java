package com.versyi.clientsideportals.mixin;

import net.minecraft.world.entity.Display.TextDisplay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(TextDisplay.class)
public interface PortalTextDisplayData {
    @Invoker("createFreshTextRenderState") TextDisplay.TextRenderState csp$readTextVisual();
}
