package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Short visual continuation of a locally observed vanilla projectile. It never creates or controls an entity. */
final class PortalProjectiles {
    private static final int MAX_SAMPLES = 24;
    private static final int MAX_CUES = 8;
    private static final long LIFETIME_NS = 360_000_000L;
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};
    enum Kind {
        ARROW("arrow", 0.25),
        SNOWBALL("snowball", 0.17),
        EGG("egg", 0.17),
        BLUE_EGG("blue_egg", 0.17),
        BROWN_EGG("brown_egg", 0.17),
        PEARL("ender_pearl", 0.17);

        final Identifier sprite;
        final double half;

        Kind(String texture, double half) {
            this.sprite = Identifier.withDefaultNamespace("item/" + texture);
            this.half = half;
        }
    }

    private static long cuesStarted, cuesDrawn;
    private static final long[] startedByKind = new long[Kind.values().length];
    private static final long[] drawnByKind = new long[Kind.values().length];
    private Map<Integer, Vec3> last = Map.of();
    private final Map<Integer, Long> recent = new HashMap<>();
    private final ArrayList<Cue> cues = new ArrayList<>();

    static long startedCount() { return cuesStarted; }
    static long drawCount() { return cuesDrawn; }
    static long startedCount(Kind kind) { return startedByKind[kind.ordinal()]; }
    static long drawCount(Kind kind) { return drawnByKind[kind.ordinal()]; }

    private static boolean supported(Projectile entity) {
        var type = entity.getType();
        return entity instanceof AbstractArrow || type == EntityTypes.SNOWBALL
                || type == EntityTypes.EGG || type == EntityTypes.ENDER_PEARL;
    }

    private static Kind kind(Projectile entity) {
        if (entity.getType() == EntityTypes.SNOWBALL) return Kind.SNOWBALL;
        if (entity.getType() == EntityTypes.ENDER_PEARL) return Kind.PEARL;
        if (entity instanceof ThrowableItemProjectile thrown && entity.getType() == EntityTypes.EGG) {
            var item = thrown.getItem();
            if (item.is(Items.BLUE_EGG)) return Kind.BLUE_EGG;
            if (item.is(Items.BROWN_EGG)) return Kind.BROWN_EGG;
            return Kind.EGG;
        }
        return Kind.ARROW;
    }

    void tick(ClientLevel level, PortalOpening opening, PortalOpening destination) {
        long now = System.nanoTime();
        expire(now);
        var transform = new NetherViewTransform(opening, destination);
        Vec3 base = Vec3.atLowerCornerOf(opening.corner());
        boolean normalZ = opening.axis() == Direction.Axis.X;
        var area = new AABB(base, base.add(normalZ ? opening.width() : 1, opening.height(),
                normalZ ? 1 : opening.width())).inflate(2.5);
        var next = new HashMap<Integer, Vec3>();
        for (var projectile : level.getEntitiesOfClass(Projectile.class, area, PortalProjectiles::supported)) {
            if (next.size() >= MAX_SAMPLES) break;
            if (projectile.isRemoved()) continue;
            Vec3 at = projectile.position();
            int id = projectile.getId();
            next.put(id, at);
            if (cues.size() >= MAX_CUES || recent.containsKey(id)) continue;
            Vec3 previous = last.get(id);
            Vec3 motion = projectile.getDeltaMovement();
            if (motion.lengthSqr() < 0.0144 && previous != null) motion = at.subtract(previous);
            double speed = motion.length();
            if (!Double.isFinite(speed) || speed < 0.12 || speed > 6) continue;
            Vec3 hit = previous == null ? null : intersection(opening, previous, at);
            // A projectile may leave the local level before the next observed tick. Predict only
            // a short, unobstructed path to the aperture, never hits or destination interactions.
            if (hit == null) {
                hit = intersection(opening, at, at.add(motion.scale(Math.min(2, 1.3 / speed))));
                if (hit == null || level.clip(new ClipContext(at, hit, ClipContext.Block.COLLIDER,
                        ClipContext.Fluid.NONE, projectile)).getType() != HitResult.Type.MISS) continue;
            }
            Kind kind = kind(projectile);
            var direction = transform.mapVector(motion.normalize());
            cues.add(new Cue(transform.mapPoint(hit), direction, Math.min(0.52, speed), now, kind));
            recent.put(id, now);
            cuesStarted++;
            startedByKind[kind.ordinal()]++;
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
              Vec3 eye, Matrix4f clip, Vector4f plane, long now) {
        if (cues.isEmpty() || !(client.getTextureManager().getTexture(TextureAtlas.LOCATION_ITEMS)
                instanceof TextureAtlas atlas)) return;
        List<Spark> sparks = new ArrayList<>(cues.size());
        for (var cue : cues) {
            double age = Math.max(0, now - cue.created) / (double) LIFETIME_NS;
            if (age >= 1) continue;
            var sprite = atlas.getSprite(cue.kind.sprite);
            if (sprite == atlas.missingSprite()) continue;
            Vec3 center = cue.origin.subtract(origin).add(cue.direction.scale(0.23 + age * 7 * cue.speed));
            if (center.distanceToSqr(eye) > 40 * 40) continue;
            double half = cue.kind.half * (1 - age * 0.6);
            Vec3 side = new Vec3(eye.z - center.z, 0, center.x - eye.x).normalize().scale(half);
            if (side.lengthSqr() < 1e-5) side = new Vec3(half, 0, 0);
            sparks.add(new Spark(center, side, half, sprite, cue.kind));
        }
        if (sparks.isEmpty()) return;
        PreviewDrops.drawAtlas(encoder, target, atlas, clip, plane, sparks.size() * 6, data -> {
            int offset = 0;
            for (var spark : sparks) {
                for (int corner : TRIANGLES) {
                    boolean right = corner == 1 || corner == 2;
                    boolean upper = corner >= 2;
                    Vec3 point = spark.center.add(spark.side.scale(right ? 1 : -1)).add(0, upper ? spark.half : -spark.half, 0);
                    data.putFloat(offset, (float) point.x).putFloat(offset + 4, (float) point.y)
                            .putFloat(offset + 8, (float) point.z)
                            .putFloat(offset + 12, right ? spark.sprite.getU1() : spark.sprite.getU0())
                            .putFloat(offset + 16, upper ? spark.sprite.getV0() : spark.sprite.getV1());
                    offset += 20;
                }
            }
        });
        cuesDrawn += sparks.size();
        for (var spark : sparks) drawnByKind[spark.kind.ordinal()]++;
    }

    private record Cue(Vec3 origin, Vec3 direction, double speed, long created, Kind kind) {}
    private record Spark(Vec3 center, Vec3 side, double half, TextureAtlasSprite sprite, Kind kind) {}
}
