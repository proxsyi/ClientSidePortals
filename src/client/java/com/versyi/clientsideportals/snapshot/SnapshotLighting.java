package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.ARGB;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/** Small destination-wide lightmap inputs; block and sky levels still come from reconstructed terrain. */
record SnapshotLighting(float skyFactor, Vector3fc blockTint, Vector3fc skyColor, Vector3fc ambientColor) {
    SnapshotLighting {
        blockTint = new Vector3f(blockTint);
        skyColor = new Vector3f(skyColor);
        ambientColor = new Vector3f(ambientColor);
    }

    static SnapshotLighting capture(ClientLevel level, Vec3 position) {
        var probe = new EnvironmentAttributeProbe();
        probe.tick(level, position);
        return new SnapshotLighting(probe.getValue(EnvironmentAttributes.SKY_LIGHT_FACTOR, 1),
                probe.getValue(EnvironmentAttributes.BLOCK_LIGHT_TINT, 1),
                probe.getValue(EnvironmentAttributes.SKY_LIGHT_COLOR, 1),
                probe.getValue(EnvironmentAttributes.AMBIENT_LIGHT_COLOR, 1));
    }

    static SnapshotLighting read(CompoundTag tag, String dimension) {
        return read(tag, dimension, SnapshotAtmosphere.legacy(dimension).skybox() == Skybox.OVERWORLD);
    }

    static SnapshotLighting read(CompoundTag tag, String dimension, boolean skyLight) {
        var nether = dimension.equals("minecraft:the_nether");
        var end = dimension.equals("minecraft:the_end");
        var overworld = dimension.equals("minecraft:overworld");
        // Legacy Overworld snapshots use a fixed daylight fallback, never the source dimension.
        // Old Nether and End snapshots can use their built-in 26.3 light attributes.
        // For other dimensions, use the saved skybox as a conservative default.
        // Missing metadata must never select the current world's lightmap.
        var block = EnvironmentAttributes.BLOCK_LIGHT_TINT.defaultValue();
        var sky = nether ? ARGB.vector3fFromRGB24(0x7a7aff)
                : end ? ARGB.vector3fFromRGB24(0xac60cd) : EnvironmentAttributes.SKY_LIGHT_COLOR.defaultValue();
        var ambient = nether ? ARGB.vector3fFromRGB24(0x302821)
                : end ? ARGB.vector3fFromRGB24(0x3f473f)
                : overworld ? ARGB.vector3fFromRGB24(0x0a0a0a) : EnvironmentAttributes.AMBIENT_LIGHT_COLOR.defaultValue();
        return new SnapshotLighting(bounded(tag, "skyFactor", skyLight ? 1 : 0, 4),
                readColor(tag, "blockTint", block), readColor(tag, "skyColor", sky),
                readColor(tag, "ambient", ambient));
    }

    CompoundTag toTag() {
        var tag = new CompoundTag();
        tag.putFloat("skyFactor", skyFactor);
        putColor(tag, "blockTint", blockTint);
        putColor(tag, "skyColor", skyColor);
        putColor(tag, "ambient", ambientColor);
        return tag;
    }

    LightmapRenderState renderState(float gamma, float blockFactor) {
        var state = new LightmapRenderState();
        state.needsUpdate = true;
        // This pulse is client-local renderer state, not a source biome, clock,
        // weather attribute, or sky. Keep it continuous across dimensions.
        state.blockFactor = blockFactor;
        state.skyFactor = skyFactor;
        state.blockLightTint = blockTint;
        state.skyLightColor = skyColor;
        state.ambientColor = ambientColor;
        state.brightness = gamma;
        return state;
    }

    private static void putColor(CompoundTag tag, String key, Vector3fc value) {
        var color = new CompoundTag();
        color.putFloat("r", value.x());
        color.putFloat("g", value.y());
        color.putFloat("b", value.z());
        tag.put(key, color);
    }

    private static Vector3fc readColor(CompoundTag tag, String key, Vector3fc fallback) {
        var color = tag.getCompoundOrEmpty(key);
        return new Vector3f(bounded(color, "r", fallback.x(), 1), bounded(color, "g", fallback.y(), 1),
                bounded(color, "b", fallback.z(), 1));
    }

    private static float bounded(CompoundTag tag, String key, float fallback, float max) {
        float value = tag.getFloatOr(key, fallback);
        return Float.isFinite(value) && value >= 0 && value <= max ? value : fallback;
    }
}
