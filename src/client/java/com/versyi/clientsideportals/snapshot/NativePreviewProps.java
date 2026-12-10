package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.compat.iris.NativeArrivalPipelines;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.vertex.VertexFormat;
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
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.client.resources.model.sprite.SpriteId;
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
import java.util.IdentityHashMap;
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
    private static final Identifier BOAT_SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/snapshot_boats");
    private static final VertexFormat BOAT_VERTICES = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
            .addAttribute("UV0", GpuFormat.RG32_FLOAT)
            .addAttribute("Normal", GpuFormat.RGB32_FLOAT).build();
    private static final RenderPipeline BOAT_PIPELINE = RenderPipelines.register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/snapshot_boats"))
            .withVertexShader(BOAT_SHADER).withFragmentShader(BOAT_SHADER)
            .withBindGroupLayout(BindGroupLayout.builder()
                    .withUniform("BoatView", UniformType.UNIFORM_BUFFER)
                    .withUniform("Lighting", UniformType.UNIFORM_BUFFER)
                    .withUniform("BoatTexture", UniformType.COMBINED_IMAGE_SAMPLER)
                    .withUniform("BoatLightmap", UniformType.COMBINED_IMAGE_SAMPLER).build())
            .withVertexBinding(0, BOAT_VERTICES)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT)
            .withDepthStencilState(DepthStencilState.DEFAULT)
            .withCull(false).build());
    // Match the two cardinal-light vectors in vanilla Lighting.updateLevel().
    private static final Vector3f BOAT_LIGHT_0 = new Vector3f(0.2f, 1f, -0.7f).normalize();
    private static final Vector3f BOAT_LIGHT_1 = new Vector3f(-0.2f, 1f, 0.7f).normalize();
    private static final Vector3f BOAT_NETHER_LIGHT_1 = new Vector3f(-0.2f, -1f, 0.7f).normalize();
    private static final int LIMIT = 48;
    private static final int MAX_QUADS = 8192;
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};

    private NativePreviewProps() {}
    static void register() {}

    static int draw(Minecraft client, CommandEncoder encoder, RenderTarget target, LocalPreviewProps.View props,
                    Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f plane) {
        return draw(client, encoder, target, props, origin, eye, clip, plane, false);
    }

    static int draw(Minecraft client, CommandEncoder encoder, RenderTarget target, LocalPreviewProps.View props,
                    Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f plane, boolean netherLighting) {
        return draw(client, encoder, target, props, origin, eye, clip, plane, netherLighting,
                client.gameRenderer.levelLightmap());
    }

    static int draw(Minecraft client, CommandEncoder encoder, RenderTarget target, LocalPreviewProps.View props,
                    Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f plane, boolean netherLighting, GpuTextureView lightmap) {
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
        output.drawBoats(encoder, target, clip, plane, netherLighting, lightmap);
        return rendered;
    }

    static boolean visible(Vec3 pos, Vec3 eye, Matrix4f clip, Vector4f plane, float margin) {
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
    private record BoatVertex(float x, float y, float z, float u, float v, float nx, float ny, float nz) {}
    private record RenderTexture(GpuTextureView view, GpuSampler sampler) {}
    private record BoatMaterial(Identifier texture, RenderTexture resolved, int packedLight) {
        BoatMaterial(Identifier texture, int packedLight) { this(texture, null, packedLight); }
        BoatMaterial(RenderTexture texture, int packedLight) { this(null, texture, packedLight); }
    }
    private record BoatDraw(GpuTextureView texture, GpuSampler sampler, GpuBufferSlice vertices,
                            GpuBufferSlice view, int count) {}

    static final class Geometry extends SubmitNodeStorage {
        final Minecraft client;
        final LinkedHashMap<Identifier, List<Vertex>> byTexture = new LinkedHashMap<>();
        final LinkedHashMap<BoatMaterial, List<BoatVertex>> boats = new LinkedHashMap<>();
        final IdentityHashMap<RenderType, Optional<RenderTexture>> typedTextures = new IdentityHashMap<>();
        int quads;
        int modelQuads;
        int customQuads;
        private final boolean anyTexturedModel;

        Geometry(Minecraft client) { this(client, false); }

        Geometry(Minecraft client, boolean anyTexturedModel) {
            this.client = client;
            this.anyTexturedModel = anyTexturedModel;
        }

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
            if (quads >= MAX_QUADS || !anyTexturedModel && !(state instanceof BoatRenderState)) return;
            addModel(model, state, pose, new BoatMaterial(texture, light), light, overlay, -1, null);
        }

        @Override
        public <S> void submitModel(Model<? super S> model, S state, PoseStack pose, RenderType type,
                                    int light, int overlay, int color, UvMapping mapping, int outline) {
            if (!anyTexturedModel || color != -1 || quads >= MAX_QUADS) return;
            material(type).ifPresent(texture -> addModel(model, state, pose, new BoatMaterial(texture, light),
                    light, overlay, color, mapping));
        }

        @Override
        public <S> void submitModel(Model<S> model, S state, PoseStack pose, int light, int overlay, int color,
                                    SpriteId id, SpriteGetter lookup, int outline) {
            if (!anyTexturedModel || color != -1 || quads >= MAX_QUADS
                    || !(client.getTextureManager().getTexture(id.atlasLocation()) instanceof TextureAtlas atlas)) return;
            var sprite = lookup.get(id);
            if (sprite == null || sprite == atlas.missingSprite()) return;
            var texture = new RenderTexture(atlas.getTextureView(), atlas.getSampler());
            addModel(model, state, pose, new BoatMaterial(texture, light), light, overlay, color, sprite);
        }

        private <S> void addModel(Model<? super S> model, S state, PoseStack pose, BoatMaterial material,
                                  int light, int overlay, int color, UvMapping mapping) {
            var sampler = new BoatVertices((MAX_QUADS - quads) * 4);
            model.setupAnim(state);
            try {
                model.renderToBuffer(pose, mapping == null ? sampler : mapping.wrap(sampler), light, overlay, color);
            } finally {
                model.resetPose();
            }
            modelQuads += appendGeometry(material, sampler);
        }

        @Override
        public void submitCustomGeometry(PoseStack pose, RenderType type, CustomGeometryRenderer renderer) {
            if (!anyTexturedModel || quads >= MAX_QUADS) return;
            material(type).ifPresent(texture -> {
                var sampler = new BoatVertices((MAX_QUADS - quads) * 4);
                renderer.render(pose.last(), sampler);
                if (sampler.uniformWhite && sampler.light >= 0) {
                    int added = appendGeometry(new BoatMaterial(texture, sampler.light), sampler);
                    customQuads += added;
                    modelQuads += added;
                }
            });
        }

        private Optional<RenderTexture> material(RenderType type) {
            if (type.hasBlending() || type.isOutline() || type.format() != DefaultVertexFormat.ENTITY
                    || type.primitiveTopology() != PrimitiveTopology.QUADS) return Optional.empty();
            // Ask Minecraft for the native base texture, but never submit the host render pass.
            // Additional geometry modes/texture units are not compatible with this detached pipeline.
            return typedTextures.computeIfAbsent(type, value -> {
                var textures = value.prepare().textures();
                var base = textures.stream().filter(texture -> texture.name().equals("Sampler0")).findFirst();
                if (textures.stream().anyMatch(texture -> !(texture.name().equals("Sampler0")
                        || texture.name().equals("Sampler1") || texture.name().equals("Sampler2"))))
                    return Optional.empty();
                return base.filter(texture -> texture.textureView() != null && texture.sampler() != null)
                        .map(texture -> new RenderTexture(texture.textureView(), texture.sampler()));
            });
        }

        private int appendGeometry(BoatMaterial material, BoatVertices sampler) {
            if (sampler.data.size() % 4 != 0) return 0;
            int accepted = Math.min(MAX_QUADS - quads, sampler.data.size() / 4);
            if (accepted <= 0) return 0;
            boats.computeIfAbsent(material, ignored -> new ArrayList<>()).addAll(sampler.data.subList(0, accepted * 4));
            quads += accepted;
            return accepted;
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
                pass.setPipeline(NativeArrivalPipelines.compiled(PIPELINE));
                pass.setUniform("PropView", uniform);
                for (var draw : draws) {
                    pass.setUniform("PropTexture", draw.texture, draw.sampler);
                    pass.setVertexBuffer(0, draw.vertices);
                    pass.draw(draw.count, 1, 0, 0);
                }
            }
        }
        void drawBoats(CommandEncoder encoder, RenderTarget target, Matrix4f clip, Vector4f plane,
                       boolean netherLighting, GpuTextureView lightmap) {
            drawLitModels(encoder, target, clip, plane, netherLighting, lightmap, Vec3.ZERO,
                    null, 8192);
        }

        void drawLitModels(CommandEncoder encoder, RenderTarget target, Matrix4f clip, Vector4f plane,
                           boolean netherLighting, GpuTextureView lightmap, Vec3 eye,
                           SnapshotAtmosphere atmosphere, float fogRenderEnd) {
            if (boats.isEmpty()) return;
            var heap = encoder.transientMemory();
            int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
            var secondary = netherLighting ? BOAT_NETHER_LIGHT_1 : BOAT_LIGHT_1;
            GpuBufferSlice lighting;
            try (var mapped = heap.allocateGpuMapped(32, alignment, GpuBuffer.USAGE_UNIFORM)) {
                mapped.data().putFloat(0, BOAT_LIGHT_0.x).putFloat(4, BOAT_LIGHT_0.y)
                        .putFloat(8, BOAT_LIGHT_0.z).putFloat(12, 0f)
                        .putFloat(16, secondary.x).putFloat(20, secondary.y)
                        .putFloat(24, secondary.z).putFloat(28, 0f);
                lighting = mapped.slice();
            }
            var draws = new ArrayList<BoatDraw>();
            for (var entry : boats.entrySet()) {
                var vertices = entry.getValue();
                if (vertices.isEmpty()) continue;
                var texture = entry.getKey().resolved();
                if (texture == null) {
                    var nativeTexture = client.getTextureManager().getTexture(entry.getKey().texture());
                    texture = new RenderTexture(nativeTexture.getTextureView(), nativeTexture.getSampler());
                }
                if (texture.view() == null || texture.sampler() == null) continue;
                int count = vertices.size() / 4 * 6;
                GpuBufferSlice slice, view;
                try (var mapped = heap.allocateGpuMapped(count * 32, 16, GpuBuffer.USAGE_VERTEX)) {
                    var data = mapped.data();
                    int offset = 0;
                    for (int quad = 0; quad < vertices.size(); quad += 4) {
                        for (int corner : TRIANGLES) {
                            var v = vertices.get(quad + corner);
                            data.putFloat(offset, v.x).putFloat(offset + 4, v.y).putFloat(offset + 8, v.z)
                                    .putFloat(offset + 12, v.u).putFloat(offset + 16, v.v)
                                    .putFloat(offset + 20, v.nx).putFloat(offset + 24, v.ny).putFloat(offset + 28, v.nz);
                            offset += 32;
                        }
                    }
                    slice = mapped.slice();
                }
                try (var mapped = heap.allocateGpuMapped(144, alignment, GpuBuffer.USAGE_UNIFORM)) {
                    clip.get(0, mapped.data());
                    plane.get(64, mapped.data());
                    int light = entry.getKey().packedLight();
                    mapped.data().putInt(80, LightCoordsUtil.block(light) << 4)
                            .putInt(84, LightCoordsUtil.sky(light) << 4).putInt(88, atmosphere == null ? 0 : 1).putInt(92, 0);
                    mapped.data().putFloat(96, (float) eye.x).putFloat(100, (float) eye.y)
                            .putFloat(104, (float) eye.z).putFloat(108, 0);
                    var color = atmosphere == null ? new Vector4f() : atmosphere.clearColor();
                    color.get(112, mapped.data());
                    float start = atmosphere == null ? 0 : atmosphere.fogStart();
                    float end = atmosphere == null ? 1 : atmosphere.fogEnd();
                    float fogRenderStart = fogRenderEnd - Math.clamp(fogRenderEnd / 10f, 4, 64);
                    mapped.data().putFloat(128, start).putFloat(132, end)
                            .putFloat(136, fogRenderStart).putFloat(140, fogRenderEnd);
                    view = mapped.slice();
                }
                draws.add(new BoatDraw(texture.view(), texture.sampler(), slice, view, count));
            }
            if (draws.isEmpty()) return;
            var nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            try (var pass = encoder.createRenderPass(() -> "Native detached lit entity models", target.getColorTextureView(),
                    Optional.empty(), target.getDepthTextureView(), OptionalDouble.empty())) {
                pass.setPipeline(NativeArrivalPipelines.compiled(BOAT_PIPELINE));
                pass.setUniform("Lighting", lighting);
                // Per-boat UVs address the independent destination block and sky levels.
                pass.setUniform("BoatLightmap", lightmap, nearest);
                for (var draw : draws) {
                    pass.setUniform("BoatView", draw.view);
                    pass.setUniform("BoatTexture", draw.texture, draw.sampler);
                    pass.setVertexBuffer(0, draw.vertices);
                    pass.draw(draw.count, 1, 0, 0);
                }
            }
        }
    }

    private record Draw(GpuTextureView texture, GpuSampler sampler, GpuBufferSlice vertices, int count) {}

    private static final class BoatVertices implements VertexConsumer {
        final List<BoatVertex> data = new ArrayList<>();
        private final int limit;
        private float x, y, z, u, v;
        private int vertexColor = -1;
        private int vertexLight = -1;
        private int light = -1;
        private boolean uniformWhite = true;

        BoatVertices(int limit) { this.limit = limit; }

        private void record(float x, float y, float z, float u, float v, float nx, float ny, float nz,
                            int color, int packedLight) {
            if (data.size() >= limit) return;
            uniformWhite &= color == -1 && (light < 0 || light == packedLight);
            light = packedLight;
            data.add(new BoatVertex(x, y, z, u, v, nx, ny, nz));
        }

        // ModelPart.Cube passes transformed normals with each submitted vertex.
        @Override public void addVertex(float x, float y, float z, int color, float u, float v, int overlay,
                                        int light, float nx, float ny, float nz) {
            record(x, y, z, u, v, nx, ny, nz, color, light);
        }
        @Override public VertexConsumer addVertex(float x, float y, float z) {
            this.x = x; this.y = y; this.z = z;
            return this;
        }
        @Override public VertexConsumer setUv(float u, float v) { this.u = u; this.v = v; return this; }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) {
            return setColor(a << 24 | r << 16 | g << 8 | b);
        }
        @Override public VertexConsumer setColor(int argb) { this.vertexColor = argb; return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { this.vertexLight = u | v << 16; return this; }
        @Override public VertexConsumer setUv3(float u, float v) { return this; }
        @Override public VertexConsumer setNormal(float nx, float ny, float nz) {
            record(x, y, z, u, v, nx, ny, nz, vertexColor, vertexLight);
            return this;
        }
        @Override public VertexConsumer setLineWidth(float width) { return this; }
    }
}
