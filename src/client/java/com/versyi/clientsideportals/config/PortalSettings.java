package com.versyi.clientsideportals.config;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

public final class PortalSettings {
    private static final String KEY = "snapshotArrival";
    private static final Path FILE = FabricLoader.getInstance().getConfigDir()
            .resolve("client_side_portals.properties");
    private static boolean snapshotArrival = read(FILE);

    private PortalSettings() {}

    public static boolean snapshotArrival() {
        // A development-only override keeps game tests independent of a user's configuration.
        return FabricLoader.getInstance().isDevelopmentEnvironment()
                && System.getProperty("clientSidePortals.testSnapshotArrival") != null
                ? Boolean.parseBoolean(System.getProperty("clientSidePortals.testSnapshotArrival"))
                : snapshotArrival;
    }

    public static boolean legacyTransitionTest() {
        return FabricLoader.getInstance().isDevelopmentEnvironment()
                && Boolean.getBoolean("clientSidePortals.testLegacyTransition");
    }

    static boolean read(Path file) {
        if (!Files.isRegularFile(file)) return true;
        try (var input = Files.newBufferedReader(file)) {
            var settings = new Properties();
            settings.load(input);
            return !"false".equalsIgnoreCase(settings.getProperty(KEY));
        } catch (IOException | IllegalArgumentException problem) {
            LoggerFactory.getLogger("client_side_portals").warn("Could not read portal settings", problem);
            return true;
        }
    }

    static void setSnapshotArrival(boolean enabled) {
        snapshotArrival = enabled;
        try {
            Files.createDirectories(FILE.getParent());
            var settings = new Properties();
            settings.setProperty(KEY, Boolean.toString(enabled));
            var staged = Files.createTempFile(FILE.getParent(), "client_side_portals", ".tmp");
            try {
                try (var output = Files.newBufferedWriter(staged)) {
                    settings.store(output, "Client Side Portals");
                }
                Files.move(staged, FILE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(staged);
            }
        } catch (IOException problem) {
            LoggerFactory.getLogger("client_side_portals").warn("Could not save portal settings", problem);
        }
    }
}
