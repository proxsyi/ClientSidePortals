package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.versyi.clientsideportals.compat.IrisArrivalMixinGate;
import com.versyi.clientsideportals.mixin.NativeArrivalPipelineCacheAccess;
import org.slf4j.LoggerFactory;

/** Arrival's detached target owns these shaders, not the currently installed world shader pack. */
final class NativeArrivalPipelines {
    private static final boolean EXPERIMENT = IrisArrivalMixinGate.arrivalEnabled();
    private static final ThreadLocal<Boolean> scoped = new ThreadLocal<>();
    private static final Scope NOOP = () -> {};
    private static boolean firstNative, firstSky, firstTerrain;

    private NativeArrivalPipelines() {}
    interface Scope extends AutoCloseable { @Override void close(); }

    static Scope begin() {
        if (!EXPERIMENT || !activeCameraPack()) return NOOP;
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


    private static boolean activeCameraPack() {
        return PROBE != null && PROBE.activeCameraPack();
    }

    private static final IrisProbe PROBE = EXPERIMENT ? IrisProbe.find() : null;

    private record IrisProbe(Object api, java.lang.reflect.Method active, java.lang.reflect.Method shadow) {
        static IrisProbe find() {
            try {
                var type = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                return new IrisProbe(type.getMethod("getInstance").invoke(null),
                        type.getMethod("isShaderPackInUse"), type.getMethod("isRenderingShadowPass"));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return null;
            }
        }

        boolean activeCameraPack() {
            try {
                return Boolean.TRUE.equals(active.invoke(api)) && Boolean.FALSE.equals(shadow.invoke(api));
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return false;
            }
        }
    }

    static boolean testedSkyAndTerrain() { return firstSky && firstTerrain; }
}
