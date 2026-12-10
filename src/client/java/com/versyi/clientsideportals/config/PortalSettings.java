package com.versyi.clientsideportals.config;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

public final class PortalSettings {
    private static final String SNAPSHOT_ARRIVAL = "snapshotArrival";
    private static final String DESTINATION_PRECIPITATION = "destinationPrecipitation";

    /** Keep disk I/O separate from Fabric initialization for isolated settings tests. */
    private static final class ClientConfig {
        static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("client_side_portals.properties");
        static Values values = read(FILE);
    }

    record Values(boolean snapshotArrival, boolean destinationPrecipitation) {}

    private PortalSettings() {}

    public static boolean snapshotArrival() {
        // A development-only override keeps game tests independent of a user's configuration.
        return FabricLoader.getInstance().isDevelopmentEnvironment()
                && System.getProperty("clientSidePortals.testSnapshotArrival") != null
                ? Boolean.parseBoolean(System.getProperty("clientSidePortals.testSnapshotArrival"))
                : ClientConfig.values.snapshotArrival();
    }

    public static boolean destinationPrecipitation() {
        return ClientConfig.values.destinationPrecipitation();
    }

    public static boolean legacyTransitionTest() {
        return FabricLoader.getInstance().isDevelopmentEnvironment()
                && Boolean.getBoolean("clientSidePortals.testLegacyTransition");
    }

    static Values read(Path file) {
        var settings = readProperties(file);
        // Keep snapshot arrival and destination weather on unless explicitly configured.
        return new Values(!"false".equalsIgnoreCase(settings.getProperty(SNAPSHOT_ARRIVAL)),
                Boolean.parseBoolean(settings.getProperty(DESTINATION_PRECIPITATION, "true")));
    }

    private static Properties readProperties(Path file) {
        try {
            var settings = new Properties();
            if (Files.isRegularFile(file)) {
                try (var input = Files.newBufferedReader(file)) {
                    settings.load(input);
                }
            }
            return settings;
        } catch (IOException | IllegalArgumentException problem) {
            LoggerFactory.getLogger("client_side_portals").warn("Could not read portal settings", problem);
            return new Properties();
        }
    }

    static void setSnapshotArrival(boolean enabled) {
        ClientConfig.values = new Values(enabled, ClientConfig.values.destinationPrecipitation());
        save(SNAPSHOT_ARRIVAL, enabled);
    }

    static void setDestinationPrecipitation(boolean enabled) {
        ClientConfig.values = new Values(ClientConfig.values.snapshotArrival(), enabled);
        save(DESTINATION_PRECIPITATION, enabled);
    }

    private static void save(String key, boolean enabled) {
        try {
            write(ClientConfig.FILE, key, enabled);
        } catch (IOException problem) {
            LoggerFactory.getLogger("client_side_portals").warn("Could not save portal settings", problem);
        }
    }

    static void write(Path file, String key, boolean enabled) throws IOException {
        Path directory = file.toAbsolutePath().getParent();
        Files.createDirectories(directory);
        var settings = readProperties(file);
        settings.setProperty(key, Boolean.toString(enabled));
        var staged = Files.createTempFile(directory, "client_side_portals", ".tmp");
        try {
            try (var output = Files.newBufferedWriter(staged)) {
                settings.store(output, "Client Side Portals");
            }
            Files.move(staged, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
