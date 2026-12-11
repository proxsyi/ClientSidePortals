package com.versyi.clientsideportals.compat.beta;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Read-only loader startup snapshot; ordinary settings never create or rewrite this file. */
public record PackagedBetaConfig(boolean passiveObserverEligible) {
    static final String FILE = "client_side_portals_local_beta.properties";
    private static final String OPT_IN = PackagedBetaPolicy.CONFIG_KEY + "=true";

    public static PackagedBetaConfig capture(Path gameDirectory, PackagedBetaPolicy.PackagedHost host) {
        // Unsupported environments do not need to touch local configuration at all.
        return new PackagedBetaConfig(PackagedBetaPolicy.early("true", host)
                && PackagedBetaPolicy.optedIn(read(gameDirectory)));
    }

    private static String read(Path gameDirectory) {
        if (gameDirectory == null) return null;
        try {
            // Fabric Loader 0.20.1 uses this path; getConfigDir() would create it or throw.
            Path file = gameDirectory.resolve("config").resolve(FILE);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
            try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                // More than either supported terminator; arbitrary/oversized input cannot match.
                String value = new String(stream.readNBytes(OPT_IN.length() + 3), StandardCharsets.US_ASCII);
                return switch (value) {
                    case OPT_IN, OPT_IN + "\n", OPT_IN + "\r\n" -> "true";
                    default -> null;
                };
            }
        } catch (IOException | IllegalArgumentException | UnsupportedOperationException | SecurityException unavailable) {
            return null;
        }
    }
}
