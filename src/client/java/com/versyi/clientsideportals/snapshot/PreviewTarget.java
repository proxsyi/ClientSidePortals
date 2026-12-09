package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.Collection;
import java.util.Optional;
import java.util.OptionalDouble;

final class PreviewTarget implements AutoCloseable {
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/snapshot_terrain");
    private static final RenderPipeline TERRAIN = terrain(false);
    private static final RenderPipeline TRANSLUCENT = terrain(true);

    private static RenderPipeline terrain(boolean transparent) {
        var layer = transparent ? ChunkSectionLayer.TRANSLUCENT : ChunkSectionLayer.SOLID;
        var builder = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/snapshot_" + layer.label()))
                .withVertexShader(SHADER).withFragmentShader(SHADER)
                .withBindGroupLayout(BindGroupLayout.builder()
                        .withUniform("PortalView", UniformType.UNIFORM_BUFFER)
                        .withUniform("Sampler0", UniformType.COMBINED_IMAGE_SAMPLER)
                        .withUniform("Sampler2", UniformType.COMBINED_IMAGE_SAMPLER)
                        .build())
                .withVertexBinding(0, layer.vertexFormat())
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withCull(false);
        if (transparent) builder.withShaderDefine("PORTAL_TRANSLUCENT")
                .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                .withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false));
        else builder.withColorTargetState(ColorTargetState.DEFAULT).withDepthStencilState(DepthStencilState.DEFAULT);
        return RenderPipelines.register(builder.build());
    }

    private final TextureTarget target;

    // Explicit initialization before the game prepares shader pipelines.
    static void register() {}

    PreviewTarget(int width, int height) {
        target = new TextureTarget("Detached portal preview", width, height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
    }

    TextureTarget target() {
        return target;
    }

    void draw(Minecraft client, Collection<MeshData> opaqueMeshes, Matrix4f clip, Vector4f exitPlane) {
        draw(client, opaqueMeshes, null, null, clip, exitPlane, Vec3.ZERO);
    }

    void draw(Minecraft client, Collection<MeshData> opaqueMeshes, MeshData transparentMesh,
              MeshData.SortState sort, Matrix4f clip, Vector4f exitPlane, Vec3 eye) {
        draw(client, opaqueMeshes, transparentMesh, sort, clip, exitPlane, eye, null);
    }

    void draw(Minecraft client, Collection<MeshData> opaqueMeshes, MeshData transparentMesh,
              MeshData.SortState sort, Matrix4f clip, Vector4f exitPlane, Vec3 eye, PortalRasterWindow window) {
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        var heap = encoder.transientMemory();
        var layers = new java.util.ArrayList<Layer>();
        for (MeshData mesh : opaqueMeshes) layers.add(new Layer(
                heap.uploadGpu(mesh.vertexBuffer(), 16, GpuBuffer.USAGE_VERTEX), mesh.drawState().indexCount()));
        if (transparentMesh != null && sort != null) layers.add(new Layer(
                heap.uploadGpu(transparentMesh.vertexBuffer(), 16, GpuBuffer.USAGE_VERTEX),
                transparentMesh.drawState().indexCount(), 0, 0, 0, sort));
        drawUploaded(client, encoder, layers, clip, exitPlane, eye, window);
        encoder.submit();
    }

    void drawUploaded(Minecraft client, CommandEncoder encoder,
                      Collection<Layer> layers, Matrix4f clip, Vector4f exitPlane, Vec3 eye) {
        drawUploaded(client, encoder, layers, clip, exitPlane, eye, null);
    }

    void drawUploaded(Minecraft client, CommandEncoder encoder, Collection<Layer> layers,
                      Matrix4f clip, Vector4f exitPlane, Vec3 eye, PortalRasterWindow window) {
        var heap = encoder.transientMemory();
        var shader = RenderSystem.getCompiledPipeline(TERRAIN);
        var atlas = client.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
        var sample = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        var sequential = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        var order = new java.util.ArrayList<>(layers);
        order.sort(java.util.Comparator.comparing((Layer layer) -> layer.sort != null)
                .thenComparingDouble(layer -> layer.sort == null ? 0
                        : -eye.distanceToSqr(layer.x + 8, layer.y + 8, layer.z + 8)));
        int opaqueIndices = order.stream().filter(layer -> layer.sort == null).mapToInt(Layer::indices).max().orElse(0);
        if (opaqueIndices != 0) sequential.getBuffer(opaqueIndices);
        var draws = new java.util.ArrayList<Draw>(layers.size());
        int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        int stride = (80 + alignment - 1) / alignment * alignment;
        // Finish index mappings before opening the shared uniform allocation.
        var indexSlices = new GpuBufferSlice[order.size()];
        for (int i = 0; i < order.size(); i++) {
            Layer layer = order.get(i);
            if (layer.sort == null) continue;
            try (var indices = heap.allocateGpuMapped(layer.indices() * layer.sort.indexType().bytes, 4, GpuBuffer.USAGE_INDEX)) {
                layer.sort.writeSortedIndexBuffer(indices.data(), VertexSorting.byDistance((float) eye.x - layer.x,
                        (float) eye.y - layer.y, (float) eye.z - layer.z));
                indexSlices[i] = indices.slice();
            }
        }
        if (!order.isEmpty()) {
            try (var uniforms = heap.allocateGpuMapped((long) stride * (order.size() - 1) + 80, alignment,
                    GpuBuffer.USAGE_UNIFORM)) {
                var transform = new Matrix4f();
                var shiftedPlane = new Vector4f();
                for (int i = 0; i < order.size(); i++) {
                    Layer layer = order.get(i);
                    int offset = i * stride;
                    transform.set(clip).translate(layer.x(), layer.y(), layer.z()).get(offset, uniforms.data());
                    shiftedPlane.set(exitPlane);
                    shiftedPlane.w += exitPlane.x * layer.x() + exitPlane.y * layer.y() + exitPlane.z * layer.z();
                    shiftedPlane.get(offset + 64, uniforms.data());
                    draws.add(new Draw(layer, uniforms.slice().slice(offset, 80), indexSlices[i]));
                }
            }
        }
        try (var pass = encoder.createRenderPass(() -> "Portal snapshot terrain",
                target.getColorTextureView(), Optional.of(new Vector4f(0.1f, 0.04f, 0.2f, 1.0f)),
                target.getDepthTextureView(), OptionalDouble.of(RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE))) {
            if (window != null) pass.enableScissor(window.x(), window.y(), window.width(), window.height());
            boolean transparent = false;
            pass.setPipeline(shader);
            pass.setUniform("Sampler0", atlas, sample);
            pass.setUniform("Sampler2", client.gameRenderer.levelLightmap(), sample);
            if (opaqueIndices != 0) pass.setIndexBuffer(sequential.getBuffer(), sequential.type());
            for (Draw draw : draws) {
                Layer layer = draw.layer;
                if (draw.indices != null) {
                    if (!transparent) {
                        transparent = true;
                        pass.setPipeline(RenderSystem.getCompiledPipeline(TRANSLUCENT));
                        pass.setUniform("Sampler0", atlas, sample);
                        pass.setUniform("Sampler2", client.gameRenderer.levelLightmap(), sample);
                    }
                    pass.setIndexBuffer(draw.indices.buffer(), layer.sort.indexType());
                }
                pass.setUniform("PortalView", draw.uniforms);
                pass.setVertexBuffer(0, layer.vertices());
                int first = draw.indices == null ? 0 : Math.toIntExact(draw.indices.offset() / layer.sort.indexType().bytes);
                pass.drawIndexed(layer.indices(), 1, first, 0, 0);
            }
        }
    }

    record Layer(GpuBufferSlice vertices, int indices, float x, float y, float z, MeshData.SortState sort) {
        Layer(GpuBufferSlice vertices, int indices) {
            this(vertices, indices, 0, 0, 0, null);
        }
    }

    private record Draw(Layer layer, GpuBufferSlice uniforms, GpuBufferSlice indices) {}

    @Override public void close() {
        target.destroyBuffers();
    }
}
