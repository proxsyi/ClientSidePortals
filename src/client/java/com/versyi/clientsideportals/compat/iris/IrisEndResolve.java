package com.versyi.clientsideportals.compat.iris;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.slf4j.LoggerFactory;

/** Draw native horizontal portals after the host resolves, only on the verified renderer ABI. */
public final class IrisEndResolve {
    private static final IrisCameraProbe PROBE =
            Boolean.parseBoolean(System.getProperty("clientSidePortals.probeIrisEndPostResolve", "true"))
                    ? IrisCameraProbe.find() : null;
    private static Pending pending;
    private static boolean observed;

    private IrisEndResolve() {}

    @FunctionalInterface
    public interface Drawer {
        boolean draw(ClientLevel level, CameraRenderState camera, RenderTarget host);
    }

    public static boolean defer(ClientLevel level, CameraRenderState camera, RenderTarget host, Drawer draw) {
        var mode = PROBE == null ? IrisCameraProbe.Mode.UNAVAILABLE : PROBE.mode();
        if (mode == IrisCameraProbe.Mode.UNAVAILABLE) return false;
        if (mode == IrisCameraProbe.Mode.CAMERA) pending = new Pending(level, camera, host, draw);
        return true; // pinned shadow camera: do not draw into the ordinary world target
    }

    public static void clear() { pending = null; }

    public static void compose() {
        var frame = pending;
        pending = null;
        if (frame == null || PROBE == null || PROBE.mode() != IrisCameraProbe.Mode.CAMERA) return;
        boolean drew = frame.draw().draw(frame.level(), frame.camera(), frame.host());
        if (!observed && drew) {
            observed = true;
            LoggerFactory.getLogger("client_side_portals").info("Composed End aperture after pinned Iris resolve");
        }
    }

    private record Pending(ClientLevel level, CameraRenderState camera, RenderTarget host, Drawer draw) {}
}
