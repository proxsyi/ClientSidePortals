package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.render.PortalRasterWindow;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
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
import com.versyi.clientsideportals.mixin.WeatherPreviewAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.WeatherEffectRenderer.ColumnInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

/** Uses vanilla column animation, UVs, and textures without sharing vanilla's render target or weather. */
final class PortalWeather {
    private static final Identifier RAIN = Identifier.withDefaultNamespace("textures/environment/rain.png");
    private static final Identifier SNOW = Identifier.withDefaultNamespace("textures/environment/snow.png");
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/portal_weather");
    private static final RenderPipeline PIPELINE = RenderPipelines.register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/portal_weather"))
            .withVertexShader(SHADER).withFragmentShader(SHADER)
            .withBindGroupLayout(BindGroupLayout.builder()
                    .withUniform("WeatherView", UniformType.UNIFORM_BUFFER)
                    .withUniform("Sampler0", UniformType.COMBINED_IMAGE_SAMPLER)
                    .withUniform("Sampler2", UniformType.COMBINED_IMAGE_SAMPLER)
                    .build())
            .withVertexBinding(0, DefaultVertexFormat.PARTICLE)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false))
            .withCull(false).build());
    private static final long TICK_NS = 50_000_000L;

    // Only the CPU geometry helper is used. Never call native prepare/render,
    // which allocate live-weather buffers and bind the active level's lightmap.
    private static WeatherPreviewAccess nativeGeometry;
    private static long renderedPasses;

    // Game tests read this on the render thread to verify the real crossing render path.
    static long renderedPasses() {
        return renderedPasses;
    }

    private static final boolean MATCH_ARRIVAL_CLOCK = net.fabricmc.loader.api.FabricLoader.getInstance()
            .isDevelopmentEnvironment() && Boolean.getBoolean("clientSidePortals.testNativeArrivalWeatherTime")
            && !net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("iris");
    private static Timing lastMatchedTime;
    private static long matchedTimeDraws;

    record Timing(long gameTick, float partial) {}

    static Timing matchingArrivalTime(Minecraft client, String destination) {
        if (!MATCH_ARRIVAL_CLOCK || client.level == null
                || !client.level.dimension().identifier().toString().equals(destination)) return null;
        // 26.3 GameRenderer.extract passes this partial to LevelExtractor,
        // and WeatherEffectRenderer seeds its native columns using that frame's
        // ClientLevel.getGameTime(), not a day-cycle clock or wall time.
        float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        return Float.isFinite(partial) && partial >= 0 && partial <= 1
                ? new Timing(client.level.getGameTime(), partial) : null;
    }

    static Timing lastMatchedTime() { return lastMatchedTime; }
    static long matchedTimeDraws() { return matchedTimeDraws; }

    private PortalWeather() {}

    static void register() {}

    static int draw(Minecraft client, CommandEncoder encoder, PreviewTarget target, SnapshotWeather weather,
                    SnapshotAtmosphere atmosphere, Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f exitPlane,
                    PortalRasterWindow window, long animationNanos) {
        return draw(client, encoder, target, weather, atmosphere, origin, eye, clip, exitPlane, window, animationNanos, null);
    }

    static int draw(Minecraft client, CommandEncoder encoder, PreviewTarget target, SnapshotWeather weather,
                    SnapshotAtmosphere atmosphere, Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f exitPlane,
                    PortalRasterWindow window, long animationNanos, Timing matchingTime) {
        if (!weather.wet()) return 0;
        int radius = Math.clamp(client.options.weatherRadius().get(), 0, SnapshotWeather.RENDER_RADIUS_LIMIT);
        Vec3 worldEye = origin.add(eye);
        int eyeX = Mth.floor(worldEye.x), eyeY = Mth.floor(worldEye.y), eyeZ = Mth.floor(worldEye.z);
        // Temperature was observed at the saved eye height. Do not invent
        // weather through a distant climate boundary or outside known columns.
        if (radius == 0 || Math.abs((long) eyeY - weather.eyeY()) > 4
                || Math.abs((long) eyeX - weather.centerX()) > radius + SnapshotWeather.SAMPLE_RADIUS
                || Math.abs((long) eyeZ - weather.centerZ()) > radius + SnapshotWeather.SAMPLE_RADIUS) return 0;
        if (nativeGeometry == null) {
            nativeGeometry = (WeatherPreviewAccess) new WeatherEffectRenderer();
        }
        long tick = matchingTime == null ? Math.floorDiv(animationNanos, TICK_NS) : matchingTime.gameTick();
        float partial = matchingTime == null ? Math.floorMod(animationNanos, TICK_NS) / (float) TICK_NS : matchingTime.partial();
        var rain = new ArrayList<ColumnInstance>();
        var snow = new ArrayList<ColumnInstance>();
        var random = RandomSource.createThreadLocalInstance();
        for (var column : weather.columns()) {
            int x = column.x(), z = column.z();
            int dx = x - eyeX, dz = z - eyeZ;
            if (Math.abs(dx) > radius || Math.abs(dz) > radius || (dx == 0 && dz == 0)) continue;
            int bottom = Math.max(eyeY - radius, column.topOfOccluder());
            int top = Math.max(eyeY + radius, column.topOfOccluder());
            if (top <= bottom) continue;
            // Same stable integer hash used by vanilla before building each column.
            random.setSeed((x * x * 3121 + x * 45238971) ^ (z * z * 418711 + z * 13761));
            if (column.snow()) {
                snow.add(nativeGeometry.csp$makeSnow(random, tick, x, bottom, top, z, column.light(), partial));
            } else {
                rain.add(nativeGeometry.csp$makeRain(random, tick, x, bottom, top, z, column.light(), partial));
            }
        }
        if (snow.isEmpty() && rain.isEmpty()) return 0;
        RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).getBuffer(Math.max(rain.size(), snow.size()) * 6);
        GpuBufferSlice uniforms = sceneUniforms(client, encoder, clip, exitPlane, eye, atmosphere);
        drawColumns(client, encoder, target, rain, RAIN, worldEye, 1, radius, weather.strength(), window, uniforms);
        drawColumns(client, encoder, target, snow, SNOW, worldEye, 0.8f, radius, weather.strength(), window, uniforms);
        renderedPasses++;
        if (matchingTime != null) {
            lastMatchedTime = matchingTime;
            matchedTimeDraws++;
        }
        return rain.size() + snow.size();
    }

    private static GpuBufferSlice sceneUniforms(Minecraft client, CommandEncoder encoder, Matrix4f clip,
            Vector4f exitPlane, Vec3 eye, SnapshotAtmosphere atmosphere) {
        int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        try (var mapped = encoder.transientMemory().allocateGpuMapped(112, alignment, GpuBuffer.USAGE_UNIFORM)) {
            var bytes = mapped.data();
            // Native weather quads are eye-relative; move clip and exit plane into that same frame.
            new Matrix4f(clip).translate((float) eye.x, (float) eye.y, (float) eye.z).get(0, bytes);
            bytes.putFloat(64, exitPlane.x).putFloat(68, exitPlane.y).putFloat(72, exitPlane.z)
                    .putFloat(76, (float) (exitPlane.w + exitPlane.x * eye.x + exitPlane.y * eye.y + exitPlane.z * eye.z));
            var fog = atmosphere.fogColor();
            bytes.putFloat(80, fog.x()).putFloat(84, fog.y()).putFloat(88, fog.z()).putFloat(92, 1);
            float distance = Math.max(16, client.options.getEffectiveRenderDistance() * 16f);
            bytes.putFloat(96, atmosphere.fogStart()).putFloat(100, atmosphere.fogEnd())
                    .putFloat(104, distance - Math.clamp(distance / 10, 4, 64)).putFloat(108, distance);
            return mapped.slice();
        }
    }

    private static void drawColumns(Minecraft client, CommandEncoder encoder, PreviewTarget target,
            List<ColumnInstance> columns, Identifier texture, Vec3 eye, float opacity, int radius,
            float strength, PortalRasterWindow window, GpuBufferSlice uniforms) {
        if (columns.isEmpty()) return;
        GpuBufferSlice vertices;
        int indices;
        try (var storage = ByteBufferBuilder.exactlySized(columns.size() * 4 * DefaultVertexFormat.PARTICLE.getVertexSize())) {
            var buffer = new BufferBuilder(storage, PrimitiveTopology.QUADS, DefaultVertexFormat.PARTICLE);
            nativeGeometry.csp$writeWeather(buffer, columns, eye, opacity, radius, strength);
            try (var mesh = buffer.buildOrThrow()) {
                vertices = encoder.transientMemory().uploadGpu(mesh.vertexBuffer(), 16, GpuBuffer.USAGE_VERTEX);
                indices = mesh.drawState().indexCount();
            }
        }
        var sequential = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        var indexBuffer = sequential.getBuffer(indices);
        var rainOrSnow = client.getTextureManager().getTexture(texture);
        var lighting = target.lightmap(client);
        try (var pass = encoder.createRenderPass(() -> "Portal detached precipitation",
                target.target().getColorTextureView(), Optional.empty(),
                target.target().getDepthTextureView(), OptionalDouble.empty())) {
            if (window != null) pass.enableScissor(window.x(), window.y(), window.width(), window.height());
            pass.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE));
            pass.setUniform("WeatherView", uniforms);
            pass.setUniform("Sampler0", rainOrSnow.getTextureView(), rainOrSnow.getSampler());
            pass.setUniform("Sampler2", lighting, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            pass.setVertexBuffer(0, vertices);
            pass.setIndexBuffer(indexBuffer, sequential.type());
            pass.drawIndexed(indices, 1, 0, 0, 0);
        }
    }
}
