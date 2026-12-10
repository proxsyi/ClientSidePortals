package com.versyi.clientsideportals.compat.iris;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.slf4j.LoggerFactory;

/** Draw the already prepared native aperture after the verified host shader pipeline resolves. */
public final class IrisHostResolve {
    private static final IrisCameraProbe PROBE = IrisHostPolicy.resolveEnabled(
            System.getProperty(IrisHostPolicy.END_RESOLVE)) ? IrisCameraProbe.find() : null;
    private static Pending pending;
    private static boolean observed;
    private static long lateNetherFrames;

    private IrisHostResolve() {}

    @FunctionalInterface
    public interface DeferredDraw {
        /** True if the existing complete preview-frame counter advanced. */
        boolean draw(ClientLevel level, CameraRenderState camera, RenderTarget host, boolean end);
    }

    public static boolean defer(ClientLevel level, CameraRenderState camera, RenderTarget host,
                                boolean end, DeferredDraw draw) {
        if (!IrisHostPolicy.routeEnabled(end, !end && Boolean.getBoolean(IrisHostPolicy.NETHER_RESOLVE))) return false;
        var mode = PROBE == null ? IrisCameraProbe.Mode.UNAVAILABLE : PROBE.mode();
        if (mode == IrisCameraProbe.Mode.UNAVAILABLE) return false;
        if (mode == IrisCameraProbe.Mode.CAMERA) pending = new Pending(level, camera, host, end, draw);
        return true; // pinned shadow camera: do not draw into the ordinary world target
    }

    public static void clear() { pending = null; }

    public static long lateNetherFrameCount() { return lateNetherFrames; }

    public static void compose() {
        var frame = pending;
        pending = null;
        if (frame == null || PROBE == null || PROBE.mode() != IrisCameraProbe.Mode.CAMERA) return;
        boolean drew = frame.draw().draw(frame.level(), frame.camera(), frame.host(), frame.end());
        if (!frame.end() && drew) lateNetherFrames++;
        if (!observed && drew) {
            observed = true;
            LoggerFactory.getLogger("client_side_portals").info("Composed {} aperture after pinned Iris resolve",
                    frame.end() ? "End" : "Nether");
        }
    }

    private record Pending(ClientLevel level, CameraRenderState camera, RenderTarget host,
                           boolean end, DeferredDraw draw) {}
}
