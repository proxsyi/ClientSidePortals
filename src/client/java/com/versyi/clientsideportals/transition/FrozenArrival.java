package com.versyi.clientsideportals.transition;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import org.joml.Matrix3x2f;

/** One GPU-only copy, independent of the source preview's lifetime and drawn without pixel breakup. */
final class FrozenArrival {
    private final TextureTarget target;

    private FrozenArrival(TextureTarget target) {
        this.target = target;
    }

    static FrozenArrival copy(RenderTarget source) {
        if (source == null || source.getColorTexture() == null) return null;
        var target = new TextureTarget("Instant portal arrival preview", source.width, source.height,
                source.getColorTexture().getFormat(), null);
        try {
            target.copyColorFrom(source);
            return new FrozenArrival(target);
        } catch (RuntimeException ex) {
            target.destroyBuffers();
            throw ex;
        }
    }

    void draw(GuiGraphicsExtractor graphics, int alpha) {
        if (alpha <= 0 || graphics.guiWidth() <= 0 || graphics.guiHeight() <= 0) return;
        var texture = TextureSetup.singleTexture(target.getColorTextureView(),
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
        // Invert V like vanilla's GUI picture-in-picture blit of a world render target.
        graphics.guiRenderState.addGuiElement(new BlitRenderState(RenderPipelines.GUI_TEXTURED, texture,
                new Matrix3x2f(graphics.pose()), 0, 0, graphics.guiWidth(), graphics.guiHeight(),
                0, 1, 1, 0, (alpha << 24) | 0x00ffffff, null));
    }

    void retire() {
        RenderSystem.queueFencedTask(target::destroyBuffers);
    }
}
