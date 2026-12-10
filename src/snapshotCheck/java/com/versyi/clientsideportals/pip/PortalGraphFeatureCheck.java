package com.versyi.clientsideportals.pip;

public final class PortalGraphFeatureCheck {
    private PortalGraphFeatureCheck() {}

    public static void verify() {
        String qualify = "0.9.4+mc26.3", gl = "OpenGL";
        expect(PortalGraphFeature.Mode.GRAPH, true, true, qualify, false, gl);
        expect(PortalGraphFeature.Mode.OFF, false, true, qualify, false, gl);
        expect(PortalGraphFeature.Mode.OFF, false, false, null, true, null);
        expect(PortalGraphFeature.Mode.LEGACY, true, false, qualify, false, gl);
        expect(PortalGraphFeature.Mode.LEGACY, true, true, qualify, true, gl);
        expect(PortalGraphFeature.Mode.LEGACY, true, true, "0.9.2+mc26.3", false, gl);
        expect(PortalGraphFeature.Mode.LEGACY, true, true, qualify, false, "Vulkan");
        expect(PortalGraphFeature.Mode.LEGACY, true, true, null, false, gl);
        expect(PortalGraphFeature.Mode.LEGACY, true, true, qualify, false, null);
        if (!PortalGraphFeature.stockRoute("minecraft:the_end", "minecraft:overworld", true)
                || !PortalGraphFeature.stockRoute("minecraft:overworld", "minecraft:the_end", true)
                || !PortalGraphFeature.stockRoute("minecraft:the_nether", "minecraft:overworld", false)
                || !PortalGraphFeature.stockRoute("minecraft:overworld", "minecraft:the_nether", false)
                || PortalGraphFeature.stockRoute("mod:custom", "minecraft:overworld", true)
                || PortalGraphFeature.stockRoute("minecraft:the_nether", "minecraft:overworld", true)
                || PortalGraphFeature.stockRoute("minecraft:the_end", "minecraft:the_nether", false))
            throw new AssertionError("PIP qualification leaked outside the observed stock route types");
    }
    private static void expect(PortalGraphFeature.Mode expected, boolean nested, boolean singleplayer,
                               String sodium, boolean iris, String backend) {
        if (PortalGraphFeature.select(nested, singleplayer, sodium, iris, backend) != expected)
            throw new AssertionError("Incorrect PIP mode: " + expected);
    }
}
