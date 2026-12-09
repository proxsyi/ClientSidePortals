package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;

/** Non-authoritative lighting and sky inputs sampled in the destination, never the host camera. */
record SnapshotAtmosphere(Skybox skybox, Vector3fc skyColor, Vector3fc fogColor, float fogStart, float fogEnd,
                          SnapshotCelestials celestials) {
    static final SnapshotAtmosphere NEUTRAL = new SnapshotAtmosphere(Skybox.NONE, rgb(0x1a0a33), rgb(0x1a0a33), 4096, 4097);

    SnapshotAtmosphere(Skybox box, Vector3fc sky, Vector3fc fog, float start, float end) {
        this(box, sky, fog, start, end, null);
    }

    SnapshotAtmosphere {
        skyColor = new Vector3f(skyColor);
        fogColor = new Vector3f(fogColor);
    }

    static SnapshotAtmosphere capture(ClientLevel level, Vec3 position) {
        // The vanilla camera blends nearby biomes for atmospheric values. A direct
        // attribute lookup picks only one biome, which makes the portal haze differ
        // especially at Nether biome boundaries.
        var probe = new EnvironmentAttributeProbe();
        probe.tick(level, position);
        var fog = probe.getValue(EnvironmentAttributes.FOG_COLOR, 1);
        var sky = probe.getValue(EnvironmentAttributes.SKY_COLOR, 1);
        float start = probe.getValue(EnvironmentAttributes.FOG_START_DISTANCE, 1);
        float end = probe.getValue(EnvironmentAttributes.FOG_END_DISTANCE, 1);
        var box = level.dimensionType().skybox();
        var celestial = box == Skybox.OVERWORLD ? new SnapshotCelestials(
                probe.getValue(EnvironmentAttributes.SUN_ANGLE, 1),
                probe.getValue(EnvironmentAttributes.MOON_ANGLE, 1),
                probe.getValue(EnvironmentAttributes.STAR_ANGLE, 1),
                probe.getValue(EnvironmentAttributes.MOON_PHASE, 1), 1 - level.getRainLevel(1),
                probe.getValue(EnvironmentAttributes.STAR_BRIGHTNESS, 1),
                probe.getValue(EnvironmentAttributes.SUNRISE_SUNSET_COLOR, 1)) : null;
        return new SnapshotAtmosphere(box, sky, fog,
                distance(start, 4096), distance(end, 4097), celestial);
    }

    static SnapshotAtmosphere legacy(String dimension) {
        return switch (dimension) {
            case "minecraft:overworld" -> new SnapshotAtmosphere(Skybox.OVERWORLD, rgb(0x78a7ff), rgb(0xc0d8ff), 4096, 4097);
            case "minecraft:the_nether" -> new SnapshotAtmosphere(Skybox.NONE, rgb(0x330808), rgb(0x330808), 10, 96);
            case "minecraft:the_end" -> new SnapshotAtmosphere(Skybox.END, rgb(0), rgb(0x181318),
                    EnvironmentAttributes.FOG_START_DISTANCE.defaultValue(), EnvironmentAttributes.FOG_END_DISTANCE.defaultValue());
            default -> NEUTRAL;
        };
    }

    Vector4f clearColor() {
        var background = skybox == Skybox.OVERWORLD ? skyColor : fogColor;
        return new Vector4f(background.x(), background.y(), background.z(), 1);
    }

    CompoundTag toTag() {
        var tag = new CompoundTag();
        tag.putString("skybox", skybox.getSerializedName());
        putColor(tag, "sky", skyColor);
        putColor(tag, "fog", fogColor);
        tag.putFloat("fogStart", fogStart);
        tag.putFloat("fogEnd", fogEnd);
        if (celestials != null) tag.put("celestials", celestials.toTag());
        return tag;
    }

    static SnapshotAtmosphere read(CompoundTag tag, String dimension) {
        SnapshotAtmosphere fallback = legacy(dimension);
        if (tag.isEmpty()) return fallback;
        String id = tag.getStringOr("skybox", "");
        Skybox box = fallback.skybox;
        for (Skybox value : Skybox.values()) if (value.getSerializedName().equals(id)) box = value;
        return new SnapshotAtmosphere(box, readColor(tag, "sky", fallback.skyColor),
                readColor(tag, "fog", fallback.fogColor),
                distance(tag.getFloatOr("fogStart", fallback.fogStart), fallback.fogStart),
                distance(tag.getFloatOr("fogEnd", fallback.fogEnd), fallback.fogEnd),
                box == Skybox.OVERWORLD ? SnapshotCelestials.read(tag.getCompoundOrEmpty("celestials")) : null);
    }

    private static float distance(float f, float fallback) {
        return Float.isFinite(f) ? Math.clamp(f, -4096, 8192) : fallback;
    }

    private static Vector3fc rgb(int rgb) {
        return new Vector3f((rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f);
    }

    private static void putColor(CompoundTag tag, String name, Vector3fc color) {
        tag.putFloat(name + "R", color.x());
        tag.putFloat(name + "G", color.y());
        tag.putFloat(name + "B", color.z());
    }

    private static Vector3fc readColor(CompoundTag tag, String name, Vector3fc fallback) {
        return new Vector3f(channel(tag, name + "R", fallback.x()), channel(tag, name + "G", fallback.y()),
                channel(tag, name + "B", fallback.z()));
    }

    private static float channel(CompoundTag tag, String key, float fallback) {
        float value = tag.getFloatOr(key, fallback);
        return Float.isFinite(value) ? Math.clamp(value, 0, 1) : fallback;
    }
}
