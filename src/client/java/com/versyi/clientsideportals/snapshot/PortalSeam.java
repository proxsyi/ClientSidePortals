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
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.OptionalDouble;

/** Render-only dust around the divided center plane of unequal Nether openings. */
final class PortalSeam {
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/portal_seam");
    private static final RenderPipeline PIPELINE = RenderPipelines.register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/portal_seam"))
            .withVertexShader(SHADER).withFragmentShader(SHADER)
            .withBindGroupLayout(BindGroupLayout.builder().withUniform("Seam", UniformType.UNIFORM_BUFFER).build())
            .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false))
            .withCull(false).build());
    private static final float WIDTH = 0.11f;
    private static long sourceDraws, destinationDraws;

    private PortalSeam() {}
    static void register() {}
    static long sourceDrawCount() { return sourceDraws; }
    static long destinationDrawCount() { return destinationDraws; }

    static void draw(CommandEncoder encoder, RenderTarget target, Matrix4f clip, PortalOpening opening,
                     Vec3 origin, double normalOffset, float reveal, boolean destination) {
        if (reveal >= 1 || !target.hasDepth()) return;
        var heap = encoder.transientMemory();
        GpuBufferSlice strips;
        GpuBufferSlice view;
        try (var mapped = heap.allocateGpuMapped(24 * 20, 16, GpuBuffer.USAGE_VERTEX)) {
            var corner = opening.corner();
            boolean alongX = opening.axis() == Direction.Axis.X;
            float x = (float) (corner.getX() + (alongX ? 0 : 0.5 + normalOffset) - origin.x);
            float y = (float) (corner.getY() - origin.y);
            float z = (float) (corner.getZ() + (alongX ? 0.5 + normalOffset : 0) - origin.z);
            var vertices = new Writer(mapped.data(), x, y, z, alongX);
            float w = opening.width(), h = opening.height();
            vertices.strip(0, 0, w, 0, w, WIDTH, 0, WIDTH, w);
            vertices.strip(w, h, 0, h, 0, h - WIDTH, w, h - WIDTH, w);
            vertices.strip(0, h - WIDTH, 0, WIDTH, WIDTH, WIDTH, WIDTH, h - WIDTH, h);
            vertices.strip(w, WIDTH, w, h - WIDTH, w - WIDTH, h - WIDTH, w - WIDTH, WIDTH, h);
            strips = mapped.slice();
        }
        int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        try (var mapped = heap.allocateGpuMapped(80, alignment, GpuBuffer.USAGE_UNIFORM)) {
            clip.get(0, mapped.data());
            mapped.data().putFloat(64, (System.nanoTime() % 60_000_000_000L) / 1_000_000_000f)
                    .putFloat(68, 1 - reveal).putFloat(72, destination ? 1 : 0).putFloat(76, 0);
            view = mapped.slice();
        }
        try (var pass = encoder.createRenderPass(() -> "Unequal portal dust seam", target.getColorTextureView(),
                Optional.empty(), target.getDepthTextureView(), OptionalDouble.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE));
            pass.setUniform("Seam", view);
            pass.setVertexBuffer(0, strips);
            pass.draw(24, 1, 0, 0);
        }
        if (destination) destinationDraws++;
        else sourceDraws++;
    }

    private static final class Writer {
        private final ByteBuffer data;
        private final float x, y, z;
        private final boolean alongX;
        private int offset;

        private Writer(ByteBuffer data, float x, float y, float z, boolean alongX) {
            this.data = data;
            this.x = x;
            this.y = y;
            this.z = z;
            this.alongX = alongX;
        }

        private void strip(float ax, float ay, float bx, float by, float cx, float cy, float dx, float dy, float length) {
            point(ax, ay, 0, 0); point(bx, by, length, 0); point(cx, cy, length, 1);
            point(ax, ay, 0, 0); point(cx, cy, length, 1); point(dx, dy, 0, 1);
        }

        private void point(float horizontal, float vertical, float along, float across) {
            data.putFloat(offset, x + (alongX ? horizontal : 0)).putFloat(offset + 4, y + vertical)
                    .putFloat(offset + 8, z + (alongX ? 0 : horizontal))
                    .putFloat(offset + 12, along).putFloat(offset + 16, across);
            offset += 20;
        }
    }
}
