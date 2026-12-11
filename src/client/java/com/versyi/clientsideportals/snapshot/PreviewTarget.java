package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.compat.iris.NativeArrivalPipelines;
import com.versyi.clientsideportals.render.DetachedPortalRenderer;
import com.versyi.clientsideportals.render.PortalRasterWindow;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.versyi.clientsideportals.compat.sodium.SodiumOpaqueSampler;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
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
    private static final RenderPipeline SOLID = terrain(ChunkSectionLayer.SOLID);
    private static final RenderPipeline CUTOUT = terrain(ChunkSectionLayer.CUTOUT);
    private static final RenderPipeline TRANSLUCENT = terrain(ChunkSectionLayer.TRANSLUCENT);

    private static RenderPipeline terrain(ChunkSectionLayer layer) {
        boolean transparent = layer.translucent();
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
                // Vanilla crossed plants contain opposite faces on the same plane.
                // Keep native winding for cutout terrain so mirrored UVs do not z-fight.
                .withCull(!transparent);
        if (transparent) builder.withShaderDefine("PORTAL_TRANSLUCENT")
                .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                .withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false));
        else {
            if (layer == ChunkSectionLayer.CUTOUT) builder.withShaderDefine("PORTAL_CUTOUT");
            builder.withColorTargetState(ColorTargetState.DEFAULT).withDepthStencilState(DepthStencilState.DEFAULT);
        }
        return RenderPipelines.register(builder.build());
    }

    private static final int VIEW_BYTES = 128;
    private final DetachedPortalRenderer.Frame frame;
    private final TextureTarget target;
    private SnapshotLighting lighting;
    private SnapshotLighting renderedLighting;
    private net.minecraft.client.renderer.Lightmap lightmap;
    private float lastGamma = Float.NaN;
    private float lastBlockFactor = Float.NaN;

    // Explicit initialization before the game prepares shader pipelines.
    static void register() { DetachedSky.register(); UnreadySections.register(); }

    PreviewTarget(int width, int height) {
        this(width, height, null);
    }

    PreviewTarget(int width, int height, SnapshotLighting lighting) {
        this.lighting = lighting;
        frame = new DetachedPortalRenderer.Frame(width, height);
        target = frame.target();
    }

    void setLighting(SnapshotLighting next) {
        lighting = next;
    }

    com.mojang.renderpearl.api.textures.GpuTextureView lightmap(Minecraft client) {
        if (lighting == null) return client.gameRenderer.levelLightmap();
        if (lightmap == null) lightmap = new net.minecraft.client.renderer.Lightmap();
        float gamma = client.options.gamma().get().floatValue();
        var local = client.gameRenderer.gameRenderState().lightmapRenderState;
        float blockFactor = local.blockFactor > 0f && Float.isFinite(local.blockFactor) ? local.blockFactor : 1.4f;
        if (gamma != lastGamma || blockFactor != lastBlockFactor || !lighting.equals(renderedLighting)) {
            lightmap.render(lighting.renderState(gamma, blockFactor));
            lastGamma = gamma;
            lastBlockFactor = blockFactor;
            renderedLighting = lighting;
        }
        return lightmap.getTextureView();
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
                heap.uploadGpu(mesh.vertexBuffer(), 16, GpuBuffer.USAGE_VERTEX), mesh.drawState().indexCount(),
                0, 0, 0, null, false, ChunkSectionLayer.CUTOUT));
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
        drawUploaded(client, encoder, layers, clip, exitPlane, eye, window, SnapshotAtmosphere.NEUTRAL);
    }

    void drawUploaded(Minecraft client, CommandEncoder encoder, Collection<Layer> layers, Matrix4f clip,
                      Vector4f exitPlane, Vec3 eye, PortalRasterWindow window, SnapshotAtmosphere atmosphere) {
        drawUploaded(client, encoder, layers, clip, exitPlane, eye, window, atmosphere, null);
    }

    void drawUploaded(Minecraft client, CommandEncoder encoder, Collection<Layer> layers, Matrix4f clip,
                      Vector4f exitPlane, Vec3 eye, PortalRasterWindow window, SnapshotAtmosphere atmosphere,
                      com.versyi.clientsideportals.transition.ArrivalSkyFrame matchingSky) {
        var heap = encoder.transientMemory();
        var atlas = client.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
        var sample = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        // The native nearest-style shader helper computes coverage before sampling
        // with a linear, mipmapped sampler, just like the normal terrain pass.
        var terrainSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR, true);
        var liveOpaqueSampler = SodiumOpaqueSampler.actual(client, atlas);
        var sequential = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        var order = new java.util.ArrayList<>(layers);
        order.sort(java.util.Comparator.comparingInt((Layer layer) -> layer.kind().ordinal())
                .thenComparingDouble(layer -> layer.sort == null ? 0
                        : -eye.distanceToSqr(layer.x + 8, layer.y + 8, layer.z + 8)));
        int opaqueIndices = order.stream().filter(layer -> layer.sort == null).mapToInt(Layer::indices).max().orElse(0);
        if (opaqueIndices != 0) sequential.getBuffer(opaqueIndices);
        var draws = new java.util.ArrayList<Draw>(layers.size());
        int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        int stride = (VIEW_BYTES + alignment - 1) / alignment * alignment;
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
            try (var uniforms = heap.allocateGpuMapped((long) stride * (order.size() - 1) + VIEW_BYTES, alignment,
                    GpuBuffer.USAGE_UNIFORM)) {
                var transform = new Matrix4f();
                var shiftedPlane = new Vector4f();
                for (int i = 0; i < order.size(); i++) {
                    Layer layer = order.get(i);
                    int offset = i * stride;
                    transform.set(clip).translate(layer.x(), layer.y(), layer.z()).get(offset, uniforms.data());
                    if (layer.frameBridge()) shiftedPlane.set(0, 0, 0, 1);
                    else {
                        shiftedPlane.set(exitPlane);
                        shiftedPlane.w += exitPlane.x * layer.x() + exitPlane.y * layer.y() + exitPlane.z * layer.z();
                    }
                    shiftedPlane.get(offset + 64, uniforms.data());
                    var fog = atmosphere.fogColor();
                    float renderEnd = atmosphere == SnapshotAtmosphere.NEUTRAL ? 8192
                            : Math.max(16, client.options.getEffectiveRenderDistance() * 16f);
                    float renderStart = renderEnd - Math.clamp(renderEnd / 10f, 4, 64);
                    uniforms.data().putFloat(offset + 80, (float) eye.x - layer.x())
                            .putFloat(offset + 84, (float) eye.y - layer.y())
                            .putFloat(offset + 88, (float) eye.z - layer.z())
                            .putFloat(offset + 92, 0)
                            .putFloat(offset + 96, fog.x()).putFloat(offset + 100, fog.y())
                            .putFloat(offset + 104, fog.z()).putFloat(offset + 108, 1)
                            .putFloat(offset + 112, atmosphere.fogStart())
                            .putFloat(offset + 116, Math.max(atmosphere.fogStart() + 0.001f, atmosphere.fogEnd()))
                            .putFloat(offset + 120, renderStart).putFloat(offset + 124, renderEnd);
                    draws.add(new Draw(layer, uniforms.slice().slice(offset, VIEW_BYTES), indexSlices[i]));
                }
            }
        }
        var destinationLightmap = lightmap(client);
        boolean hasSky = matchingSky != null && window == null
                && DetachedSky.drawMatching(client, encoder, target, clip, eye, atmosphere, matchingSky);
        if (!hasSky) hasSky = DetachedSky.draw(client, encoder, target, clip, eye, window, atmosphere);
        try (var pass = encoder.createRenderPass(() -> "Portal snapshot terrain",
                target.getColorTextureView(), hasSky ? Optional.empty() : Optional.of(atmosphere.clearColor()),
                target.getDepthTextureView(), OptionalDouble.of(RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE))) {
            if (window != null) pass.enableScissor(window.x(), window.y(), window.width(), window.height());
            ChunkSectionLayer bound = null;
            com.mojang.renderpearl.api.textures.GpuSampler boundTerrainSampler = null;
            for (Draw draw : draws) {
                Layer layer = draw.layer;
                if (bound != layer.kind()) {
                    bound = layer.kind();
                    boundTerrainSampler = null;
                    var pipeline = switch (bound) {
                        case SOLID -> SOLID;
                        case CUTOUT -> CUTOUT;
                        case TRANSLUCENT -> TRANSLUCENT;
                    };
                    pass.setPipeline(NativeArrivalPipelines.compiled(pipeline));
                    pass.setUniform("Sampler2", destinationLightmap, sample);
                    if (!bound.translucent()) pass.setIndexBuffer(sequential.getBuffer(opaqueIndices), sequential.type());
                }
                var selected = SodiumOpaqueSampler.forLayer(terrainSampler, liveOpaqueSampler, layer.kind(), layer.frameBridge());
                if (boundTerrainSampler != selected) {
                    pass.setUniform("Sampler0", atlas, selected);
                    boundTerrainSampler = selected;
                }
                if (draw.indices != null) pass.setIndexBuffer(draw.indices.buffer(), layer.sort.indexType());
                pass.setUniform("PortalView", draw.uniforms);
                pass.setVertexBuffer(0, layer.vertices());
                int first = draw.indices == null ? 0 : Math.toIntExact(draw.indices.offset() / layer.sort.indexType().bytes);
                pass.drawIndexed(layer.indices(), 1, first, 0, 0);
            }
        }
    }

    record Layer(GpuBufferSlice vertices, int indices, float x, float y, float z, MeshData.SortState sort,
                 boolean frameBridge, ChunkSectionLayer kind) {
        Layer(GpuBufferSlice vertices, int indices, float x, float y, float z, MeshData.SortState sort, boolean frameBridge) {
            this(vertices, indices, x, y, z, sort, frameBridge,
                    sort == null ? ChunkSectionLayer.SOLID : ChunkSectionLayer.TRANSLUCENT);
        }

        Layer(GpuBufferSlice vertices, int indices, float x, float y, float z, MeshData.SortState sort) {
            this(vertices, indices, x, y, z, sort, false);
        }

        Layer(GpuBufferSlice vertices, int indices) {
            this(vertices, indices, 0, 0, 0, null);
        }
    }

    private record Draw(Layer layer, GpuBufferSlice uniforms, GpuBufferSlice indices) {}

    @Override public void close() {
        if (lightmap != null) lightmap.close();
        frame.close();
    }
}
