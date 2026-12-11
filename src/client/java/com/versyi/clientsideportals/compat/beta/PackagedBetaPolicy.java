package com.versyi.clientsideportals.compat.beta;

/** Pure non-development qualification policy. Only early observer eligibility is wired. */
public final class PackagedBetaPolicy {
    public static final String CONFIG_KEY = "packagedLocalPortalBeta";
    private static final String MINECRAFT = "26.3";
    private static final String LOADER = "0.20.1";
    private static final String FABRIC_API = "0.169.0+26.3";
    private static final String SODIUM = "0.9.4+mc26.3";
    private static final String NETHER = "minecraft:the_nether";
    private static final String OVERWORLD = "minecraft:overworld";

    public record PackagedHost(boolean clientDistribution, boolean development, boolean iris,
                               String minecraft, String loader, String fabricApi, String sodium) {}

    /** Later facts, only available after opening a world and creating the renderer. */
    public record LiveHost(boolean privateIntegrated, String graphicsBackend,
                           boolean nativeRenderAvailable, boolean effectiveProjectionObserved) {}

    public record Terrain(boolean verifiedCurrentBlocksAtlasAndSampler, boolean solid,
                          boolean cutoutLeaves, boolean filteringNone, boolean frameBridge) {}

    public record Arrival(String source, String destination, boolean stockOverworldDimensionType,
                          boolean confirmedStockTransferAndLanding, boolean usableMatchingSnapshot,
                          boolean snapshotArrivalEnabled, boolean destinationPrecipitationEnabled) {}

    private PackagedBetaPolicy() {}

    /** One persisted exact affirmative value. A caller must not supply a property override. */
    public static boolean optedIn(String persistedValue) {
        return "true".equals(persistedValue);
    }

    /** May allow installing a passive observer, but grants no rendering or transfer behavior. */
    public static boolean early(String persistedValue, PackagedHost host) {
        return optedIn(persistedValue) && host != null
                && host.clientDistribution() && !host.development() && !host.iris()
                && MINECRAFT.equals(host.minecraft()) && LOADER.equals(host.loader())
                && FABRIC_API.equals(host.fabricApi()) && SODIUM.equals(host.sodium());
    }

    public static boolean live(String persistedValue, PackagedHost host, LiveHost world) {
        return early(persistedValue, host) && world != null && world.privateIntegrated()
                && "OpenGL".equals(world.graphicsBackend()) && world.nativeRenderAvailable()
                && world.effectiveProjectionObserved();
    }

    public static boolean terrain(String persistedValue, PackagedHost host, LiveHost world, Terrain draw) {
        return live(persistedValue, host, world) && draw != null
                && draw.verifiedCurrentBlocksAtlasAndSampler() && draw.solid()
                && draw.cutoutLeaves() && draw.filteringNone() && !draw.frameBridge();
    }

    public static boolean arrival(String persistedValue, PackagedHost host, LiveHost world, Arrival route) {
        return live(persistedValue, host, world) && route != null
                && NETHER.equals(route.source()) && OVERWORLD.equals(route.destination())
                && route.stockOverworldDimensionType() && route.confirmedStockTransferAndLanding()
                && route.usableMatchingSnapshot() && route.snapshotArrivalEnabled();
    }

    /** Further sky, climate, renderer and actual wet-snapshot checks remain at the call sites. */
    public static boolean nativePrecipitation(String persistedValue, PackagedHost host, LiveHost world, Arrival route) {
        return arrival(persistedValue, host, world, route) && route.destinationPrecipitationEnabled();
    }
}
