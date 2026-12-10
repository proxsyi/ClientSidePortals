package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.compat.iris.NativeArrivalPipelines;
import com.versyi.clientsideportals.render.PortalRasterWindow;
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
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Covers only uncertain rays through unmeshed saved sections. Resident terrain
 * closer than a loading box remains visible at the current camera pose.
 * Never samples a previous frame and never changes destination fog.
 */
final class UnreadySections {
    private static final float MODEL_MARGIN = 0.75f;
    private static final int MAX_BOXES = 384;
    private static final int[] INDICES = {
            0,1,3,0,3,2, 4,6,7,4,7,5, 0,4,5,0,5,1,
            2,3,7,2,7,6, 0,2,6,0,6,4, 1,5,7,1,7,3
    };
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/unready_sections");
    private static final RenderPipeline PIPELINE = RenderPipelines.register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/unready_sections"))
            .withVertexShader(SHADER).withFragmentShader(SHADER)
            .withBindGroupLayout(BindGroupLayout.builder().withUniform("UnreadyView", UniformType.UNIFORM_BUFFER).build())
            .withVertexBinding(0, DefaultVertexFormat.POSITION).withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT).withDepthStencilState(DepthStencilState.DEFAULT)
            .withCull(false).build());

    private UnreadySections() {}

    static void register() {}

    static void draw(CommandEncoder encoder, RenderTarget target, SectionPos anchor, Collection<SectionPos> missing,
                     Matrix4f clip, Vector4f exit, PortalRasterWindow window) {
        if (missing.isEmpty()) return;
        var boxes = new ArrayList<Box>(Math.min(missing.size(), MAX_BOXES));
        Box overflow = null;
        for (SectionPos section : missing) {
            float x = (section.x() - anchor.x()) * 16f;
            float y = (section.y() - anchor.y()) * 16f;
            float z = (section.z() - anchor.z()) * 16f;
            var box = new Box(x - MODEL_MARGIN, y - MODEL_MARGIN, z - MODEL_MARGIN,
                    x + 16 + MODEL_MARGIN, y + 16 + MODEL_MARGIN, z + 16 + MODEL_MARGIN);
            if (boxes.size() < MAX_BOXES - 1) boxes.add(box);
            else overflow = overflow == null ? box : overflow.union(box);
        }
        if (overflow != null) boxes.add(overflow);
        // Clamp the known axial exit plane before rasterizing. A fragment-only
        // discard on an unclipped box would leave an open cut face.
        var visible = new ArrayList<Box>(boxes.size());
        for (Box box : boxes) {
            Box part = box.clipExit(exit);
            if (part != null) visible.add(part);
        }
        if (visible.isEmpty()) return;

        var heap = encoder.transientMemory();
        int count = visible.size() * INDICES.length;
        GpuBufferSlice vertices;
        try (var mapped = heap.allocateGpuMapped(count * 3 * Float.BYTES, 16, GpuBuffer.USAGE_VERTEX)) {
            int offset = 0;
            for (Box box : visible) {
                for (int i : INDICES) {
                    mapped.data().putFloat(offset, (i & 1) == 0 ? box.x0 : box.x1);
                    mapped.data().putFloat(offset + 4, (i & 2) == 0 ? box.y0 : box.y1);
                    mapped.data().putFloat(offset + 8, (i & 4) == 0 ? box.z0 : box.z1);
                    offset += 12;
                }
            }
            vertices = mapped.slice();
        }
        GpuBufferSlice view;
        try (var mapped = heap.allocateGpuMapped(64, RenderSystem.getDevice().getDeviceInfo().limits()
                .minUniformOffsetAlignment(), GpuBuffer.USAGE_UNIFORM)) {
            clip.get(0, mapped.data());
            view = mapped.slice();
        }
        try (var pass = encoder.createRenderPass(() -> "Portal unresolved terrain mask",
                target.getColorTextureView(), Optional.empty(), target.getDepthTextureView(), OptionalDouble.empty())) {
            if (window != null) pass.enableScissor(window.x(), window.y(), window.width(), window.height());
            pass.setPipeline(NativeArrivalPipelines.compiled(PIPELINE));
            pass.setUniform("UnreadyView", view);
            pass.setVertexBuffer(0, vertices);
            pass.draw(count, 1, 0, 0);
        }
    }

    record Box(float x0, float y0, float z0, float x1, float y1, float z1) {
        Box union(Box other) {
            return new Box(Math.min(x0, other.x0), Math.min(y0, other.y0), Math.min(z0, other.z0),
                    Math.max(x1, other.x1), Math.max(y1, other.y1), Math.max(z1, other.z1));
        }

        Box clipExit(Vector4f exit) {
            float left = x0, right = x1, front = z0, back = z1;
            if (exit.x > 0.5f) left = Math.max(left, -exit.w / exit.x);
            else if (exit.x < -0.5f) right = Math.min(right, -exit.w / exit.x);
            else if (exit.z > 0.5f) front = Math.max(front, -exit.w / exit.z);
            else if (exit.z < -0.5f) back = Math.min(back, -exit.w / exit.z);
            return left < right && front < back ? new Box(left, y0, front, right, y1, back) : null;
        }
    }
}
