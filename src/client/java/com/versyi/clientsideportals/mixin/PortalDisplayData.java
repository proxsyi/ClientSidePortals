package com.versyi.clientsideportals.mixin;

import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Display.class)
public interface PortalDisplayData {
    @Invoker("createFreshRenderState") Display.RenderState csp$readDisplayVisual();
    @Accessor("interpolationDuration") int csp$visualInterpolationDuration();
    @Accessor("interpolationStartClientTick") long csp$visualInterpolationStart();
    @Invoker("getViewRange") float csp$readViewRange();
}
