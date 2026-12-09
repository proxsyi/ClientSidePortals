package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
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
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.Optional;
import java.util.OptionalDouble;

/** Opt-in alpha prototype: one instanced cube per sampled texel, using the live vanilla atlas. */
final class PortalPixelSwirl {
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/portal_pixel_swirl");
    private static final Identifier SPRITE = Identifier.withDefaultNamespace("block/nether_portal");
    private static final int[] TRIANGLES = {
            0, 1, 2, 0, 2, 3, 5, 4, 7, 5, 7, 6, 4, 0, 3, 4, 3, 7,
            1, 5, 6, 1, 6, 2, 3, 2, 6, 3, 6, 7, 4, 5, 1, 4, 1, 0
    };
    private static final int[][] CORNERS = {
            {0, 0, 0}, {1, 0, 0}, {1, 1, 0}, {0, 1, 0},
            {0, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0, 1, 1}
    };
    private static final RenderPipeline PIPELINE = RenderPipelines.register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/portal_pixel_swirl"))
            .withVertexShader(SHADER).withFragmentShader(SHADER)
            .withBindGroupLayout(BindGroupLayout.builder()
                    .withUniform("Swirl", UniformType.UNIFORM_BUFFER)
                    .withUniform("VanillaPortal", UniformType.COMBINED_IMAGE_SAMPLER).build())
            .withVertexBinding(0, DefaultVertexFormat.POSITION)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false))
            .withCull(true).build());

    private static boolean enabled;
    private static long drawCount;

    private PortalPixelSwirl() {}

    static void register() {}
    static boolean toggle() { return enabled = !enabled; }
    static long drawCount() { return drawCount; }

    static boolean draw(Minecraft client, CommandEncoder encoder, RenderTarget host, Matrix4f projection,
                        PortalOpening opening, Vec3 eye, double surfaceBias, double side, float reveal) {
        if (!enabled || reveal >= 1 || !(client.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS)
                instanceof TextureAtlas atlas)) return false;
        long start = PreviewTiming.start();
        var sprite = atlas.getSprite(SPRITE);
        if (sprite == atlas.missingSprite()) return false;
        var p = opening.corner();
        boolean normalZ = opening.axis() == Direction.Axis.X;
        int perUnit = Math.min(12, Math.max(1, 32 / Math.max(opening.width(), opening.height())));
        int across = opening.width() * perUnit, up = opening.height() * perUnit;
        var heap = encoder.transientMemory();
        GpuBufferSlice cube;
        GpuBufferSlice uniforms;
        try (var mapped = heap.allocateGpuMapped(TRIANGLES.length * 3 * Float.BYTES, 16, GpuBuffer.USAGE_VERTEX)) {
            int offset = 0;
            for (int index : TRIANGLES) {
                int[] point = CORNERS[index];
                mapped.data().putFloat(offset, point[0]).putFloat(offset + 4, point[1]).putFloat(offset + 8, point[2]);
                offset += 12;
            }
            cube = mapped.slice();
        }
        int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        try (var mapped = heap.allocateGpuMapped(128, alignment, GpuBuffer.USAGE_UNIFORM)) {
            var data = mapped.data();
            projection.get(0, data);
            data.putFloat(64, (float) (p.getX() + (normalZ ? 0 : 0.5 + surfaceBias) - eye.x))
                    .putFloat(68, (float) (p.getY() - eye.y))
                    .putFloat(72, (float) (p.getZ() + (normalZ ? 0.5 + surfaceBias : 0) - eye.z))
                    .putFloat(76, normalZ ? 1 : 0);
            data.putFloat(80, opening.width()).putFloat(84, opening.height()).putFloat(88, across).putFloat(92, up);
            data.putFloat(96, sprite.getU0()).putFloat(100, sprite.getV0())
                    .putFloat(104, sprite.getU1()).putFloat(108, sprite.getV1());
            float seconds = (System.nanoTime() % 60_000_000_000L) / 1_000_000_000f;
            data.putFloat(112, seconds).putFloat(116, (float) side).putFloat(120, reveal).putFloat(124, 0);
            uniforms = mapped.slice();
        }
        try (var pass = encoder.createRenderPass(() -> "Portal pixel swirl", host.getColorTextureView(), Optional.empty(),
                host.getDepthTextureView(), OptionalDouble.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE));
            pass.setUniform("Swirl", uniforms);
            pass.setUniform("VanillaPortal", atlas.getTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.setVertexBuffer(0, cube);
            pass.draw(TRIANGLES.length, across * up, 0, 0);
        }
        drawCount++;
        PreviewTiming.effect(start);
        return true;
    }
}
