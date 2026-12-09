package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;

/** Draw portals after Iris resolves its shader pack into the main color target. */
public final class IrisRenderBridge {
    private static final Api IRIS = Api.find();
    private static final boolean MEASURE = FabricLoader.getInstance().isDevelopmentEnvironment()
            && Boolean.getBoolean("clientSidePortals.measureIrisShadowPreflight");
    private static CameraRenderState camera;
    private static RenderTarget target;

    private static PreviewSession.ShadowProof permit;
    private static boolean accounted;
    private static long offered, matched, missed, denied, probeNanos;

    private IrisRenderBridge() {}

    /** No Iris state or render commands are changed by this opt-in measurement. */
    public static void beforeLevelRender(CameraRenderState view) {
        if (!MEASURE) return;
        // A failed frame must not carry an offered permit into the next one.
        if (permit != null && !accounted) missed++;
        permit = null;
        accounted = false;
        if (IRIS == null || !IRIS.active() || IRIS.shadows()) return;
        long start = System.nanoTime();
        permit = PreviewSession.shadowPreflight(view);
        probeNanos += System.nanoTime() - start;
        if (permit == null) denied++;
        else offered++;
    }

    static boolean measuring() { return MEASURE; }

    static boolean hasPendingShadowPermit() { return MEASURE && permit != null && !accounted; }

    static void shadowComposition(PreviewSession.ShadowProof after) {
        if (!hasPendingShadowPermit()) return;
        accounted = true;
        if (permit.equals(after)) matched++;
        else missed++;
    }

    record PreflightCounts(long offered, long matched, long missed, long denied, long probeNanos) {}
    static PreflightCounts preflightCounts() { return new PreflightCounts(offered, matched, missed, denied, probeNanos); }

    /** True when Iris owns submission timing, including any shadow-only pass we must skip. */
    static boolean defer(CameraRenderState view, RenderTarget host) {
        if (IRIS == null || !IRIS.active()) return false;
        if (!IRIS.shadows()) {
            camera = view;
            target = host;
        }
        return true;
    }

    /** Iris resolved the host scene, but Minecraft has not yet cleared depth for the 3D HUD. */
    public static void afterLevelRender() {
        var view = camera;
        var host = target;
        camera = null;
        target = null;
        try {
            if (view != null && host != null && host.getDepthTextureView() != null) PreviewSession.draw(view, host);
        } finally {
            if (MEASURE && permit != null && !accounted) missed++;
            permit = null;
            accounted = false;
        }
    }

    private record Api(Object receiver, Method shaderPackInUse, Method renderingShadows) {
        static Api find() {
            if (!FabricLoader.getInstance().isModLoaded("iris")) return null;
            try {
                Class<?> type = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                return new Api(type.getMethod("getInstance").invoke(null), type.getMethod("isShaderPackInUse"),
                        type.getMethod("isRenderingShadowPass"));
            } catch (ReflectiveOperationException | LinkageError exception) {
                LoggerFactory.getLogger("client_side_portals").warn("Iris API v0 is unavailable", exception);
                return null;
            }
        }

        boolean active() {
            return flag(shaderPackInUse);
        }

        boolean shadows() {
            return flag(renderingShadows);
        }

        private boolean flag(Method method) {
            try {
                return Boolean.TRUE.equals(method.invoke(receiver));
            } catch (ReflectiveOperationException | LinkageError exception) {
                return false;
            }
        }
    }
}
