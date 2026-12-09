package com.versyi.clientsideportals.snapshot;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.MoonPhase;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/** Minecraft's own celestial attributes, copied with the destination sky and light sample. */
record SnapshotCelestials(float sunDegrees, float moonDegrees, float starDegrees, MoonPhase moonPhase,
                          float rainBrightness, float starBrightness, Vector4fc sunriseColor) {
    SnapshotCelestials {
        sunriseColor = new Vector4f(sunriseColor);
    }

    CompoundTag toTag() {
        var tag = new CompoundTag();
        tag.putFloat("sunAngle", sunDegrees);
        tag.putFloat("moonAngle", moonDegrees);
        tag.putFloat("starAngle", starDegrees);
        tag.putString("moonPhase", moonPhase.getSerializedName());
        tag.putFloat("rainBrightness", rainBrightness);
        tag.putFloat("starBrightness", starBrightness);
        tag.putFloat("dawnRed", sunriseColor.x());
        tag.putFloat("dawnGreen", sunriseColor.y());
        tag.putFloat("dawnBlue", sunriseColor.z());
        tag.putFloat("dawnAlpha", sunriseColor.w());
        return tag;
    }

    // Older snapshots contain no native celestial sample. Leave their background alone rather
    // than inventing a daytime sun or inheriting the active (usually Nether) dimension's sky.
    static SnapshotCelestials read(CompoundTag tag) {
        if (tag.isEmpty()) return null;
        String phaseId = tag.getStringOr("moonPhase", "");
        for (var phase : MoonPhase.values()) {
            if (!phase.getSerializedName().equals(phaseId)) continue;
            float sun = tag.getFloatOr("sunAngle", Float.NaN);
            float moon = tag.getFloatOr("moonAngle", Float.NaN);
            float stars = tag.getFloatOr("starAngle", Float.NaN);
            if (!Float.isFinite(sun) || !Float.isFinite(moon) || !Float.isFinite(stars)) return null;
            return new SnapshotCelestials(sun, moon, stars, phase,
                    channel(tag, "rainBrightness", 1), channel(tag, "starBrightness", 0),
                    new Vector4f(channel(tag, "dawnRed", 0), channel(tag, "dawnGreen", 0),
                            channel(tag, "dawnBlue", 0), channel(tag, "dawnAlpha", 0)));
        }
        return null;
    }

    private static float channel(CompoundTag tag, String key, float fallback) {
        float value = tag.getFloatOr(key, fallback);
        return Float.isFinite(value) ? Math.clamp(value, 0, 1) : fallback;
    }
}
