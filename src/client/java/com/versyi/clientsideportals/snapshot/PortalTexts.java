package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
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
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.entity.state.TextDisplayEntityRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Display.TextDisplay;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Consumer;

/** Native font geometry, reordered only for TextDisplay entities near the active aperture. */
public final class PortalTexts {
    private static final int MAX_DISPLAYS = 24;
    static final int MAX_TEXT = 256;
    private static final int MAX_VERTICES = 12_288;
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};
    private static final VertexFormat VERTICES = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
            .addAttribute("UV0", GpuFormat.RG32_FLOAT)
            .addAttribute("Color", GpuFormat.RGBA8_UNORM)
            .addAttribute("UV2", GpuFormat.RG16_SINT).build();
    private static final RenderPipeline COLOR = pipeline(false);
    private static final RenderPipeline MONOCHROME = pipeline(true);
    private static HostFrame frame;

    private PortalTexts() {}

    private static RenderPipeline pipeline(boolean mono) {
        var shader = Identifier.fromNamespaceAndPath("client_side_portals", "core/portal_text");
        var builder = RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", mono
                        ? "pipeline/portal_text_mono" : "pipeline/portal_text_color"))
                .withVertexShader(shader).withFragmentShader(shader)
                .withBindGroupLayout(BindGroupLayout.builder()
                        .withUniform("TextView", UniformType.UNIFORM_BUFFER)
                        .withUniform("GlyphTexture", UniformType.COMBINED_IMAGE_SAMPLER)
                        .withUniform("TextLightmap", UniformType.COMBINED_IMAGE_SAMPLER).build())
                .withVertexBinding(0, VERTICES)
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                .withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false))
                .withCull(false);
        if (mono) builder.withShaderDefine("MONOCHROME");
        return RenderPipelines.register(builder.build());
    }

    static void register() {
        LevelRenderEvents.END_MAIN.register(PortalTexts::drawHost);
    }

    /** Before native feature submission; Fabric START_MAIN happens after those submissions. */
    public static void beginHost(net.minecraft.client.renderer.state.level.CameraRenderState camera) {
        frame = null;
        var client = Minecraft.getInstance();
        var target = client.gameRenderer.mainRenderTarget();
        if (client.level != null && camera != null && camera.initialized && !camera.isPanoramicMode
                && target != null && target.hasDepth() && client.gameRenderer.levelLightmap() != null)
            frame = new HostFrame(client.level, target);
    }

    public static void endHost() {
        frame = null;
    }

    /** The outer native renderer already applied rotation and transformation to the pose. */
    public static boolean defer(TextDisplayEntityRenderState state, PoseStack pose, SubmitNodeCollector vanilla,
                                Consumer<SubmitNodeCollector> nativeInner) {
        HostFrame current = frame;
        if (current == null || current.text.size() >= MAX_DISPLAYS || vanilla instanceof Geometry
                || state.distanceToCameraSq > 28 * 28 || state.textRenderState == null
                || (state.textRenderState.flags() & TextDisplay.FLAG_SEE_THROUGH) != 0
                || state.textRenderState.text().getString(MAX_TEXT + 1).length() > MAX_TEXT
                || !PreviewSession.nearTextAperture(current.level, new Vec3(state.x, state.y, state.z))) return false;
        var geometry = new Geometry(Minecraft.getInstance().font);
        pose.pushPose();
        try {
            nativeInner.accept(geometry);
        } catch (RuntimeException failure) {
            return false; // Preserve the untouched native submit if a resource pack glyph is not supported.
        } finally {
            pose.popPose();
        }
        if (geometry.overflow || current.vertices + geometry.vertices > MAX_VERTICES) return false;
        if (!geometry.runs.isEmpty()) {
            current.text.add(new HostLabel(state.distanceToCameraSq, geometry));
            current.vertices += geometry.vertices;
        }
        return true;
    }

    private static void drawHost(LevelRenderContext context) {
        HostFrame current = frame;
        frame = null;
        var camera = context.levelState().cameraRenderState;
        var client = Minecraft.getInstance();
        if (current == null || current.text.isEmpty() || current.level != client.level
                || current.target != context.gameRenderer().mainRenderTarget()
                || current.width != current.target.width || current.height != current.target.height
                || camera == null || !camera.initialized) return;
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        var clip = HostProjection.withView(camera.projectionMatrix, camera.viewRotationMatrix);
        var batches = new ArrayList<Run>();
        current.text.sort(java.util.Comparator.comparingDouble(HostLabel::squaredDistance).reversed());
        for (HostLabel label : current.text) batches.addAll(label.geometry.runs);
        draw(encoder, current.target, clip, new Vector4f(0, 0, 0, 1),
                client.gameRenderer.levelLightmap(), batches);
        encoder.submit();
    }

    static void drawDetached(Minecraft client, CommandEncoder encoder, RenderTarget target, Matrix4f clip,
                             Vector4f plane, Vec3 origin, Vec3 eye, GpuTextureView lightmap,
                             List<SnapshotTexts> labels) {
        if (labels.isEmpty()) return;
        // Recover the destination camera's forward vector from the actual world
        // projection. This follows both rotated Nether and horizontal End views.
        var inverse = new Matrix4f(clip).invert();
        var mid = new Vector4f(0, 0, 0.5f, 1).mul(inverse);
        if (!mid.isFinite() || mid.w == 0) return;
        var forward = new Vec3(mid.x / mid.w, mid.y / mid.w, mid.z / mid.w).subtract(eye).normalize();
        float yaw = (float) Math.toDegrees(Math.atan2(-forward.x, forward.z));
        float pitch = (float) Math.toDegrees(Math.asin(Math.clamp(-forward.y, -1, 1)));
        var geometry = new Geometry(client.font);
        var pose = new PoseStack();
        var camera = new CameraRenderState();
        camera.pos = eye;
        camera.yRot = yaw;
        camera.xRot = pitch;
        var visible = labels.stream().filter(label -> label.position().subtract(origin).distanceToSqr(eye)
                < Math.pow(Math.min(36, label.range() * 64), 2))
                .sorted(java.util.Comparator.comparingDouble((SnapshotTexts label) ->
                        label.position().subtract(origin).distanceToSqr(eye)).reversed()).toList();
        for (var label : visible) {
            var point = label.position().subtract(origin);
            var text = Component.literal(label.text());
            var lines = client.font.split(text, label.lineWidth()).stream()
                    .map(line -> new TextDisplay.CachedLine(line, client.font.width(line))).toList();
            if (lines.isEmpty()) continue;
            var state = new TextDisplayEntityRenderState();
            state.entityType = EntityTypes.TEXT_DISPLAY;
            state.outlineColor = TextDisplayEntityRenderState.NO_OUTLINE;
            state.cameraYRot = yaw;
            state.cameraXRot = pitch;
            state.entityYRot = label.yaw();
            state.entityXRot = label.pitch();
            state.lightCoords = label.light();
            state.renderState = label.renderState();
            state.textRenderState = new TextDisplay.TextRenderState(text, label.lineWidth(),
                    progress -> label.opacity(), progress -> label.background(), label.flags());
            state.cachedInfo = new TextDisplay.CachedInfo(lines,
                    lines.stream().mapToInt(TextDisplay.CachedLine::width).max().orElse(0));
            pose.pushPose();
            pose.translate(point);
            client.getEntityRenderDispatcher().getRenderer(state).submit(state, pose, geometry, camera);
            pose.popPose();
        }
        geometry.draw(encoder, target, clip, plane, lightmap);
    }

    private static final class HostFrame {
        final ClientLevel level;
        final RenderTarget target;
        final int width, height;
        int vertices;
        final List<HostLabel> text = new ArrayList<>();
        HostFrame(ClientLevel level, RenderTarget target) {
            this.level = level;
            this.target = target;
            this.width = target.width;
            this.height = target.height;
        }
    }

    private record HostLabel(double squaredDistance, Geometry geometry) {}
    private record Run(GpuTextureView texture, List<Vertex> vertices) {}
    private record Draw(GpuTextureView texture, GpuBufferSlice slice, int size) {}

    static final class Geometry extends SubmitNodeStorage {
        private final Font font;
        private final List<Run> runs = new ArrayList<>();
        private int vertices;
        private boolean overflow;

        Geometry(Font font) { this.font = font; }

        @Override
        public void submitText(PoseStack pose, float x, float y, FormattedCharSequence chars, boolean shadow,
                               Font.DisplayMode mode, int light, int color, int background, int outline) {
            Font.PreparedText prepared = font.prepareText(chars, x, y, color, shadow, false, background);
            prepared.visit(new Font.GlyphVisitor() {
                @Override public void acceptRenderable(TextRenderable renderable) {
                    emit(pose, light, renderable);
                }
            });
        }

        @Override
        public void submitTextBackground(PoseStack pose, float x0, float y0, float x1, float y1, int color,
                                         Font.DisplayMode mode, int light) {
            emit(pose, light, font.prepareBackground(x0, y0, x1, y1, color));
        }

        private void emit(PoseStack pose, int light, TextRenderable renderable) {
            if (overflow) return;
            var texture = renderable.textureView();
            if (texture == null) return;
            var out = new Quad(light);
            renderable.render(pose.last().pose(), out, light, false);
            int size = out.points.size();
            if (size == 0) return;
            if (size % 4 != 0 || vertices + size > MAX_VERTICES) {
                overflow = true;
                return;
            }
            Run previous = runs.isEmpty() ? null : runs.getLast();
            if (previous == null || previous.texture != texture) {
                previous = new Run(texture, new ArrayList<>());
                runs.add(previous);
            }
            previous.vertices.addAll(out.points);
            vertices += size;
        }

        void draw(CommandEncoder encoder, RenderTarget target, Matrix4f clip, Vector4f plane,
                  GpuTextureView lightmap) {
            PortalTexts.draw(encoder, target, clip, plane, lightmap, runs);
        }
    }

    private static void draw(CommandEncoder encoder, RenderTarget target, Matrix4f clip, Vector4f plane,
                             GpuTextureView lightmap, List<Run> runs) {
        if (runs.isEmpty() || lightmap == null) return;
        var heap = encoder.transientMemory();
        GpuBufferSlice view;
        try (var mapped = heap.allocateGpuMapped(80,
                RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment(), GpuBuffer.USAGE_UNIFORM)) {
            clip.get(0, mapped.data());
            plane.get(64, mapped.data());
            view = mapped.slice();
        }
        var draws = new ArrayList<Draw>();
        for (Run run : runs) {
            int size = run.vertices.size() / 4 * 6;
            GpuBufferSlice buffer;
            try (var mapped = heap.allocateGpuMapped(size * 28, 16, GpuBuffer.USAGE_VERTEX)) {
                var data = mapped.data();
                int offset = 0;
                for (int q = 0; q < run.vertices.size(); q += 4) {
                    for (int k : TRIANGLES) {
                        Vertex v = run.vertices.get(q + k);
                        data.putFloat(offset, v.x).putFloat(offset + 4, v.y).putFloat(offset + 8, v.z)
                                .putFloat(offset + 12, v.u).putFloat(offset + 16, v.v)
                                .put(offset + 20, (byte) (v.color >>> 16)).put(offset + 21, (byte) (v.color >>> 8))
                                .put(offset + 22, (byte) v.color).put(offset + 23, (byte) (v.color >>> 24))
                                .putShort(offset + 24, (short) v.block).putShort(offset + 26, (short) v.sky);
                        offset += 28;
                    }
                }
                buffer = mapped.slice();
            }
            draws.add(new Draw(run.texture, buffer, size));
        }
        var colorPipeline = RenderSystem.getCompiledPipeline(COLOR);
        var monoPipeline = RenderSystem.getCompiledPipeline(MONOCHROME);
        var sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        try (var pass = encoder.createRenderPass(() -> "Portal display text", target.getColorTextureView(),
                Optional.empty(), target.getDepthTextureView(), OptionalDouble.empty())) {
            for (Draw draw : draws) {
                pass.setPipeline(draw.texture.texture().getFormat() == GpuFormat.R8_UNORM ? monoPipeline : colorPipeline);
                pass.setUniform("TextView", view);
                pass.setUniform("GlyphTexture", draw.texture, sampler);
                pass.setUniform("TextLightmap", lightmap, sampler);
                pass.setVertexBuffer(0, draw.slice);
                pass.draw(draw.size, 1, 0, 0);
            }
        }
    }

    private static final class Vertex {
        float x, y, z, u, v;
        int color = -1, block, sky;
    }

    private static final class Quad implements VertexConsumer {
        final List<Vertex> points = new ArrayList<>(4);
        final int light;
        Vertex last;
        Quad(int light) { this.light = light; }

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            last = new Vertex();
            last.x = x;
            last.y = y;
            last.z = z;
            last.block = LightCoordsUtil.block(light);
            last.sky = LightCoordsUtil.sky(light);
            points.add(last);
            return this;
        }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) {
            return setColor(a << 24 | r << 16 | g << 8 | b);
        }
        @Override public VertexConsumer setColor(int c) { last.color = c; return this; }
        @Override public VertexConsumer setUv(float u, float v) { last.u = u; last.v = v; return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int block, int sky) { last.block = block >> 4; last.sky = sky >> 4; return this; }
        @Override public VertexConsumer setUv3(float u, float v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
        @Override public VertexConsumer setLineWidth(float width) { return this; }
    }
}
