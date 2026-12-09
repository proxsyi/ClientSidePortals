package com.versyi.clientsideportals.transition;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import org.joml.Matrix3x2f;

/** Draw the destination render target extracted for the current camera. */
final class ArrivalOverlay {
    private ArrivalOverlay() {}

    static void draw(RenderTarget target, GuiGraphicsExtractor graphics, int alpha) {
        if (alpha <= 0 || graphics.guiWidth() <= 0 || graphics.guiHeight() <= 0) return;
        var texture = TextureSetup.singleTexture(target.getColorTextureView(),
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
        // Invert V like vanilla's GUI picture-in-picture blit of a world render target.
        graphics.guiRenderState.addGuiElement(new BlitRenderState(RenderPipelines.GUI_TEXTURED, texture,
                new Matrix3x2f(graphics.pose()), 0, 0, graphics.guiWidth(), graphics.guiHeight(),
                0, 1, 1, 0, (alpha << 24) | 0x00ffffff, null));
    }

}
