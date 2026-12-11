package com.versyi.clientsideportals.compat.sodium;

import com.versyi.clientsideportals.compat.beta.PackagedBetaConfig;
import com.versyi.clientsideportals.compat.beta.PackagedBetaPolicy;
import net.fabricmc.api.EnvType;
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

    // Observer installation and consumption are deliberately separate. actual() remains dev-only.
    static boolean passiveObserver() {
        return ObserverStartup.ELIGIBLE;
    }

    private static final class ObserverStartup {
        static final boolean ELIGIBLE = eligible(FabricLoader.getInstance());

        private static boolean eligible(FabricLoader loader) {
            if (loader.getEnvironmentType() != EnvType.CLIENT) return false;
            if (loader.isDevelopmentEnvironment()) return current();
            var host = new PackagedBetaPolicy.PackagedHost(true, false, loader.isModLoaded("iris"),
                    version(loader, "minecraft"), version(loader, "fabricloader"),
                    version(loader, "fabric-api"), version(loader, "sodium"));
            try {
                return PackagedBetaConfig.capture(loader.getGameDir(), host).passiveObserverEligible();
            } catch (IllegalStateException unavailable) {
                // Pinned Loader throws here when the game directory is not initialized yet.
                // Never defer a failed startup opt-in until later in the same process.
                return false;
            }
        }
    }

    private static String version(FabricLoader loader, String id) {
        return loader.getModContainer(id).map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("");
    }
}
