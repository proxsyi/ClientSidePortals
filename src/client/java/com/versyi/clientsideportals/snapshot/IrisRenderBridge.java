package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.versyi.clientsideportals.compat.ExperimentalIrisMixinGate;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Draw portals after Iris resolves its shader pack into the main color target. */
public final class IrisRenderBridge {
    private static final Api IRIS = Api.find();
    private static final boolean MEASURE = ExperimentalIrisMixinGate.enabled();
    private static CameraRenderState camera;
    private static RenderTarget target;

    private static PreviewSession.ShadowProof permit;
    private static boolean accounted;
    private static long offered, matched, missed, denied, probeNanos;
    private static long motionOffered, motionMatched, motionMissed, motionDenied, motionNanos;
    private static Vec3 previousPosition;
    private static float previousYaw, previousPitch;
    private static boolean moving;
    private static int examples;
    private static MatrixTrace early, levelEntry, irisEntry, irisRestore;
    private static long tracedEntry, tracedRestore, tracedCompose;
    private static final Set<String> traceExamples = new HashSet<>();

    private IrisRenderBridge() {}

    /** No Iris state or render commands are changed by this opt-in measurement. */
    public static void beforeLevelRender(CameraRenderState view) {
        if (!MEASURE) return;
        // A failed frame must not carry an offered permit into the next one.
        if (permit != null && !accounted) recordMiss();
        permit = null;
        accounted = false;
        if (IRIS == null || !IRIS.active() || IRIS.shadows() || view == null || !view.initialized) {
            previousPosition = null;
            early = levelEntry = irisEntry = irisRestore = null;
            return;
        }
        moving = previousPosition != null && (!previousPosition.equals(view.pos)
                || previousYaw != view.yRot || previousPitch != view.xRot);
        previousPosition = view.pos;
        previousYaw = view.yRot;
        previousPitch = view.xRot;
        early = MatrixTrace.read(view);
        levelEntry = irisEntry = irisRestore = null;
    }

    /** After Iris applies real-view bob, but before its light-camera substitution. */
    public static void measureEffectiveCamera(CameraRenderState view) {
        if (!MEASURE || early == null || view == null || !view.initialized || IRIS.shadows()) return;
        levelEntry = MatrixTrace.read(view);
        long start = System.nanoTime();
        permit = PreviewSession.shadowPreflight(view);
        long elapsed = System.nanoTime() - start;
        probeNanos += elapsed;
        if (moving) motionNanos += elapsed;
        if (permit == null) {
            denied++;
            if (moving) motionDenied++;
        } else {
            offered++;
            if (moving) motionOffered++;
        }
    }

    public static void traceShadowMatrix(boolean entry, CameraRenderState state) {
        if (!MEASURE || early == null || state == null || !state.initialized) return;
        MatrixTrace trace = MatrixTrace.read(state);
        if (entry) {
            irisEntry = trace;
            tracedEntry++;
            SodiumShadowIndexCandidate.observeShadowEntry(
                    permit != null && levelEntry != null && levelEntry.exact(trace) ? permit : null);
        } else {
            irisRestore = trace;
            tracedRestore++;
        }
    }

    static long[] traceCounts() { return new long[]{tracedEntry, tracedRestore, tracedCompose}; }

    private static void traceCompose(CameraRenderState state) {
        if (early == null || levelEntry == null || irisEntry == null || irisRestore == null || state == null) return;
        tracedCompose++;
        var compose = MatrixTrace.read(state);
        String changes = "early→level " + early.changes(levelEntry)
                + "; level→entry " + levelEntry.changes(irisEntry)
                + "; entry→restore " + irisEntry.changes(irisRestore)
                + "; restore→compose " + irisRestore.changes(compose);
        if (traceExamples.size() < 20 && traceExamples.add(changes)) {
            LoggerFactory.getLogger("client_side_portals").info("Iris exact matrix trace (moving={}): {}",
                    moving, changes);
        }
    }

