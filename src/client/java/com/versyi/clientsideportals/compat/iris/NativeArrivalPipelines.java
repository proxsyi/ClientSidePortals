package com.versyi.clientsideportals.compat.iris;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.versyi.clientsideportals.compat.iris.mixin.NativeArrivalPipelineCacheAccess;
import org.slf4j.LoggerFactory;

/** Arrival's detached target owns these shaders, not the currently installed world shader pack. */
public final class NativeArrivalPipelines {
    private static final boolean EXPERIMENT = IrisArrivalMixinGate.arrivalEnabled();
    private static final ThreadLocal<Boolean> scoped = new ThreadLocal<>();
    private static final Scope NOOP = () -> {};
    private static boolean firstNative, firstSky, firstTerrain;

    private NativeArrivalPipelines() {}
    public interface Scope extends AutoCloseable { @Override void close(); }

    public static Scope begin() {
        if (!EXPERIMENT || !activeCameraPack()) return NOOP;
        var previous = scoped.get();
        scoped.set(true);
        return () -> {
            if (previous == null) scoped.remove();
            else scoped.set(previous);
        };
    }

    public static CompiledRenderPipeline compiled(RenderPipeline pipeline) {
        if (!EXPERIMENT || !Boolean.TRUE.equals(scoped.get())
                || !pipeline.getLocation().getNamespace().equals("client_side_portals"))
            return RenderSystem.getCompiledPipeline(pipeline);
        RenderSystem.assertOnRenderThread();
        var current = NativeArrivalPipelineCacheAccess.csp$currentPipelineCache();
        var compiled = current == null ? null : current.get(pipeline);
        if (compiled == null) {
            var fallback = NativeArrivalPipelineCacheAccess.csp$fallbackPipelineCache();
            compiled = fallback == null ? null : fallback.get(pipeline);
        }
        // Missing resources must leave the existing fallback path in charge.
        if (compiled == null) return RenderSystem.getCompiledPipeline(pipeline);
        var path = pipeline.getLocation().getPath();
        boolean sky = path.endsWith("snapshot_sky");
        boolean terrain = path.endsWith("snapshot_solid");
        if (!firstNative || sky && !firstSky || terrain && !firstTerrain)
            LoggerFactory.getLogger("client_side_portals").info("Detached arrival used native shader cache for {}", pipeline.getLocation());
        firstNative = true;
        firstSky |= sky;
        firstTerrain |= terrain;
        return compiled;
    }



    private static final IrisCameraProbe PROBE = EXPERIMENT ? IrisCameraProbe.find() : null;

    private static boolean activeCameraPack() {
        return PROBE != null && PROBE.mode() == IrisCameraProbe.Mode.CAMERA;
    }

    public static boolean testedSkyAndTerrain() { return firstSky && firstTerrain; }
}
