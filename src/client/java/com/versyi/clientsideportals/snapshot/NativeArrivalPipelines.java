package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.versyi.clientsideportals.compat.ExperimentalIrisMixinGate;
import com.versyi.clientsideportals.mixin.NativeArrivalPipelineCacheAccess;
import org.slf4j.LoggerFactory;

/** Arrival's detached target owns these shaders, not the currently installed world shader pack. */
final class NativeArrivalPipelines {
    private static final boolean EXPERIMENT = ExperimentalIrisMixinGate.arrivalEnabled();
    private static final ThreadLocal<Boolean> scoped = new ThreadLocal<>();
    private static final Scope NOOP = () -> {};
    private static boolean firstNative, firstSky, firstTerrain;

    private NativeArrivalPipelines() {}
    interface Scope extends AutoCloseable { @Override void close(); }

    static Scope begin() {
        if (!EXPERIMENT || !IrisRenderBridge.activeShader() || IrisRenderBridge.activeShadow()) return NOOP;
        var previous = scoped.get();
        scoped.set(true);
        return () -> {
            if (previous == null) scoped.remove();
            else scoped.set(previous);
        };
    }

    static CompiledRenderPipeline compiled(RenderPipeline pipeline) {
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

    static boolean testedSkyAndTerrain() { return firstSky && firstTerrain; }
}
