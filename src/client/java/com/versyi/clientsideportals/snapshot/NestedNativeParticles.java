package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.ParticlesRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

import java.util.Optional;
import java.util.OptionalDouble;

/** Extracts vanilla particle states for a nested camera and submits them to its target. */
final class NestedNativeParticles {
    private static Renderer renderer;

    private NestedNativeParticles() {}

    static Frame capture(Minecraft client, String destinationDimension, Vec3 origin, Vec3 eye,
                         Matrix4f clip, TextCameraAngles angles) {
        if (client.level == null || !destinationDimension.equals(client.level.dimension().identifier().toString())
                || !engineHasParticles(client.particleEngine)) return Frame.EMPTY;

        var camera = new PreviewCamera();
        camera.configure(client.level, origin.add(eye), angles);
        var frustum = new Frustum(new Matrix4f(clip), new Matrix4f());
        frustum.prepare(origin.x, origin.y, origin.z);

        var particles = new ParticlesRenderState();
        client.particleEngine.extract(particles, frustum, camera,
                client.getDeltaTracker().getGameTimeDeltaPartialTick(false));
        boolean visible = particles.particles.stream().anyMatch(group ->
                !(group instanceof QuadParticleRenderState quads) || !quads.isEmpty());
        if (!visible) return Frame.EMPTY;

        var hostProjection = new Matrix4f(client.gameRenderer.gameRenderState()
                .levelRenderState.cameraRenderState.projectionMatrix);
        var cameraState = new CameraRenderState();
        cameraState.pos = camera.position();
        cameraState.blockPos = camera.blockPosition();
        cameraState.xRot = camera.xRot();
        cameraState.yRot = camera.yRot();
        cameraState.orientation.set(camera.rotation());
        cameraState.initialized = true;
        cameraState.cullFrustum = frustum;
        cameraState.projectionMatrix.set(hostProjection);
        cameraState.viewRotationMatrix.set(camera.getViewRotationMatrix(new Matrix4f()));

        return new Frame(client.level, particles, cameraState, new Matrix4f(clip), eye, hostProjection);
    }

    static void draw(Minecraft client, CommandEncoder encoder, RenderTarget target, Frame frame) {
        if (frame == null || !frame.visible || client.level != frame.level) return;
        var modelView = new Matrix4f(frame.hostProjection).invert()
                .mul(new Matrix4f(frame.clip).translate((float) frame.eye.x, (float) frame.eye.y, (float) frame.eye.z));
        if (!modelView.isFinite()) return;

        var submits = new SubmitNodeStorage();
        submits.setUseImprovedTransparency(client.gameRenderer.useImprovedTransparency());
        frame.particles.submit(submits, frame.camera);
        var renderer = renderer(client);
        var stack = RenderSystem.getModelViewStack();
        stack.pushMatrix();
        try {
            // Vanilla particle vertices are camera-relative. Cancel the host projection
            // so the nested portal clip is the final transform into this target.
            stack.set(modelView);
            try (var prepared = renderer.dispatcher.prepareFrame(submits);
                 var pass = encoder.createRenderPass(() -> "Nested Minecraft native particles",
                         target.getColorTextureView(), Optional.empty(), target.getDepthTextureView(),
                         OptionalDouble.empty())) {
                prepared.executeSolid(pass);
                prepared.executeTranslucentAfterTerrain(pass);
            }
        } finally {
            try {
                renderer.buffers.endFrame();
            } finally {
                stack.popMatrix();
            }
        }
    }

    private static Renderer renderer(Minecraft client) {
        if (renderer == null || !renderer.matches(client)) {
            if (renderer != null) renderer.close();
            renderer = new Renderer(client);
        }
        return renderer;
    }

    private static boolean engineHasParticles(ParticleEngine engine) {
        String counts = engine.countParticles();
        int totalMarker = counts.lastIndexOf('T');
        if (totalMarker < 0) return true;
        try {
            return Integer.parseInt(counts.substring(totalMarker + 1)) > 0;
        } catch (NumberFormatException unknownFormat) {
            return true;
        }
    }

    static final class Frame {
        static final Frame EMPTY = new Frame(null, null, null, null, Vec3.ZERO, new Matrix4f(), false);

        private final ClientLevel level;
        private final ParticlesRenderState particles;
        private final CameraRenderState camera;
        private final Matrix4f clip;
        private final Vec3 eye;
        private final Matrix4f hostProjection;
        private final boolean visible;

        private Frame(ClientLevel level, ParticlesRenderState particles, CameraRenderState camera,
                      Matrix4f clip, Vec3 eye, Matrix4f hostProjection) {
            this(level, particles, camera, clip, eye, hostProjection, true);
        }

        private Frame(ClientLevel level, ParticlesRenderState particles, CameraRenderState camera,
                      Matrix4f clip, Vec3 eye, Matrix4f hostProjection, boolean visible) {
            this.level = level;
            this.particles = particles;
            this.camera = camera;
            this.clip = clip;
            this.eye = eye;
            this.hostProjection = hostProjection;
            this.visible = visible;
        }

        boolean visible() { return visible; }
    }

    private static final class PreviewCamera extends Camera {
        void configure(ClientLevel level, Vec3 position, TextCameraAngles angles) {
            setLevel(level);
            setPosition(position);
            setRotation(angles.yaw(), angles.pitch());
        }
    }

    private static final class Renderer {
        private final RenderBuffers buffers = new RenderBuffers(1);
        private final FeatureRenderDispatcher dispatcher;
        private final Minecraft client;
        private final Object models;
        private final Object atlases;

        private Renderer(Minecraft client) {
            this.client = client;
            models = client.getModelManager();
            atlases = client.getAtlasManager();
            dispatcher = new FeatureRenderDispatcher(buffers, client.getModelManager(), client.getAtlasManager(),
                    client.font, client.gameRenderer.gameRenderState());
        }

        private boolean matches(Minecraft client) {
            return this.client == client && models == client.getModelManager() && atlases == client.getAtlasManager();
        }

        private void close() {
            dispatcher.close();
            buffers.close();
        }
    }
}