    private record MatrixTrace(float[] stateProjection, float[] uploadedProjection, float[] viewRotation,
                               float[] product) {
        static MatrixTrace read(CameraRenderState state) {
            var actual = HostProjection.traceProjection(state.projectionMatrix);
            return new MatrixTrace(state.projectionMatrix.get(new float[16]), actual.get(new float[16]),
                    state.viewRotationMatrix.get(new float[16]), actual.mul(state.viewRotationMatrix).get(new float[16]));
        }

        boolean exact(MatrixTrace next) {
            return next != null && sameBits(stateProjection, next.stateProjection)
                    && sameBits(uploadedProjection, next.uploadedProjection) && sameBits(viewRotation, next.viewRotation)
                    && sameBits(product, next.product);
        }

        private static boolean sameBits(float[] a, float[] b) {
            for (int i = 0; i < a.length; i++)
                if (Float.floatToRawIntBits(a[i]) != Float.floatToRawIntBits(b[i])) return false;
            return true;
        }

        String changes(MatrixTrace next) {
            return "cameraProjection=" + changed(stateProjection, next.stateProjection)
                    + ", uploadedProjection=" + changed(uploadedProjection, next.uploadedProjection)
                    + ", viewRotation=" + changed(viewRotation, next.viewRotation)
                    + ", product=" + changed(product, next.product);
        }

        private static String changed(float[] a, float[] b) {
            var changed = new StringBuilder();
            for (int i = 0; i < a.length; i++) {
                if (Float.floatToRawIntBits(a[i]) != Float.floatToRawIntBits(b[i]))
                    changed.append(Integer.toHexString(i));
            }
            return changed.isEmpty() ? "-" : changed.toString();
        }
    }

    static boolean activeShader() { return IRIS != null && IRIS.active(); }

    static boolean activeShadow() { return IRIS != null && IRIS.shadows(); }

    static boolean realShadow() { return MEASURE && IRIS != null && IRIS.shadows(); }

    static boolean measuring() { return MEASURE; }

    static boolean hasPendingShadowPermit() { return MEASURE && permit != null && !accounted; }

    static void shadowComposition(PreviewSession.ShadowProof after) {
        SodiumShadowIndexCandidate.finishFrame(after);
        if (!hasPendingShadowPermit()) return;
        accounted = true;
        if (permit.equals(after) && levelEntry != null && levelEntry.exact(irisEntry) && levelEntry.exact(irisRestore)) {
            matched++;
            if (moving) motionMatched++;
        } else {
            if (examples++ < 5) LoggerFactory.getLogger("client_side_portals").info(
                    "Iris shadow preflight composition mismatch: {}; level/entry exact={}; level/restore exact={}",
                    permit.describeMismatch(after), levelEntry != null && levelEntry.exact(irisEntry),
                    levelEntry != null && levelEntry.exact(irisRestore));
            recordMiss();
        }
    }

    private static void recordMiss() {
        missed++;
        if (moving) motionMissed++;
    }

    record PreflightCounts(long offered, long matched, long missed, long denied, long probeNanos) {}
    static PreflightCounts preflightCounts() { return new PreflightCounts(offered, matched, missed, denied, probeNanos); }

    static PreflightCounts motionCounts() {
        return new PreflightCounts(motionOffered, motionMatched, motionMissed, motionDenied, motionNanos);
    }

    /** True when Iris owns submission timing, including any shadow-only pass we must skip. */
    static boolean defer(CameraRenderState view, RenderTarget host) {
        if (!MEASURE || !PreviewSession.experimentalIrisNether() || IRIS == null || !IRIS.active()) return false;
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
            if (MEASURE) traceCompose(view);
            if (view != null && host != null && host.getDepthTextureView() != null) PreviewSession.draw(view, host);
        } finally {
            if (MEASURE && permit != null && !accounted) {
                if (examples++ < 5) LoggerFactory.getLogger("client_side_portals").info(
                        "Iris shadow preflight did not reach complete composition; deferred camera={}, target={}",
                        view != null, host != null);
                recordMiss();
            }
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
