package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.compat.iris.NativeArrivalPipelines;
import com.versyi.clientsideportals.render.PortalRasterWindow;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.versyi.clientsideportals.mixin.NativeSkyDraw;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.Optional;
import java.util.OptionalDouble;

/** Draws an offscreen background without rebinding Minecraft's main target or camera state. */
final class DetachedSky {
    private static final Identifier SKY_SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/snapshot_sky");
    private static final Identifier END_SKY = Identifier.withDefaultNamespace("textures/environment/end_sky.png");
    private static final RenderPipeline PIPELINE = RenderPipelines.register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/snapshot_sky"))
            .withVertexShader(SKY_SHADER).withFragmentShader(SKY_SHADER)
            .withBindGroupLayout(BindGroupLayout.builder().withUniform("SkyView", UniformType.UNIFORM_BUFFER)
                    .withUniform("EndSky", UniformType.COMBINED_IMAGE_SAMPLER).build())
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withVertexBinding(0, DefaultVertexFormat.POSITION)
            .withColorTargetState(ColorTargetState.DEFAULT).withCull(false).build());

    private static final float RADIANS = (float) (Math.PI / 180.0);

    private DetachedSky() {}

    static void register() {}

    static boolean draw(Minecraft client, CommandEncoder encoder, RenderTarget target, Matrix4f clip,
                        Vec3 eye, PortalRasterWindow window, SnapshotAtmosphere atmosphere) {
        if (atmosphere.skybox() == Skybox.NONE) return false;
        var heap = encoder.transientMemory();
        GpuBufferSlice vertices, view;
        try (var mapped = heap.allocateGpuMapped(36, 16, GpuBuffer.USAGE_VERTEX)) {
            var data = mapped.data();
            data.putFloat(0, -1).putFloat(4, -1).putFloat(8, 0);
            data.putFloat(12, 3).putFloat(16, -1).putFloat(20, 0);
            data.putFloat(24, -1).putFloat(28, 3).putFloat(32, 0);
            vertices = mapped.slice();
        }
        // Remove camera position in the destination's local coordinates, but keep the
        // transformed direction, the host's FOV and any active projection offsets.
        var cameraAtOrigin = new Matrix4f(clip).translate((float) eye.x, (float) eye.y, (float) eye.z);
        int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        try (var mapped = heap.allocateGpuMapped(112, alignment, GpuBuffer.USAGE_UNIFORM)) {
            var data = mapped.data();
            // Remove the camera translation before inversion to keep the sky anchored at infinity.
            new Matrix4f(cameraAtOrigin).invert().get(0, data);
            var sky = atmosphere.skyColor();
            var fog = atmosphere.fogColor();
            data.putFloat(64, sky.x()).putFloat(68, sky.y()).putFloat(72, sky.z()).putFloat(76, 1);
            data.putFloat(80, fog.x()).putFloat(84, fog.y()).putFloat(88, fog.z()).putFloat(92, 1);
            data.putFloat(96, atmosphere.skybox() == Skybox.END ? 1 : 0)
                    .putFloat(100, 0).putFloat(104, 0).putFloat(108, 0);
            view = mapped.slice();
        }
        SnapshotCelestials sample = atmosphere.skybox() == Skybox.OVERWORLD ? atmosphere.celestials() : null;
        GpuBufferSlice celestialProjection = null;
        if (sample != null && client.levelRenderer.skyRenderer() != null) {
            try (var mapped = heap.allocateGpuMapped(RenderSystem.PROJECTION_MATRIX_UBO_SIZE,
                    alignment, GpuBuffer.USAGE_UNIFORM)) {
                cameraAtOrigin.get(0, mapped.data());
                celestialProjection = mapped.slice();
            }
        }
        try (var pass = encoder.createRenderPass(() -> "Portal destination sky",
                target.getColorTextureView(), Optional.of(atmosphere.clearColor()), null, OptionalDouble.empty())) {
            if (window != null) pass.enableScissor(window.x(), window.y(), window.width(), window.height());
            pass.setPipeline(NativeArrivalPipelines.compiled(PIPELINE));
            pass.setUniform("SkyView", view);
            pass.setUniform("EndSky", client.getTextureManager().getTexture(END_SKY).getTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.setVertexBuffer(0, vertices);
            pass.draw(3, 1, 0, 0);
            if (celestialProjection != null) drawCelestials(client, pass, celestialProjection, sample);
        }
        return true;
    }

    private static void drawCelestials(Minecraft client, RenderPass pass, GpuBufferSlice projection,
                                       SnapshotCelestials sample) {
        var previous = RenderSystem.getProjectionMatrixBuffer();
        var previousType = RenderSystem.getProjectionType();
        var modelView = RenderSystem.getModelViewStack();
        var nativeSky = (NativeSkyDraw) (Object) client.levelRenderer.skyRenderer();
        var poses = new PoseStack();
        modelView.pushMatrix();
        try {
            modelView.identity();
            RenderSystem.setProjectionMatrix(projection, ProjectionType.PERSPECTIVE);
            nativeSky.csp$drawDawn(pass, poses, sample.sunDegrees() * RADIANS, sample.sunriseColor());
            nativeSky.csp$drawCelestials(pass, poses, sample.sunDegrees() * RADIANS,
                    sample.moonDegrees() * RADIANS, sample.starDegrees() * RADIANS,
                    sample.moonPhase(), sample.rainBrightness(), sample.starBrightness());
        } finally {
            RenderSystem.setProjectionMatrix(previous, previousType);
            modelView.popMatrix();
        }
    }
}
