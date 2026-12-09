package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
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
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.Collection;
import java.util.Optional;
import java.util.OptionalDouble;

final class PreviewTarget implements AutoCloseable {
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/snapshot_terrain");
    private static final RenderPipeline TERRAIN = RenderPipelines.register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/snapshot_terrain"))
            .withVertexShader(SHADER).withFragmentShader(SHADER)
            .withBindGroupLayout(BindGroupLayout.builder()
                    .withUniform("PortalView", UniformType.UNIFORM_BUFFER)
                    .withUniform("Sampler0", UniformType.COMBINED_IMAGE_SAMPLER)
                    .withUniform("Sampler2", UniformType.COMBINED_IMAGE_SAMPLER)
                    .build())
            .withVertexBinding(0, ChunkSectionLayer.SOLID.vertexFormat())
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT)
            .withDepthStencilState(DepthStencilState.DEFAULT)
            .withCull(false)
            .build());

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
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        var heap = encoder.transientMemory();
        var layers = opaqueMeshes.stream().map(mesh -> new Layer(
                heap.uploadGpu(mesh.vertexBuffer(), 16, GpuBuffer.USAGE_VERTEX),
                mesh.drawState().indexCount())).toList();
        drawLayers(client, encoder, layers, clip, exitPlane);
    }

    void drawUploaded(Minecraft client, Collection<Layer> layers, Matrix4f clip, Vector4f exitPlane) {
        drawLayers(client, RenderSystem.getDevice().createCommandEncoder(), layers, clip, exitPlane);
    }

    private void drawLayers(Minecraft client, com.mojang.renderpearl.api.commands.CommandEncoder encoder,
                            Collection<Layer> layers, Matrix4f clip, Vector4f exitPlane) {
        var heap = encoder.transientMemory();
        var shader = RenderSystem.getCompiledPipeline(TERRAIN);
        var atlas = client.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
        var sample = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        var sequential = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        sequential.getBuffer(layers.stream().mapToInt(Layer::indices).max().orElseThrow());
        var transforms = new java.util.ArrayList<GpuBufferSlice>(layers.size());
        int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        for (Layer layer : layers) {
            try (var uniforms = heap.allocateGpuMapped(80, alignment, GpuBuffer.USAGE_UNIFORM)) {
                new Matrix4f(clip).translate(layer.x(), layer.y(), layer.z()).get(0, uniforms.data());
                var shiftedPlane = new Vector4f(exitPlane);
                shiftedPlane.w += exitPlane.x * layer.x() + exitPlane.y * layer.y() + exitPlane.z * layer.z();
                shiftedPlane.get(64, uniforms.data());
                transforms.add(uniforms.slice());
            }
        }
        try (var pass = encoder.createRenderPass(() -> "Portal snapshot terrain",
                target.getColorTextureView(), Optional.of(new Vector4f(0.1f, 0.04f, 0.2f, 1.0f)),
                target.getDepthTextureView(), OptionalDouble.of(RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE))) {
            pass.setPipeline(shader);
            pass.setUniform("Sampler0", atlas, sample);
            pass.setUniform("Sampler2", client.gameRenderer.levelLightmap(), sample);
            pass.setIndexBuffer(sequential.getBuffer(), sequential.type());
            int i = 0;
            for (Layer layer : layers) {
                pass.setUniform("PortalView", transforms.get(i++));
                pass.setVertexBuffer(0, layer.vertices());
                pass.drawIndexed(layer.indices(), 1, 0, 0, 0);
            }
        }
        encoder.submit();
    }

    record Layer(GpuBufferSlice vertices, int indices, float x, float y, float z) {
        Layer(GpuBufferSlice vertices, int indices) {
            this(vertices, indices, 0, 0, 0);
        }
    }

    @Override public void close() {
        target.destroyBuffers();
    }
}
