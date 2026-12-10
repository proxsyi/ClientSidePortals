package com.versyi.clientsideportals.transition;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.world.level.MoonPhase;
import net.minecraft.world.level.dimension.DimensionType.Skybox;
import net.minecraft.world.level.material.FogType;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/** Borrow only the committed live destination's own sky extraction, within one render call. */
public record ArrivalSkyFrame(Vector3fc sky, Vector4fc fog, float environmentalStart, float environmentalEnd,
                              float renderStart, float renderEnd, float skyEnd, float cloudEnd,
                              float sun, float moon, float stars, MoonPhase moonPhase,
                              float rainBrightness, float starBrightness, Vector4fc sunrise) {
    private static final boolean EXPERIMENT = FabricLoader.getInstance().isDevelopmentEnvironment()
            && Boolean.getBoolean("clientSidePortals.testNativeArrivalSky")
            && !FabricLoader.getInstance().isModLoaded("iris");

    static ArrivalSkyFrame matching(Minecraft client, CameraRenderState camera, SkyRenderState state) {
        var fog = camera.fogData;
        if (!EXPERIMENT || state.skybox != Skybox.OVERWORLD || state.shouldRenderDarkDisc
                || fog == null || fog.color == null || !fog.color.isFinite()
                || !Float.isFinite(fog.skyEnd) || fog.skyEnd <= 0 || state.skyColor == null
                || state.sunriseAndSunsetColor == null || state.moonPhase == null
                || camera.fogType != FogType.NONE && camera.fogType != FogType.ATMOSPHERIC
                || client.levelRenderer.skyRenderer() == null
                || client.gui.hud.getBossOverlay().shouldCreateWorldFog()) return null;
        return new ArrivalSkyFrame(new Vector3f(state.skyColor), new Vector4f(fog.color),
                fog.environmentalStart, fog.environmentalEnd, fog.renderDistanceStart, fog.renderDistanceEnd,
                fog.skyEnd, fog.cloudEnd, state.sunAngle, state.moonAngle, state.starAngle, state.moonPhase,
                state.rainBrightness, state.starBrightness, new Vector4f(state.sunriseAndSunsetColor));
    }
}
