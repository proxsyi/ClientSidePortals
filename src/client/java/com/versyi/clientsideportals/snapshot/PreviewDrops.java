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
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

/** Detached native-atlas sprites for supported drops. A saved drop is never a live entity. */
final class PreviewDrops {
    private static final int LIMIT = 48;
    private static final float HALF = 0.17f;
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/snapshot_drops");
    private static final RenderPipeline PIPELINE = RenderPipelines.register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/snapshot_drops"))
            .withVertexShader(SHADER).withFragmentShader(SHADER)
            .withBindGroupLayout(BindGroupLayout.builder()
                    .withUniform("DropView", UniformType.UNIFORM_BUFFER)
                    .withUniform("ItemAtlas", UniformType.COMBINED_IMAGE_SAMPLER)
                    .build())
            .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT)
            .withDepthStencilState(DepthStencilState.DEFAULT)
            .withCull(false).build());

    private PreviewDrops() {}
    static void register() {}

    static int draw(Minecraft client, CommandEncoder encoder, RenderTarget target, SnapshotDecor decor,
                    Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f hiddenPlane) {
        if (decor.drops().isEmpty() || !(client.getTextureManager().getTexture(TextureAtlas.LOCATION_ITEMS)
                instanceof TextureAtlas atlas)) return 0;
        var visible = new ArrayList<Quad>();
        var project = new Vector4f();
        for (var drop : decor.drops()) {
            if (visible.size() == LIMIT) break;
            Vec3 pos = drop.position().subtract(origin).add(0, 0.18, 0);
            if (pos.distanceToSqr(eye) > 40 * 40) continue;
            project.set((float) pos.x, (float) pos.y, (float) pos.z, 1);
            if (project.dot(hiddenPlane) < -HALF) continue;
            project.mul(clip);
            if (project.w <= 0 || Math.abs(project.x) > project.w * 1.2 || Math.abs(project.y) > project.w * 1.2) continue;
            Identifier spriteId = Identifier.fromNamespaceAndPath(drop.id().getNamespace(), "item/" + drop.id().getPath());
            var sprite = atlas.getSprite(spriteId);
            if (sprite == atlas.missingSprite()) continue; // Models without a dedicated item sprite stay hidden.
            Vec3 side = new Vec3(eye.z - pos.z, 0, pos.x - eye.x).normalize().scale(HALF);
            if (side.lengthSqr() < 0.001) side = new Vec3(HALF, 0, 0);
            visible.add(new Quad(pos, side, sprite));
        }
        if (visible.isEmpty()) return 0;
        drawAtlas(encoder, target, atlas, clip, hiddenPlane, visible.size() * TRIANGLES.length, data -> {
            int offset = 0;
            for (var quad : visible) {
                for (int index : TRIANGLES) {
                    boolean right = index == 1 || index == 2;
                    boolean up = index >= 2;
                    double direction = right ? 1 : -1;
                    data.putFloat(offset, (float) (quad.center.x + direction * quad.side.x))
                            .putFloat(offset + 4, (float) (quad.center.y + (up ? HALF : -HALF)))
                            .putFloat(offset + 8, (float) (quad.center.z + direction * quad.side.z))
                            .putFloat(offset + 12, right ? quad.sprite.getU1() : quad.sprite.getU0())
                            .putFloat(offset + 16, up ? quad.sprite.getV0() : quad.sprite.getV1());
                    offset += 20;
                }
            }
        });
        return visible.size();
    }

    static void drawAtlas(CommandEncoder encoder, RenderTarget target, TextureAtlas atlas, Matrix4f clip,
                          Vector4f hiddenPlane, int count, java.util.function.Consumer<java.nio.ByteBuffer> write) {
        var heap = encoder.transientMemory();
        GpuBufferSlice vertices;
        GpuBufferSlice view;
        try (var mapped = heap.allocateGpuMapped(count * 20, 16, GpuBuffer.USAGE_VERTEX)) {
            write.accept(mapped.data());
            vertices = mapped.slice();
        }
        int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        try (var mapped = heap.allocateGpuMapped(80, alignment, GpuBuffer.USAGE_UNIFORM)) {
            clip.get(0, mapped.data());
            hiddenPlane.get(64, mapped.data());
            view = mapped.slice();
        }
        try (var pass = encoder.createRenderPass(() -> "Snapshot atlas geometry", target.getColorTextureView(), Optional.empty(),
                target.getDepthTextureView(), OptionalDouble.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE));
            pass.setUniform("DropView", view);
            pass.setUniform("ItemAtlas", atlas.getTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.setVertexBuffer(0, vertices);
            pass.draw(count, 1, 0, 0);
        }
    }

    private record Quad(Vec3 center, Vec3 side, TextureAtlasSprite sprite) {}
}
