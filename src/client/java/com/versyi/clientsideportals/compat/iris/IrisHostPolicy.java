package com.versyi.clientsideportals.compat.iris;

import net.fabricmc.loader.api.FabricLoader;

final class IrisHostPolicy {
    static final String END_RESOLVE = "clientSidePortals.probeIrisEndPostResolve";
    static final String NETHER_RESOLVE = "clientSidePortals.probeIrisNetherPostResolve";
    static final String NATIVE_ARRIVAL = "clientSidePortals.probeIrisArrivalRawPipeline";

    private IrisHostPolicy() {}

    static boolean resolveEnabled(String endMaster) {
        return endMaster == null || Boolean.parseBoolean(endMaster);
    }

    static boolean routeEnabled(boolean end, boolean netherOptIn) {
        return end || netherOptIn;
    }

    static boolean supportedVersions(String iris, String sodium) {
        return "1.11.7+mc26.3".equals(iris) && "0.9.2+mc26.3".equals(sodium);
    }

    static boolean pinnedDevelopment() {
        var loader = FabricLoader.getInstance();
        // Check presence before asking about the launch environment. The
        // no-Iris headless fixture deliberately has no initialized launcher.
        return supportedVersions(version(loader, "iris"), version(loader, "sodium"))
                && loader.isDevelopmentEnvironment();
    }

    private static String version(FabricLoader loader, String id) {
        return loader.getModContainer(id).map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse(null);
    }
}
