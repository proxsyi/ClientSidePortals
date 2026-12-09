package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;

/** Draw portals after Iris resolves its shader pack into the main color target. */
public final class IrisRenderBridge {
    private static final Api IRIS = Api.find();
    private static CameraRenderState camera;
    private static RenderTarget target;

    private IrisRenderBridge() {}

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
        if (view != null && host != null && host.getDepthTextureView() != null) PreviewSession.draw(view, host);
    }

    private record Api(Object receiver, Method shaderPackInUse, Method renderingShadows) {
        static Api find() {
            if (!FabricLoader.getInstance().isDevelopmentEnvironment()
                    || !FabricLoader.getInstance().isModLoaded("iris")) return null;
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
