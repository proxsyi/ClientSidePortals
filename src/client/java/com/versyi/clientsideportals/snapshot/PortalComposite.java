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
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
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
                    .build())
            .withVertexBinding(0, DefaultVertexFormat.POSITION)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT)
            .withDepthStencilState(DepthStencilState.DEFAULT)
            .withCull(false)
            .build());

    private static final int[] QUAD_TRIANGLES = {0, 1, 2, 0, 2, 3};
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
        drawTiles(encoder, preview, host, clipFromLocal, quads, reveal, null, null);
    }

    static void drawHeld(CommandEncoder encoder, RenderTarget preview, RenderTarget host, Matrix4f clipFromLocal,
                         List<? extends List<? extends Vector3fc>> quads,
                         Matrix4f previousClip, PortalRasterWindow previousWindow) {
        drawTiles(encoder, preview, host, clipFromLocal, quads, 0, previousClip, previousWindow);
    }

    private static void drawTiles(CommandEncoder encoder, RenderTarget preview, RenderTarget host, Matrix4f clipFromLocal,
                                  List<? extends List<? extends Vector3fc>> quads, float reveal,
                                  Matrix4f previousClip, PortalRasterWindow previousWindow) {
        if (preview == host || !host.hasDepth() || quads.isEmpty() || quads.size() > MAX_QUADS
                || quads.stream().anyMatch(quad -> quad.size() != 4)) {
            throw new IllegalArgumentException("Compositing requires separate targets, host depth and aperture quads");
        }
        int vertexCount = quads.size() * QUAD_TRIANGLES.length;
        var heap = encoder.transientMemory();
        GpuBufferSlice vertices;
        GpuBufferSlice view;
        try (var mapped = heap.allocateGpuMapped(vertexCount * 3 * Float.BYTES, 16, GpuBuffer.USAGE_VERTEX)) {
            int i = 0;
            for (var quad : quads) {
                for (int index : QUAD_TRIANGLES) {
                    var p = quad.get(index);
                    mapped.data().putFloat(i, p.x()).putFloat(i + 4, p.y()).putFloat(i + 8, p.z());
                    i += 12;
                }
            }
            vertices = mapped.slice();
        }
        try (var mapped = heap.allocateGpuMapped(160, RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment(), GpuBuffer.USAGE_UNIFORM)) {
            clipFromLocal.get(0, mapped.data());
            mapped.data().putFloat(64, host.width).putFloat(68, host.height).putFloat(72, reveal)
                    .putFloat(76, previousClip == null ? 0 : 1);
            (previousClip == null ? clipFromLocal : previousClip).get(80, mapped.data());
            var safe = previousWindow == null ? new PortalRasterWindow(0, 0, host.width, host.height) : previousWindow;
            mapped.data().putFloat(144, (safe.x() + 0.5f) / host.width)
                    .putFloat(148, (safe.y() + 0.5f) / host.height)
                    .putFloat(152, (safe.x() + safe.width() - 0.5f) / host.width)
                    .putFloat(156, (safe.y() + safe.height() - 0.5f) / host.height);
            view = mapped.slice();
        }
        var pipeline = RenderSystem.getCompiledPipeline(PIPELINE);
        try (var pass = encoder.createRenderPass(() -> "Portal aperture composite", host.getColorTextureView(),
                Optional.empty(), host.getDepthTextureView(), OptionalDouble.empty())) {
            pass.setPipeline(pipeline);
            pass.setUniform("ApertureView", view);
            pass.setUniform("PortalColor", preview.getColorTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.setVertexBuffer(0, vertices);
            pass.draw(vertexCount, 1, 0, 0);
        }
    }
}
