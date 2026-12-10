package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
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
import org.joml.Matrix4f;
import org.joml.Vector2fc;
import org.joml.Vector3fc;

import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

/** Samples a camera-aligned preview only on the aperture, using the host scene's depth. */
final class PortalComposite {
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/portal_aperture");
    private static final RenderPipeline PIPELINE = RenderPipelines.register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/portal_aperture"))
            .withVertexShader(SHADER).withFragmentShader(SHADER)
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

    private static final Identifier PORTAL_SPRITE = Identifier.withDefaultNamespace("block/nether_portal");
    private static final List<Identifier> ANIMATED_PORTAL = List.of(PORTAL_SPRITE);
    private static final int[] QUAD_TRIANGLES = {0, 1, 2, 0, 2, 3};
    private static final float[] QUAD_UV = {0, 1, 1, 1, 1, 0, 0, 0};
    private static final int MAX_QUADS = 128;

    private PortalComposite() {}

    static void register() {}

    static void draw(RenderTarget preview, RenderTarget host, Matrix4f clipFromLocal, List<Vector3fc> clockwise) {
        draw(preview, host, clipFromLocal, clockwise, 0);
    }

    static void draw(RenderTarget preview, RenderTarget host, Matrix4f clipFromLocal,
                     List<Vector3fc> clockwise, float reveal) {
        drawTiles(preview, host, clipFromLocal, List.of(clockwise), reveal);
    }

    static void drawTiles(RenderTarget preview, RenderTarget host, Matrix4f clipFromLocal,
                          List<? extends List<? extends Vector3fc>> quads, float reveal) {
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        drawTiles(encoder, preview, host, clipFromLocal, quads, reveal);
        encoder.submit();
    }

    static void drawTiles(CommandEncoder encoder, RenderTarget preview, RenderTarget host, Matrix4f clipFromLocal,
                          List<? extends List<? extends Vector3fc>> quads, float reveal) {
        drawTiles(encoder, preview, host, clipFromLocal, quads, reveal, null, 0, 1, 1);
    }

    static void drawTiles(CommandEncoder encoder, RenderTarget preview, RenderTarget host, Matrix4f clipFromLocal,
                          List<? extends List<? extends Vector3fc>> quads, float reveal,
                          Minecraft client, float filmOpacity, int columns, int rows) {
        drawTiles(encoder, preview, host, clipFromLocal, quads, reveal, client, filmOpacity, columns, rows, null);
    }

    static void drawStableTiles(CommandEncoder encoder, RenderTarget preview, RenderTarget host, Matrix4f clipFromLocal,
                          List<? extends List<? extends Vector3fc>> quads, List<List<Vector2fc>> apertureUvs) {
        drawTiles(encoder, preview, host, clipFromLocal, quads, 0, null, 0, 1, 1, apertureUvs);
    }

    private static void drawTiles(CommandEncoder encoder, RenderTarget preview, RenderTarget host, Matrix4f clipFromLocal,
                          List<? extends List<? extends Vector3fc>> quads, float reveal,
                          Minecraft client, float filmOpacity, int columns, int rows, List<List<Vector2fc>> apertureUvs) {
        if (apertureUvs != null && (apertureUvs.size() != quads.size()
                || apertureUvs.stream().anyMatch(quad -> quad.size() != 4)))
            throw new IllegalArgumentException("Stable portal UVs must match the aperture quads");
        if (preview == host || !host.hasDepth() || quads.isEmpty() || quads.size() > MAX_QUADS
                || quads.stream().anyMatch(quad -> quad.size() != 4)) {
            throw new IllegalArgumentException("Compositing requires separate targets, host depth and aperture quads");
        }
        var filmTexture = preview.getColorTextureView();
        float u0 = 0, v0 = 0, u1 = 1, v1 = 1;
        boolean hasFilm = false;
        if (client != null && filmOpacity > 0
                && client.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS) instanceof TextureAtlas atlas) {
            var sprite = atlas.getSprite(PORTAL_SPRITE);
            if (sprite != atlas.missingSprite()) {
                PreviewAnimatedSprites.markActive(client, ANIMATED_PORTAL);
                filmTexture = atlas.getTextureView();
                u0 = sprite.getU0();
                v0 = sprite.getV0();
                u1 = sprite.getU1();
                v1 = sprite.getV1();
                hasFilm = true;
            }
        }
        int vertexCount = quads.size() * QUAD_TRIANGLES.length;
        var heap = encoder.transientMemory();
        GpuBufferSlice vertices;
        GpuBufferSlice view;
        try (var mapped = heap.allocateGpuMapped(vertexCount * 5 * Float.BYTES, 16, GpuBuffer.USAGE_VERTEX)) {
            int i = 0;
            for (int q = 0; q < quads.size(); q++) {
                var quad = quads.get(q);
                for (int index : QUAD_TRIANGLES) {
                    var p = quad.get(index);
                    mapped.data().putFloat(i, p.x()).putFloat(i + 4, p.y()).putFloat(i + 8, p.z());
                    var uv = apertureUvs == null ? null : apertureUvs.get(q).get(index);
                    mapped.data().putFloat(i + 12, uv == null ? QUAD_UV[index * 2] : uv.x())
                            .putFloat(i + 16, uv == null ? QUAD_UV[index * 2 + 1] : uv.y());
                    i += 20;
                }
            }
            vertices = mapped.slice();
        }
        try (var mapped = heap.allocateGpuMapped(112, RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment(), GpuBuffer.USAGE_UNIFORM)) {
            clipFromLocal.get(0, mapped.data());
            mapped.data().putFloat(64, host.width).putFloat(68, host.height).putFloat(72, reveal)
                    .putFloat(76, hasFilm ? filmOpacity : 0);
            mapped.data().putFloat(80, u0).putFloat(84, v0).putFloat(88, u1).putFloat(92, v1)
                    .putFloat(96, columns).putFloat(100, rows).putFloat(104, apertureUvs == null ? 0 : 1).putFloat(108, 0);
            view = mapped.slice();
        }
        var pipeline = RenderSystem.getCompiledPipeline(PIPELINE);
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
