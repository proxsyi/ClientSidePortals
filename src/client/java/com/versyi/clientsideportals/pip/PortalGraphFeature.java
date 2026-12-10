package com.versyi.clientsideportals.pip;

/** Qualification policy only. The user's existing nested setting controls both rendering paths. */
public final class PortalGraphFeature {
    public static final String EXPERIMENTAL_PROPERTY = "clientSidePortals.experimentalPip";

    public enum Mode { OFF, LEGACY, GRAPH }

    private PortalGraphFeature() {}

    public static Mode select(boolean nestedPreviews, boolean optedIntoExperiment,
                              String sodiumVersion, boolean irisPresent) {
        if (!nestedPreviews) return Mode.OFF;
        // Unknown renderer state is not equivalent to a qualified host.
        // Iris-installed clients deliberately retain their current rendering path.
        return optedIntoExperiment && !irisPresent && "0.9.4+mc26.3".equals(sodiumVersion)
                ? Mode.GRAPH : Mode.LEGACY;
    }

    public static boolean stockRoute(String source, String destination, boolean horizontalEnd) {
        if (horizontalEnd) {
            return "minecraft:overworld".equals(source) && "minecraft:the_end".equals(destination)
                    || "minecraft:the_end".equals(source) && "minecraft:overworld".equals(destination);
        }
        return "minecraft:overworld".equals(source) && "minecraft:the_nether".equals(destination)
                || "minecraft:the_nether".equals(source) && "minecraft:overworld".equals(destination);
    }
}
