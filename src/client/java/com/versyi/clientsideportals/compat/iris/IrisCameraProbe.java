package com.versyi.clientsideportals.compat.iris;

/** This adapter resolves Iris's existing host camera state only. */
final class IrisCameraProbe {
    enum Mode { UNAVAILABLE, CAMERA, SHADOW }

    private final Object api;
    private final java.lang.reflect.Method active;
    private final java.lang.reflect.Method shadow;

    private IrisCameraProbe(Object api, java.lang.reflect.Method active, java.lang.reflect.Method shadow) {
        this.api = api;
        this.active = active;
        this.shadow = shadow;
    }

    static IrisCameraProbe find() {
        if (!IrisHostPolicy.pinnedDevelopment()) return null;
        try {
            return fromApiClass(Class.forName("net.irisshaders.iris.api.v0.IrisApi"));
        } catch (ClassNotFoundException | LinkageError ignored) {
            return null;
        }
    }

    static IrisCameraProbe fromApiClass(Class<?> type) {
        try {
            var api = type.getMethod("getInstance").invoke(null);
            if (api == null || !type.isInstance(api)) return null;
            return new IrisCameraProbe(api, type.getMethod("isShaderPackInUse"), type.getMethod("isRenderingShadowPass"));
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    Mode mode() {
        try {
            if (!Boolean.TRUE.equals(active.invoke(api))) return Mode.UNAVAILABLE;
            var value = shadow.invoke(api);
            return Boolean.FALSE.equals(value) ? Mode.CAMERA
                    : Boolean.TRUE.equals(value) ? Mode.SHADOW : Mode.UNAVAILABLE;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return Mode.UNAVAILABLE;
        }
    }
}
