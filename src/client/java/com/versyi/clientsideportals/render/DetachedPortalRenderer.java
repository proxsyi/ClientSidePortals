package com.versyi.clientsideportals.render;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;

import java.util.Optional;
import java.util.OptionalDouble;

/** Samples a camera-aligned preview only on the aperture, using the host scene's depth. */
public final class DetachedPortalRenderer {
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/portal_aperture");
    private static final RenderPipeline PIPELINE = pipeline(SHADER, "portal_aperture");
    private static final class CropPipeline {
        static final RenderPipeline PIPELINE = pipeline(
                Identifier.fromNamespaceAndPath("client_side_portals", "core/portal_aperture_crop"),
                "portal_aperture_crop");
    }

    private static RenderPipeline pipeline(Identifier shader, String path) {
        return RenderPipelines.register(RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/" + path))
                .withVertexShader(shader).withFragmentShader(shader)
                .withBindGroupLayout(BindGroupLayout.builder()
                        .withUniform("ApertureView", UniformType.UNIFORM_BUFFER)
                        .withUniform("PortalColor", UniformType.COMBINED_IMAGE_SAMPLER)
                        .withUniform("VanillaFilm", UniformType.COMBINED_IMAGE_SAMPLER)
                        .build())
                .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withColorTargetState(ColorTargetState.DEFAULT)
                .withDepthStencilState(DepthStencilState.DEFAULT)
                .withCull(false)
                .build());
    }

    private static final Identifier PORTAL_SPRITE = Identifier.withDefaultNamespace("block/nether_portal");

    private DetachedPortalRenderer() {}

    public static void register() {}

    /** Native full-resolution offscreen color/depth; owners preserve the existing GPU fence policy. */
    public static final class Frame implements AutoCloseable {
        private final TextureTarget target;

        public Frame(int width, int height) {
            target = new TextureTarget("Detached portal preview", width, height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
        }

        public TextureTarget target() { return target; }

        @Override public void close() { target.destroyBuffers(); }
    }

    public static PortalDrawRequest.Film film(Minecraft client, float opacity, int columns, int rows) {
        if (client != null && opacity > 0
                && client.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS) instanceof TextureAtlas atlas) {
            var sprite = atlas.getSprite(PORTAL_SPRITE);
            if (sprite != atlas.missingSprite()) {
                // The native atlas lookup also marks the sprite active in Sodium.
                atlas.getSprite(PORTAL_SPRITE);
                return new PortalDrawRequest.Film(atlas.getTextureView(), sprite.getU0(), sprite.getV0(),
                        sprite.getU1(), sprite.getV1(), opacity, columns, rows);
            }
        }
        return new PortalDrawRequest.Film(null, 0, 0, 1, 1, 0, columns, rows);
    }

    public static void compose(PortalDrawRequest request) {
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        compose(encoder, request);
        encoder.submit();
    }

    /** Records rendering only. The caller still orders scene preparation, child frames and submission. */
    public static void compose(CommandEncoder encoder, PortalDrawRequest request) {
        var preview = request.source();
        var host = request.target();
        var geometry = request.geometry();
        var film = request.film();
        var filmTexture = film.atlas() == null ? preview.getColorTextureView() : film.atlas();
        var sampling = request.cropSampling();
        int vertexCount = geometry.vertexCount();
        var heap = encoder.transientMemory();
        GpuBufferSlice vertices;
        GpuBufferSlice view;
        try (var mapped = heap.allocateGpuMapped(geometry.vertexBytes(), 16, GpuBuffer.USAGE_VERTEX)) {
            geometry.writeVertices(mapped.data());
            vertices = mapped.slice();
        }
        try (var mapped = heap.allocateGpuMapped(sampling == null ? 112 : 144, RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment(), GpuBuffer.USAGE_UNIFORM)) {
            geometry.writeClip(mapped.data());
            mapped.data().putFloat(64, host.width).putFloat(68, host.height).putFloat(72, request.reveal())
                    .putFloat(76, film.atlas() == null ? 0 : film.opacity());
            mapped.data().putFloat(80, film.u0()).putFloat(84, film.v0()).putFloat(88, film.u1()).putFloat(92, film.v1())
                    .putFloat(96, film.columns()).putFloat(100, film.rows()).putFloat(104, geometry.stable() ? 1 : 0).putFloat(108, 0);
            if (sampling != null)
                mapped.data().putInt(112, sampling.parentReference().width()).putInt(116, sampling.parentReference().height())
                        .putInt(120, sampling.parentX()).putInt(124, sampling.parentY())
                        .putInt(128, sampling.sourceReference().width()).putInt(132, sampling.sourceReference().height())
                        .putInt(136, sampling.sourceX()).putInt(140, sampling.sourceY());
            view = mapped.slice();
        }
        var pipeline = RenderSystem.getCompiledPipeline(sampling == null ? PIPELINE : CropPipeline.PIPELINE);
        try (var pass = encoder.createRenderPass(() -> "Portal aperture composite", host.getColorTextureView(),
                Optional.empty(), host.getDepthTextureView(), OptionalDouble.empty())) {
            pass.setPipeline(pipeline);
            pass.setUniform("ApertureView", view);
            pass.setUniform("PortalColor", preview.getColorTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.setUniform("VanillaFilm", filmTexture,
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.setVertexBuffer(0, vertices);
            pass.draw(vertexCount, 1, 0, 0);
        }
    }
}
