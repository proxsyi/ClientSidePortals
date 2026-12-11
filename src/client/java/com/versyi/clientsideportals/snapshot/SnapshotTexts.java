package com.versyi.clientsideportals.snapshot;

import com.mojang.math.Transformation;
import com.versyi.clientsideportals.mixin.PortalDisplayData;
import com.versyi.clientsideportals.mixin.PortalTextDisplayData;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Display.TextDisplay;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.util.Arrays;

/** Strict visual subset: saves only bounded literal content, never serialized chat components or behaviors. */
record SnapshotTexts(Vec3 position, String text, int lineWidth, int opacity, int background, byte flags,
                     Display.BillboardConstraints billboard, float yaw, float pitch, float range, int light,
                     Matrix4fc transform) {
    static final int LIMIT = 24;
    private static final int STYLE_MASK = TextDisplay.FLAG_SHADOW | TextDisplay.FLAG_USE_DEFAULT_BACKGROUND
            | TextDisplay.FLAG_ALIGN_LEFT | TextDisplay.FLAG_ALIGN_RIGHT;

    static SnapshotTexts sample(TextDisplay entity, int light) {
        var info = (PortalDisplayData) entity;
        var display = info.csp$readDisplayVisual();
        var visual = ((PortalTextDisplayData) entity).csp$readTextVisual();
        return sampledPose(entity.position(), entity.getYRot(), entity.getXRot(), info.csp$readViewRange(),
                light, display, visual, 1);
    }

    /** Freeze the client-observed pose at capture, not the synced animation's future endpoint. */
    static SnapshotTexts sampleClient(TextDisplay entity, int light, float partial) {
        var info = (PortalDisplayData) entity;
        var display = entity.renderState();
        var visual = entity.textRenderState();
        if (display == null || visual == null) return null; // Vanilla has no submitted visual state yet.
        float progress = observedProgress(entity.tickCount, info.csp$visualInterpolationStart(),
                info.csp$visualInterpolationDuration(), partial);
        var position = entity.tickCount == 0 ? entity.position() : new Vec3(
                Mth.lerp(partial, entity.xOld, entity.getX()), Mth.lerp(partial, entity.yOld, entity.getY()),
                Mth.lerp(partial, entity.zOld, entity.getZ()));
        return sampledPose(position, entity.getYRot(partial), entity.getXRot(partial),
                info.csp$readViewRange(), light, display, visual, progress);
    }

    // Same calculation as Display.calculateInterpolationProgress, without writing Display.lastProgress.
    static float observedProgress(int tick, long start, int duration, float partial) {
        return duration <= 0 ? 1 : Mth.clamp(((float) (tick - start) + partial) / duration, 0, 1);
    }

    static SnapshotTexts sampledPose(Vec3 position, float yaw, float pitch, float range, int light,
                                     Display.RenderState display, TextDisplay.TextRenderState visual,
                                     float progress) {
        int brightness = display.brightnessOverride();
        return create(position, literalVisual(visual.text()), visual.lineWidth(),
                visual.textOpacity().get(progress) & 255, visual.backgroundColor().get(progress), visual.flags(),
                display.billboardConstraints(), yaw, pitch, range,
                brightness != Display.NO_BRIGHTNESS_OVERRIDE ? brightness : light,
                display.transformation().get(progress).getMatrixCopy());
    }

    static String literalVisual(Component component) {
        // Convert once at observation time. The record never stores a component,
        // resolver, style, click/hover action, selector, or input callback.
        return component.getString(PortalTexts.MAX_TEXT);
    }

    static SnapshotTexts read(CompoundTag tag, Vec3 pos) {
        var matrix = tag.getListOrEmpty("matrix");
        if (matrix.size() != 16) return null;
        var values = new float[16];
        for (int i = 0; i < values.length; i++) values[i] = matrix.getFloatOr(i, Float.NaN);
        var id = tag.getStringOr("billboard", "");
        var billboard = Arrays.stream(Display.BillboardConstraints.values())
                .filter(b -> b.getSerializedName().equals(id)).findFirst().orElse(null);
        if (billboard == null) return null;
        return create(pos, tag.getStringOr("label", ""), tag.getIntOr("lineWidth", 200),
                tag.getIntOr("opacity", 255), tag.getIntOr("background", TextDisplay.INITIAL_BACKGROUND),
                (byte) tag.getIntOr("flags", 0), billboard,
                tag.getFloatOr("yaw", 0), tag.getFloatOr("pitch", 0), tag.getFloatOr("range", 1),
                tag.getIntOr("light", LightCoordsUtil.FULL_BRIGHT), new Matrix4f().set(values));
    }

    private static SnapshotTexts create(Vec3 pos, String text, int lineWidth, int opacity, int background, byte flags,
                                         Display.BillboardConstraints billboard, float yaw, float pitch,
                                         float range, int light, Matrix4f transform) {
        if (!Double.isFinite(pos.x) || !Double.isFinite(pos.y) || !Double.isFinite(pos.z)
                || text.isBlank() || text.length() > PortalTexts.MAX_TEXT || !transform.isFinite()
                || !Float.isFinite(yaw) || !Float.isFinite(pitch) || !Float.isFinite(range)
                || range <= 0 || !boundedAffine(transform)) return null;
        if (light != LightCoordsUtil.pack(LightCoordsUtil.block(light), LightCoordsUtil.sky(light)))
            light = LightCoordsUtil.FULL_BRIGHT;
        return new SnapshotTexts(pos, text, Math.clamp(lineWidth, 12, 512), Math.clamp(opacity, 0, 255),
                background, (byte) (flags & STYLE_MASK), billboard, Mth.wrapDegrees(yaw),
                Mth.wrapDegrees(pitch), Math.min(range, 2), light, transform);
    }

    private static boolean boundedAffine(Matrix4f m) {
        // Avoid perspective transforms, huge scales and huge translations in
        // externally supplied caches. Standard billboard transforms are affine.
        if (m.m03() != 0 || m.m13() != 0 || m.m23() != 0 || m.m33() != 1) return false;
        var vals = m.get(new float[16]);
        for (float f : vals) if (Math.abs(f) > 4) return false;
        return true;
    }

    CompoundTag toTag() {
        var tag = new CompoundTag();
        tag.putDouble("x", position.x);
        tag.putDouble("y", position.y);
        tag.putDouble("z", position.z);
        tag.putString("label", text);
        tag.putInt("lineWidth", lineWidth);
        tag.putInt("opacity", opacity);
        tag.putInt("background", background);
        tag.putInt("flags", flags);
        tag.putString("billboard", billboard.getSerializedName());
        tag.putFloat("yaw", yaw);
        tag.putFloat("pitch", pitch);
        tag.putFloat("range", range);
        tag.putInt("light", light);
        var matrix = new ListTag();
        for (float f : transform.get(new float[16])) matrix.add(FloatTag.valueOf(f));
        tag.put("matrix", matrix);
        return tag;
    }

    Display.RenderState renderState() {
        return new Display.RenderState(progress -> new Transformation(transform), billboard, light,
                progress -> 0, progress -> 0, -1);
    }
}
