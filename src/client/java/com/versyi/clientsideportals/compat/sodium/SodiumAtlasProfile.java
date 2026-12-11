package com.versyi.clientsideportals.compat.sodium;

import net.fabricmc.loader.api.FabricLoader;

/** Loader-only eligibility; safe to resolve before any Minecraft renderer class. */
final class SodiumAtlasProfile {
    private static final String MINECRAFT = "26.3";
    private static final String SODIUM = "0.9.4+mc26.3";

    private SodiumAtlasProfile() {}

    static boolean matches(boolean development, boolean iris, String mc, String sodium) {
        return development && !iris && MINECRAFT.equals(mc) && SODIUM.equals(sodium);
    }

    static boolean current() {
        var loader = FabricLoader.getInstance();
        return matches(loader.isDevelopmentEnvironment(), loader.isModLoaded("iris"),
                version(loader, "minecraft"), version(loader, "sodium"));
    }

    private static String version(FabricLoader loader, String id) {
        return loader.getModContainer(id).map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("");
    }
}
