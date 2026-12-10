package com.versyi.clientsideportals.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.commands.RenderPass;
import net.minecraft.client.renderer.SkyRenderer;
import net.minecraft.world.level.MoonPhase;
import org.joml.Vector4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Draw vanilla celestial assets on an already-open detached render pass. */
@Mixin(SkyRenderer.class)
public interface NativeSkyDraw {
    @org.spongepowered.asm.mixin.gen.Accessor("topSkyBuffer")
    com.mojang.renderpearl.api.buffers.GpuBuffer csp$topDisc();

    @Invoker("renderSunriseAndSunset")
    void csp$drawDawn(RenderPass pass, PoseStack poses, float sunAngle, Vector4fc color);

    @Invoker("renderSunMoonAndStars")
    void csp$drawCelestials(RenderPass pass, PoseStack poses, float sun, float moon, float stars,
                           MoonPhase phase, float rainBrightness, float starBrightness);
}
