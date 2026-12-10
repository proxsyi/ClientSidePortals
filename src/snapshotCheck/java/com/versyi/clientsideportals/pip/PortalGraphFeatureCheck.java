package com.versyi.clientsideportals.pip;

public final class PortalGraphFeatureCheck {
    private PortalGraphFeatureCheck() {}

    public static void verify() {
        var qualified = "0.9.4+mc26.3";
        var off = PortalGraphFeature.Mode.OFF;
        var legacy = PortalGraphFeature.Mode.LEGACY;
        var graph = PortalGraphFeature.Mode.GRAPH;
        require(PortalGraphFeature.select(false, true, qualified, false) == off, "Mod Menu Off always wins");
        require(PortalGraphFeature.select(true, false, qualified, false) == legacy, "default remains one-inner");
        require(PortalGraphFeature.select(true, true, qualified, false) == graph, "qualified explicit experiment");
        require(PortalGraphFeature.select(true, true, qualified, true) == legacy, "no Iris shader promise");
        require(PortalGraphFeature.select(true, true, null, false) == legacy, "unknown host fails closed");
        require(PortalGraphFeature.select(true, true, "0.9.3+mc26.3", false) == legacy, "unqualified Sodium remains legacy");
        require(PortalGraphFeature.stockRoute("minecraft:overworld", "minecraft:the_end", true)
                && PortalGraphFeature.stockRoute("minecraft:the_end", "minecraft:overworld", true)
                && PortalGraphFeature.stockRoute("minecraft:overworld", "minecraft:the_nether", false)
                && PortalGraphFeature.stockRoute("minecraft:the_nether", "minecraft:overworld", false),
                "exact stock pairs in both directions");
        require(!PortalGraphFeature.stockRoute("minecraft:the_end", "minecraft:the_nether", true)
                && !PortalGraphFeature.stockRoute("minecraft:overworld", "example:weather", false)
                && !PortalGraphFeature.stockRoute("minecraft:overworld", "minecraft:the_end", false),
                "do not invent direct End/Nether links or approve unverified hosts");
        System.out.println("PIP feature gate preserves default/opt-out and exact qualified stock host");
    }

    private static void require(boolean valid, String name) {
        if (!valid) throw new AssertionError(name);
    }
}
