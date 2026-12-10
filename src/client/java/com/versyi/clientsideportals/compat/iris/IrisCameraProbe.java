package com.versyi.clientsideportals.compat.iris;

import net.fabricmc.loader.api.FabricLoader;

/** Optional runtime boundary for the verified host-camera ABI. */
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
        if (!pinned()) return null;
        try {
            var type = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            return new IrisCameraProbe(type.getMethod("getInstance").invoke(null),
                    type.getMethod("isShaderPackInUse"), type.getMethod("isRenderingShadowPass"));
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    Mode mode() {
        try {
            if (!Boolean.TRUE.equals(active.invoke(api))) return Mode.UNAVAILABLE;
            Object shadowState = shadow.invoke(api);
            return Boolean.FALSE.equals(shadowState) ? Mode.CAMERA
                    : Boolean.TRUE.equals(shadowState) ? Mode.SHADOW : Mode.UNAVAILABLE;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return Mode.UNAVAILABLE;
        }
    }

    static boolean pinned() {
        var loader = FabricLoader.getInstance();
        return pinned(loader, "iris", "1.11.7+mc26.3")
                && pinned(loader, "sodium", "0.9.2+mc26.3")
                && loader.isDevelopmentEnvironment();
    }

    private static boolean pinned(FabricLoader loader, String id, String version) {
        return loader.getModContainer(id).filter(c -> c.getMetadata().getVersion().getFriendlyString().equals(version))
                .isPresent();
    }
}
