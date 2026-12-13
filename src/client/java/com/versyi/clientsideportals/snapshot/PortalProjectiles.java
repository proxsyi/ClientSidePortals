package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.config.PortalSettings;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/** Short visual continuation of a locally observed projectile. It never creates or controls an entity. */
final class PortalProjectiles {
    private static final int MAX_SAMPLES = 24;
    private static final int MAX_CUES = 8;
    private static final long LIFETIME_NS = 360_000_000L;
    private static long cuesStarted, cuesDrawn, modelDraws, itemDraws, customDraws;
    private Map<Integer, Vec3> last = Map.of();
    private final Map<Integer, Long> recent = new HashMap<>();
    private final ArrayList<Cue> cues = new ArrayList<>();
    private boolean renderFailed;

    static long startedCount() { return cuesStarted; }
    static long drawCount() { return cuesDrawn; }
    static long modelDrawCount() { return modelDraws; }
    static long itemDrawCount() { return itemDraws; }
    static long customDrawCount() { return customDraws; }

    void tick(Minecraft client, ClientLevel level, PortalOpening opening, PortalOpening destination) {
        if (renderFailed) return;
        if (!PortalSettings.projectilePreviews()) {
            cues.clear();
            recent.clear();
            last = Map.of();
            return;
        }
        long now = System.nanoTime();
        expire(now);
        var transform = new NetherViewTransform(opening, destination);
        Vec3 base = Vec3.atLowerCornerOf(opening.corner());
        boolean normalZ = opening.axis() == Direction.Axis.X;
        var area = new AABB(base, base.add(normalZ ? opening.width() : 1, opening.height(),
                normalZ ? 1 : opening.width())).inflate(2.5);
        var next = new HashMap<Integer, Vec3>();
        for (var projectile : level.getEntitiesOfClass(Projectile.class, area, p -> !p.isInvisible())) {
            if (next.size() >= MAX_SAMPLES) break;
            if (projectile.isRemoved()) continue;
            Vec3 at = projectile.position();
            int id = projectile.getId();
            next.put(id, at);
            if (cues.size() >= MAX_CUES || recent.containsKey(id)) continue;
            Vec3 previous = last.get(id);
            Vec3 motion = projectile.getDeltaMovement();
            Vec3 displacement = previous == null ? Vec3.ZERO : at.subtract(previous);
            Vec3 hit = displacement.lengthSqr() > 0 && displacement.lengthSqr() <= 16 * 16
                    ? intersection(opening, previous, at) : null;
            boolean crossed = hit != null;
            if (crossed || motion.lengthSqr() < 0.0144 && previous != null) motion = displacement;
            double speed = motion.length();
            if (!Double.isFinite(speed) || speed < 1e-5) continue;
            // A projectile may leave the local level before the next observed tick. Predict only
            // a short, unobstructed path to the aperture, never hits or destination interactions.
            if (hit == null) {
                if (speed < 0.025 || speed > 6) continue;
                hit = intersection(opening, at, at.add(motion.scale(Math.min(2, 1.3 / speed))));
                if (hit == null || level.clip(new ClipContext(at, hit, ClipContext.Block.COLLIDER,
                        ClipContext.Fluid.NONE, projectile)).getType() != HitResult.Type.MISS) continue;
            }
            recent.put(id, now);
            // This is a fresh, client-owned renderer state, not a new or modified game entity.
            // A renderer may decline or throw for an unsupported data-driven render path.
            try {
                var renderer = client.getEntityRenderDispatcher().getRenderer(projectile);
                var state = renderer.createRenderState(projectile, 1f);
                var probe = BlockPos.containing(projectile.getLightProbePosition(1f));
                int rendererBlock = LightCoordsUtil.block(state.lightCoords);
                int sourceBlock = level.getBrightness(LightLayer.BLOCK, probe);
                int emission = projectile.isOnFire() || rendererBlock > sourceBlock ? rendererBlock : 0;
                state.nameTag = null;
                state.scoreText = null;
                state.leashStates = null;
                state.shadowPieces.clear();
                state.displayFireAnimation = false;
                state.outlineColor = EntityRenderState.NO_OUTLINE;

                // A predicted crossing must not appear before the observed motion reaches the plane.
                long begins = crossed ? now
                        : now + (long) (Math.min(2, at.distanceTo(hit) / speed) * 50_000_000L);
                var direction = transform.mapVector(motion.normalize());
                Vec3 localX = transform.mapVector(new Vec3(1, 0, 0));
                float rotation = (float) Math.atan2(-localX.z, localX.x);
                cues.add(new Cue(transform.mapPoint(hit), direction, Math.min(6, speed), begins,
                        state, emission, rotation));
            } catch (RuntimeException unsupported) {
                continue;
            }
            cuesStarted++;
        }
        last = next;
    }

