package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.slf4j.LoggerFactory;

/** Draw native horizontal portals after the host resolves, only on the verified renderer ABI. */
public final class IrisEndResolve {
    private static final Probe PROBE = Probe.find();
    private static Pending pending;
    private static boolean observed;

    private IrisEndResolve() {}

    static boolean defer(ClientLevel level, CameraRenderState camera, RenderTarget host) {
        int mode = PROBE == null ? 0 : PROBE.mode();
        if (mode == 0) return false; // unknown / inactive: leave current submission timing in place
        if (mode == 1) pending = new Pending(level, camera, host);
        return true; // pinned shadow camera: do not draw into the ordinary world target
    }

    public static void clear() { pending = null; }

    public static void compose() {
        var frame = pending;
        pending = null;
        if (frame == null || PROBE == null || PROBE.mode() != 1) return;
        long before = PreviewSession.endFrameCount();
        PreviewSession.drawDeferredEnd(frame.level(), frame.camera(), frame.host());
        if (!observed && PreviewSession.endFrameCount() > before) {
            observed = true;
            LoggerFactory.getLogger("client_side_portals").info("Composed End aperture after pinned Iris resolve");
        }
    }

    private record Pending(ClientLevel level, CameraRenderState camera, RenderTarget host) {}

    private record Probe(Object api, java.lang.reflect.Method active, java.lang.reflect.Method shadow) {
        private static boolean pinned(FabricLoader loader, String id, String version) {
            return loader.getModContainer(id).filter(c -> c.getMetadata().getVersion().getFriendlyString().equals(version)).isPresent();
        }

        static Probe find() {
            if (!Boolean.parseBoolean(System.getProperty("clientSidePortals.probeIrisEndPostResolve", "true")))
                return null;
            var loader = FabricLoader.getInstance();
            if (!loader.isDevelopmentEnvironment() || !pinned(loader, "iris", "1.11.7+mc26.3")
                    || !pinned(loader, "sodium", "0.9.2+mc26.3")) return null;
            try {
                var api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                return new Probe(api.getMethod("getInstance").invoke(null), api.getMethod("isShaderPackInUse"),
                        api.getMethod("isRenderingShadowPass"));
            } catch (ReflectiveOperationException | LinkageError ignored) {
                return null;
            }
        }

        int mode() {
            try {
                if (!Boolean.TRUE.equals(active.invoke(api))) return 0;
                var value = shadow.invoke(api);
                return Boolean.FALSE.equals(value) ? 1 : Boolean.TRUE.equals(value) ? 2 : 0;
            } catch (ReflectiveOperationException | LinkageError ignored) {
                return 0;
            }
        }
    }
}
