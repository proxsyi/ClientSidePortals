package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Developer-only live pass for a single captured section and two aligned Nether openings. */
final class PreviewSession {
    private static final double MAX_DISTANCE = 20;
    private static Active active;
    private static long frames;

    static void register() {
        LevelRenderEvents.END_MAIN.register(PreviewSession::draw);
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (active != null && (client.level != active.level || !stillLit(active))) stop();
        });
    }

    static void start(ClientLevel level, PortalOpening viewer, PortalOpening destination,
                      SectionCompiler.Results mesh) {
        if (viewer.axis() != destination.axis() || viewer.width() != destination.width()
                || viewer.height() != destination.height()) {
            throw new IllegalArgumentException("This prototype requires aligned, equal-size openings");
        }
        stop();
        var next = new Active(level, viewer, destination);
        try {
            for (var layer : List.of(ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT)) {
                var source = mesh.renderedLayers.get(layer);
                if (source == null) continue;
                GpuBuffer buffer = RenderSystem.getDevice().createBuffer(() -> "Snapshot section " + layer.label(),
                        GpuBuffer.USAGE_VERTEX, source.vertexBuffer());
                next.buffers.add(buffer);
                next.layers.add(new PreviewTarget.Layer(buffer.slice(), source.drawState().indexCount()));
            }
            if (!next.layers.isEmpty()) active = next;
        } catch (RuntimeException e) {
            next.close();
            throw e;
        }
    }

    static void stop() {
        Active previous = active;
        active = null;
        if (previous != null) RenderSystem.queueFencedTask(previous::close);
    }

    static long frameCount() {
        return frames;
    }

    private static boolean stillLit(Active session) {
        PortalOpening opening = session.viewer;
        for (int dy = 0; dy < opening.height(); dy++) {
            for (int dx = 0; dx < opening.width(); dx++) {
                BlockPos pos = opening.corner().offset(opening.axis() == Direction.Axis.X ? dx : 0,
                        dy, opening.axis() == Direction.Axis.Z ? dx : 0);
                if (!session.level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return false;
                var state = session.level.getBlockState(pos);
                if (!state.is(Blocks.NETHER_PORTAL) || state.getValue(NetherPortalBlock.AXIS) != opening.axis()) return false;
            }
        }
        return true;
    }

    private static void draw(LevelRenderContext context) {
        Active session = active;
        if (session == null) return;
        var camera = context.levelState().cameraRenderState;
        var host = context.gameRenderer().mainRenderTarget();
        if (camera == null || !camera.initialized || camera.isPanoramicMode || host == null || !host.hasDepth()) return;
        Vec3 position = camera.pos;
        PortalOpening local = session.viewer;
        Vec3 center = center(local);
        if (position.distanceToSqr(center) > MAX_DISTANCE * MAX_DISTANCE) return;
        boolean normalZ = local.axis() == Direction.Axis.X;
        double signed = normalZ ? position.z - center.z : position.x - center.x;
        if (Math.abs(signed) < 0.35) return;

        // Match the host camera projection and direction. Only identical axis, equal-size pairs
        // use this translation; rotated pairs await the Rust transform bridge.
        SectionPos section = SectionPos.of(session.destination.corner());
        Vec3 destinationEye = position.add(center(session.destination).subtract(center));
        Vec3 origin = new Vec3(section.x() * 16.0, section.y() * 16.0, section.z() * 16.0);
        Vec3 localEye = destinationEye.subtract(origin);
        var common = new Matrix4f(camera.projectionMatrix).mul(camera.viewRotationMatrix);
        var clip = new Matrix4f(common).translate((float) -localEye.x, (float) -localEye.y, (float) -localEye.z);

        double sign = Math.signum(signed);
        Vec3 destinationPlane = center(session.destination).subtract(origin);
        Vector4f plane = normalZ ? new Vector4f(0, 0, (float) -sign, (float) (sign * destinationPlane.z - 0.15))
                : new Vector4f((float) -sign, 0, 0, (float) (sign * destinationPlane.x - 0.15));
        // Center plane is biased toward the current viewer to avoid coincident vanilla portal depth.
        var polygon = mask(local, position, 0.19 * sign);
        if (camera.cullFrustum != null) {
            var p = local.corner();
            var box = new net.minecraft.world.phys.AABB(p.getX(), p.getY(), p.getZ(),
                    p.getX() + (normalZ ? local.width() : 1), p.getY() + local.height(),
                    p.getZ() + (normalZ ? 1 : local.width()));
            if (!camera.cullFrustum.isVisible(box)) return;
        }
        try {
            session.target(host.width, host.height);
            session.target.drawUploaded(Minecraft.getInstance(), session.layers, clip, plane);
            PortalComposite.draw(session.target.target(), host, common, polygon);
            frames++;
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger("client_side_portals").warn("Preview prototype disabled after render error", failure);
            stop();
        }
    }

    private static List<Vector3fc> mask(PortalOpening portal, Vec3 eye, double normalBias) {
        boolean z = portal.axis() == Direction.Axis.X;
        var p = portal.corner();
        double x = p.getX() + (z ? 0 : 0.5 + normalBias) - eye.x;
        double y = p.getY() - eye.y;
        double depth = p.getZ() + (z ? 0.5 + normalBias : 0) - eye.z;
        double widthX = z ? portal.width() : 0;
        double widthZ = z ? 0 : portal.width();
        return List.of(vector(x, y, depth), vector(x + widthX, y, depth + widthZ),
                vector(x + widthX, y + portal.height(), depth + widthZ), vector(x, y + portal.height(), depth));
    }

    private static Vec3 center(PortalOpening portal) {
        boolean z = portal.axis() == Direction.Axis.X;
        var p = portal.corner();
        return new Vec3(p.getX() + (z ? portal.width() / 2.0 : 0.5),
                p.getY() + portal.height() / 2.0, p.getZ() + (z ? 0.5 : portal.width() / 2.0));
    }

    private static Vector3f vector(double x, double y, double z) {
        return new Vector3f((float) x, (float) y, (float) z);
    }

    private static final class Active implements AutoCloseable {
        final ClientLevel level;
        final PortalOpening viewer;
        final PortalOpening destination;
        final List<GpuBuffer> buffers = new ArrayList<>();
        final List<PreviewTarget.Layer> layers = new ArrayList<>();
        PreviewTarget target;

        Active(ClientLevel level, PortalOpening viewer, PortalOpening destination) {
            this.level = Objects.requireNonNull(level);
            this.viewer = viewer;
            this.destination = destination;
        }

        void target(int width, int height) {
            float scale = Math.min(1, 512f / Math.max(width, height));
            int w = Math.max(1, Math.round(width * scale));
            int h = Math.max(1, Math.round(height * scale));
            if (target != null && target.target().width == w && target.target().height == h) return;
            if (target != null) {
                PreviewTarget old = target;
                RenderSystem.queueFencedTask(old::close);
            }
            target = new PreviewTarget(w, h);
        }

        @Override public void close() {
            buffers.forEach(GpuBuffer::close);
            if (target != null) target.close();
        }
    }
}