    static Vec3 intersection(PortalOpening opening, Vec3 from, Vec3 to) {
        boolean normalZ = opening.axis() == Direction.Axis.X;
        Vec3 corner = Vec3.atLowerCornerOf(opening.corner());
        double coordinate = (normalZ ? corner.z : corner.x) + 0.5;
        double a = (normalZ ? from.z : from.x) - coordinate;
        double b = (normalZ ? to.z : to.x) - coordinate;
        if (!Double.isFinite(a) || !Double.isFinite(b) || Math.abs(a - b) < 1e-6
                || (a > 0) == (b > 0)) return null;
        double t = a / (a - b);
        if (t < 0 || t > 1) return null;
        Vec3 hit = from.lerp(to, t);
        double horizontal = normalZ ? hit.x - corner.x : hit.z - corner.z;
        double vertical = hit.y - corner.y;
        return horizontal >= 0 && horizontal < opening.width() && vertical >= 0 && vertical < opening.height()
                ? hit : null;
    }

    private void expire(long now) {
        cues.removeIf(cue -> now - cue.created >= LIFETIME_NS);
        recent.entrySet().removeIf(entry -> now - entry.getValue() >= LIFETIME_NS * 3);
    }

    boolean animating(long now) {
        expire(now);
        return !cues.isEmpty();
    }

    void draw(Minecraft client, CommandEncoder encoder, RenderTarget target, Vec3 origin,
              Vec3 eye, Matrix4f clip, Vector4f plane, long now, SnapshotBlockLight destinationLight,
              boolean netherLighting, GpuTextureView lightmap) {
        if (!PortalSettings.projectilePreviews()) {
            cues.clear();
            return;
        }
        if (cues.isEmpty() || destinationLight == null) return;
        var camera = new CameraRenderState();
        var sourceCamera = client.getEntityRenderDispatcher().camera;
        if (sourceCamera == null) return;
        // Both the billboard and the object's model will rotate into the destination basis.
        camera.orientation = new Quaternionf(sourceCamera.rotation());
        camera.pos = sourceCamera.position();
        camera.initialized = true;
        var outgoing = new NativePreviewProps.Geometry(client, true);
        int drawTally = 0, modelTally = 0, itemTally = 0, customTally = 0;
        for (var iterator = cues.iterator(); iterator.hasNext();) {
            var cue = iterator.next();
            long elapsed = now - cue.created;
            if (elapsed < 0 || elapsed >= LIFETIME_NS) continue;
            Vec3 worldPosition = cue.origin.add(cue.direction.scale(cue.speed * elapsed / 50_000_000.0));
            Vec3 center = worldPosition.subtract(origin);
            if (!NativePreviewProps.visible(center, eye, clip, plane, 1f)) continue;
            var probe = BlockPos.containing(worldPosition.add(0, cue.state.eyeHeight, 0));
            var block = destinationLight.at(probe, LightLayer.BLOCK);
            if (block.isEmpty()) continue;
            var sky = destinationLight.at(probe, LightLayer.SKY);
            cue.state.lightCoords = LightCoordsUtil.pack(Math.max(block.getAsInt(), cue.emission), sky.orElse(0));
            // A fresh stack isolates this renderer from the next one if its submit() is unbalanced.
            var pose = new PoseStack();
            try {
                var renderer = client.getEntityRenderDispatcher().getRenderer(cue.state);
                pose.translate(center);
                pose.rotate(new Quaternionf().rotationY(cue.rotation));
                pose.translate(renderer.getRenderOffset(cue.state));
                int modelsBefore = outgoing.modelQuads;
                int customBefore = outgoing.customQuads;
                int quadsBefore = outgoing.quads;
                renderer.submit(cue.state, pose, outgoing, camera);
                if (outgoing.quads > quadsBefore) {
                    drawTally++;
                    if (outgoing.modelQuads > modelsBefore) modelTally++;
                    if (outgoing.customQuads > customBefore) customTally++;
                    if (outgoing.quads - quadsBefore > outgoing.modelQuads - modelsBefore) itemTally++;
                }
            } catch (RuntimeException unsupported) {
                // Unsupported renderers must not disable the portal or be retried every frame.
                iterator.remove();
            }
        }
        try {
            outgoing.draw(encoder, target, clip, plane);
            outgoing.drawBoats(encoder, target, clip, plane, netherLighting, lightmap);
            cuesDrawn += drawTally;
            modelDraws += modelTally;
            itemDraws += itemTally;
            customDraws += customTally;
        } catch (RuntimeException failure) {
            renderFailed = true;
            cues.clear();
            org.slf4j.LoggerFactory.getLogger("client_side_portals")
                    .warn("Native projectile preview disabled for this opening", failure);
        }
    }

    private record Cue(Vec3 origin, Vec3 direction, double speed, long created, EntityRenderState state,
                       int emission, float rotation) {}
}
