package com.versyi.clientsideportals.transition;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.resources.Identifier;
import org.joml.Matrix3x2f;

/** Draw the destination render target extracted for the current camera. */
final class ArrivalOverlay {
    private static final RenderPipeline TIMED_PIXELS = RenderPipelines.register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/arrival_pixels"))
            .withVertexShader("core/position_tex_color")
            .withFragmentShader(Identifier.fromNamespaceAndPath("client_side_portals", "core/arrival_pixels"))
            .withBindGroupLayout(BindGroupLayouts.GLOBALS)
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            .build());

    private ArrivalOverlay() {}

    static void register() {}

    static void draw(RenderTarget target, GuiGraphicsExtractor graphics, int alpha) {
        draw(target, graphics, alpha, RenderPipelines.GUI_TEXTURED);
    }

    static void drawTimedPixels(RenderTarget target, GuiGraphicsExtractor graphics, int alpha) {
        // Keep the untouched endpoint pixel-for-pixel identical to the moving
        // snapshot. The shader is only needed while there is a dissolve.
        draw(target, graphics, alpha, alpha < 255 ? TIMED_PIXELS : RenderPipelines.GUI_TEXTURED);
    }

    private static void draw(RenderTarget target, GuiGraphicsExtractor graphics, int alpha, RenderPipeline pipeline) {
        if (alpha <= 0 || graphics.guiWidth() <= 0 || graphics.guiHeight() <= 0) return;
        var texture = TextureSetup.singleTexture(target.getColorTextureView(),
                RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
        // Invert V like vanilla's GUI picture-in-picture blit of a world render target.
        graphics.guiRenderState.addGuiElement(new BlitRenderState(pipeline, texture,
                new Matrix3x2f(graphics.pose()), 0, 0, graphics.guiWidth(), graphics.guiHeight(),
                0, 1, 1, 0, (alpha << 24) | 0x00ffffff, null));
    }

}
