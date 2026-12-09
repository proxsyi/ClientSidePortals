package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.entity.state.BoatRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.ItemClusterRenderState;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

/** Vanilla render-state transforms and models; submits geometry only into the detached target. */
final class NativePreviewProps {
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/snapshot_props");
    private static final RenderPipeline PIPELINE = RenderPipelines.register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/snapshot_props"))
            .withVertexShader(SHADER).withFragmentShader(SHADER)
            .withBindGroupLayout(BindGroupLayout.builder()
                    .withUniform("PropView", UniformType.UNIFORM_BUFFER)
                    .withUniform("PropTexture", UniformType.COMBINED_IMAGE_SAMPLER).build())
            .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT)
            .withDepthStencilState(DepthStencilState.DEFAULT)
            .withCull(false).build());
    private static final int LIMIT = 48;
    private static final int MAX_QUADS = 8192;
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};

    private NativePreviewProps() {}
    static void register() {}

    static int draw(Minecraft client, CommandEncoder encoder, RenderTarget target, LocalPreviewProps.View props,
                    Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f plane) {
        if (props == null || props.items().isEmpty() && props.boats().isEmpty()) return 0;
        var output = new Geometry(client);
        var pose = new PoseStack();
        var camera = new CameraRenderState();
        int rendered = 0;
        for (var item : props.items()) {
            if (rendered == LIMIT) break;
            var pos = item.position().subtract(origin);
            if (item.stack().isEmpty() || !visible(pos, eye, clip, plane, 0.6f)) continue;
            var state = new ItemEntityRenderState();
            state.entityType = EntityTypes.ITEM;
            state.lightCoords = item.packedLight();
            state.ageInTicks = props.itemAge(item);
            state.bobOffset = item.bobOffset();
            state.count = ItemClusterRenderState.getRenderedAmount(item.stack().getCount());
            state.seed = ItemClusterRenderState.getSeedForItemStack(item.stack());
            state.outlineColor = EntityRenderState.NO_OUTLINE;
            client.getItemModelResolver().updateForTopItem(state.item, item.stack(), ItemDisplayContext.GROUND,
                    null, null, item.entityId());
            pose.pushPose();
            pose.translate(pos);
            var before = output.quads;
            client.getEntityRenderDispatcher().getRenderer(state).submit(state, pose, output, camera);
            pose.popPose();
            if (output.quads > before) rendered++;
        }
        for (var boat : props.boats()) {
            if (rendered == LIMIT) break;
            var pos = boat.position().subtract(origin);
            if (!visible(pos, eye, clip, plane, 1.6f)) continue;
            var state = new BoatRenderState();
            state.entityType = boat.type();
            state.lightCoords = boat.packedLight();
            state.ageInTicks = boat.age();
            state.yRot = boat.yaw();
            state.hurtTime = boat.hurtTime();
            state.hurtDir = boat.hurtDir();
            state.damageTime = boat.damage();
            state.bubbleAngle = boat.bubbleAngle();
            state.rowingTimeLeft = boat.rowingLeft();
            state.rowingTimeRight = boat.rowingRight();
            state.isUnderWater = boat.underwater();
            state.outlineColor = EntityRenderState.NO_OUTLINE;
            pose.pushPose();
            pose.translate(pos);
            var before = output.quads;
            client.getEntityRenderDispatcher().getRenderer(state).submit(state, pose, output, camera);
            pose.popPose();
            if (output.quads > before) rendered++;
        }
        output.draw(encoder, target, clip, plane);
        return rendered;
    }

    private static boolean visible(Vec3 pos, Vec3 eye, Matrix4f clip, Vector4f plane, float margin) {
        if (pos.distanceToSqr(eye) > 40 * 40) return false;
        var point = new Vector4f((float) pos.x, (float) pos.y, (float) pos.z, 1);
        if (point.dot(plane) < -margin) return false;
        point.mul(clip);
        return point.w > -margin && Math.abs(point.x) < point.w * 1.3f + margin
                && Math.abs(point.y) < point.w * 1.3f + margin;
    }

    // Keep the detached view independent of the source world's dynamic lightmap.
    private static int shaded(int argb, int light) {
        float brightness = 0.26f + 0.74f * Math.max(LightCoordsUtil.block(light), LightCoordsUtil.sky(light)) / 15f;
        return argb & 0xff000000 | (int) (((argb >>> 16) & 255) * brightness) << 16
                | (int) (((argb >>> 8) & 255) * brightness) << 8 | (int) ((argb & 255) * brightness);
    }

    private record Vertex(float x, float y, float z, float u, float v, int argb) {}

    private static final class Geometry extends SubmitNodeStorage {
        final Minecraft client;
        final LinkedHashMap<Identifier, List<Vertex>> byTexture = new LinkedHashMap<>();
        int quads;

        Geometry(Minecraft client) { this.client = client; }

        @Override
        public void submitItem(PoseStack pose, ItemDisplayContext context, int light, int overlay, int outline,
                               int[] tints, ItemQuads quads, ItemStackRenderState.FoilType foil) {
            var transformed = new Vector3f();
            for (var quad : quads.all()) {
                if (this.quads == MAX_QUADS) break;
                var material = quad.materialInfo();
                var sprite = material.sprite();
                var texture = sprite.atlasLocation();
                if (sprite.isAnimated() && client.getTextureManager().getTexture(texture) instanceof TextureAtlas atlas)
                    atlas.getSprite(sprite.contents().name());
                int index = material.tintIndex();
                int tint = index >= 0 && index < tints.length ? tints[index] : -1;
                tint = shaded(tint, LightCoordsUtil.withBlock(light,
                        Math.max(LightCoordsUtil.block(light), material.lightEmission())));
                var vertices = byTexture.computeIfAbsent(texture, ignored -> new ArrayList<>());
                for (int corner = 0; corner < 4; corner++) {
                    pose.last().pose().transformPosition(quad.position(corner), transformed);
                    long uv = quad.packedUV(corner);
                    vertices.add(new Vertex(transformed.x, transformed.y, transformed.z,
                            UVPair.unpackU(uv), UVPair.unpackV(uv), tint));
                }
                this.quads++;
            }
        }

        @Override
        public <S> void submitModel(Model<? super S> model, S state, PoseStack pose, Identifier texture,
                                    int light, int overlay, int outline) {
            if (quads >= MAX_QUADS || !(state instanceof BoatRenderState)) return;
            var sampler = new ModelVertices();
            model.setupAnim(state);
            try {
                model.renderToBuffer(pose, sampler, light, overlay, shaded(-1, light));
            } finally {
                model.resetPose();
            }
            var vertices = byTexture.computeIfAbsent(texture, ignored -> new ArrayList<>());
            int accepted = Math.min(MAX_QUADS - quads, sampler.data.size() / 4);
            vertices.addAll(sampler.data.subList(0, accepted * 4));
            quads += accepted;
        }

        @Override
        public <S> void submitModel(Model<? super S> model, S state, PoseStack pose, RenderType type,
                                    int light, int overlay, int color, UvMapping mapping, int outline) {
            // No water-mask, shadow, or host-frame rendering. Only texture-backed geometry belongs here.
        }

        void draw(CommandEncoder encoder, RenderTarget target, Matrix4f clip, Vector4f plane) {
            if (quads == 0) return;
            var heap = encoder.transientMemory();
            int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
            com.mojang.renderpearl.api.buffers.GpuBufferSlice uniform;
            try (var mapped = heap.allocateGpuMapped(80, alignment, GpuBuffer.USAGE_UNIFORM)) {
                clip.get(0, mapped.data());
                plane.get(64, mapped.data());
                uniform = mapped.slice();
            }
            var draws = new ArrayList<Draw>();
            for (var entry : byTexture.entrySet()) {
                var vertices = entry.getValue();
                if (vertices.isEmpty()) continue;
                // Vanilla entity textures can upload lazily; never resolve a texture inside the render pass.
                var texture = client.getTextureManager().getTexture(entry.getKey());
                if (texture.getTextureView() == null || texture.getSampler() == null) continue;
                int count = vertices.size() / 4 * 6;
                GpuBufferSlice slice;
                try (var mapped = heap.allocateGpuMapped(count * 24, 16, GpuBuffer.USAGE_VERTEX)) {
                    var data = mapped.data();
                    int offset = 0;
                    for (int quad = 0; quad < vertices.size(); quad += 4) {
                        for (int corner : TRIANGLES) {
                            var v = vertices.get(quad + corner);
                            data.putFloat(offset, v.x).putFloat(offset + 4, v.y).putFloat(offset + 8, v.z)
                                    .putFloat(offset + 12, v.u).putFloat(offset + 16, v.v)
                                    .put(offset + 20, (byte) (v.argb >>> 16)).put(offset + 21, (byte) (v.argb >>> 8))
                                    .put(offset + 22, (byte) v.argb).put(offset + 23, (byte) (v.argb >>> 24));
                            offset += 24;
                        }
                    }
                    slice = mapped.slice();
                }
                draws.add(new Draw(texture.getTextureView(), texture.getSampler(), slice, count));
            }
            if (draws.isEmpty()) return;
            try (var pass = encoder.createRenderPass(() -> "Native detached item and boat models",
                    target.getColorTextureView(), Optional.empty(), target.getDepthTextureView(), OptionalDouble.empty())) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE));
                pass.setUniform("PropView", uniform);
                for (var draw : draws) {
                    pass.setUniform("PropTexture", draw.texture, draw.sampler);
                    pass.setVertexBuffer(0, draw.vertices);
                    pass.draw(draw.count, 1, 0, 0);
                }
            }
        }
    }

    private record Draw(GpuTextureView texture, GpuSampler sampler, GpuBufferSlice vertices, int count) {}

    private static final class ModelVertices implements VertexConsumer {
        final List<Vertex> data = new ArrayList<>();
        private float x, y, z;
        private int color = -1;

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            this.x = x; this.y = y; this.z = z;
            return this;
        }
        @Override public VertexConsumer setUv(float u, float v) { data.add(new Vertex(x, y, z, u, v, color)); return this; }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { return setColor(a << 24 | r << 16 | g << 8 | b); }
        @Override public VertexConsumer setColor(int argb) { color = argb; return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setUv3(float u, float v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
        @Override public VertexConsumer setLineWidth(float width) { return this; }
    }
}
