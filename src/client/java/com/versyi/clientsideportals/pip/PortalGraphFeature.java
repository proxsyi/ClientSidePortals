package com.versyi.clientsideportals.pip;

/** The existing user setting controls both the qualified graph and legacy one-inner renderer. */
public final class PortalGraphFeature {
    public enum Mode { OFF, LEGACY, GRAPH }

    private PortalGraphFeature() {}

    public static Mode select(boolean nested, boolean singleplayer, String sodiumVersion, boolean irisPresent,
                              String backend) {
        if (!nested) return Mode.OFF;
        return singleplayer && !irisPresent && "0.9.4+mc26.3".equals(sodiumVersion) && "OpenGL".equalsIgnoreCase(backend)
                ? Mode.GRAPH : Mode.LEGACY;
    }

    public static boolean stockRoute(String source, String destination, boolean horizontalEnd) {
        String other = horizontalEnd ? "minecraft:the_end" : "minecraft:the_nether";
        return "minecraft:overworld".equals(source) && other.equals(destination)
                || other.equals(source) && "minecraft:overworld".equals(destination);
    }

    /** Only a known stock return through a horizontal End opening may acquire default handoff leases. */
    public static boolean defaultEndHandoff(Mode mode, boolean horizontalEnd, String source, String destination) {
        return mode == Mode.GRAPH && horizontalEnd
                && "minecraft:the_end".equals(source) && "minecraft:overworld".equals(destination);
    }

    public static boolean ownBranchResources(int depth, boolean defaultEndRoot, boolean handoffFixture) {
        // Negative depth identifies branch-graph nodes; each retained descendant
        // needs its own fences, but unrelated roots never inherit this permission.
        return depth < 0 && (defaultEndRoot || handoffFixture);
    }

}
