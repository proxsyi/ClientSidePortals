package com.versyi.clientsideportals.compat.iris;

public final class IrisOptionalAdapterCheck {
    private IrisOptionalAdapterCheck() {}

    public static void verify() {
        require(IrisHostPolicy.resolveEnabled(null) && IrisHostPolicy.resolveEnabled("true")
                && IrisHostPolicy.resolveEnabled("TRUE"), "End/host resolve is on by default for the pinned pair");
        require(!IrisHostPolicy.resolveEnabled("false") && !IrisHostPolicy.resolveEnabled("unknown"),
                "explicit opt-out or invalid master value disables the host resolve for both routes");
        require(IrisHostPolicy.routeEnabled(true, false) && IrisHostPolicy.routeEnabled(false, true)
                && !IrisHostPolicy.routeEnabled(false, false), "Nether needs its independent explicit opt-in");
        require(IrisHostPolicy.supportedVersions("1.11.7+mc26.3", "0.9.2+mc26.3")
                && !IrisHostPolicy.supportedVersions("1.11.7+mc26.3", "0.9.4+mc26.3")
                && !IrisHostPolicy.supportedVersions("1.11.8+mc26.3", "0.9.2+mc26.3")
                && !IrisHostPolicy.supportedVersions(null, "0.9.2+mc26.3")
                && !IrisHostPolicy.supportedVersions("1.11.7+mc26.3", null),
                "absent and unknown renderer pairs never enable pinned hooks");

        var camera = IrisCameraProbe.fromApiClass(Api.class);
        require(camera != null && camera.mode() == IrisCameraProbe.Mode.CAMERA, "active camera pack is recognized");
        Api.instance.shadow = Boolean.TRUE;
        require(camera.mode() == IrisCameraProbe.Mode.SHADOW, "shadow must not draw the normal host aperture");
        Api.instance.shadow = null;
        require(camera.mode() == IrisCameraProbe.Mode.UNAVAILABLE, "unrecognized shadow state falls back");
        Api.instance.shadow = Boolean.FALSE;
        Api.instance.active = false;
        require(camera.mode() == IrisCameraProbe.Mode.UNAVAILABLE, "shader-off falls back");
        Api.instance.fail = true;
        require(camera.mode() == IrisCameraProbe.Mode.UNAVAILABLE, "reflective invocation failure falls back");
        require(IrisCameraProbe.fromApiClass(Object.class) == null
                && IrisCameraProbe.fromApiClass(PartialAbi.class) == null,
                "missing reflected signatures preserve the ordinary path");

        // This JVM is not started by Fabric and has neither Iris nor Sodium.
        String prior = System.getProperty(IrisHostPolicy.NETHER_RESOLVE);
        String priorArrival = System.getProperty(IrisHostPolicy.NATIVE_ARRIVAL);
        try {
            System.setProperty(IrisHostPolicy.NETHER_RESOLVE, "true");
            System.setProperty(IrisHostPolicy.NATIVE_ARRIVAL, "true");
            require(!IrisArrivalMixinGate.arrivalEnabled(), "raw experiment remains off without Iris");
            IrisHostResolve.DeferredDraw unexpected = (level, cameraState, target, end) -> {
                throw new AssertionError("an absent shader pack must not defer a draw");
            };
            require(!IrisHostResolve.defer(null, null, null, true, unexpected)
                    && !IrisHostResolve.defer(null, null, null, false, unexpected),
                    "both routes fall back without opening a renderer or touching the host");
            IrisHostResolve.compose();
            IrisHostResolve.clear();
        } finally {
            restore(IrisHostPolicy.NETHER_RESOLVE, prior);
            restore(IrisHostPolicy.NATIVE_ARRIVAL, priorArrival);
        }
    }

    private static void restore(String name, String previous) {
        if (previous == null) System.clearProperty(name);
        else System.setProperty(name, previous);
    }

    public static final class Api {
        private static final Api instance = new Api();
        private boolean active = true;
        private Boolean shadow = Boolean.FALSE;
        private boolean fail;

        public static Api getInstance() { return instance; }
        public boolean isShaderPackInUse() {
            if (fail) throw new IllegalStateException("test binding lost while reloading");
            return active;
        }
        public Boolean isRenderingShadowPass() { return shadow; }
    }

    public static final class PartialAbi {
        public static PartialAbi getInstance() { return new PartialAbi(); }
        public boolean isShaderPackInUse() { return true; }
    }

    private static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
