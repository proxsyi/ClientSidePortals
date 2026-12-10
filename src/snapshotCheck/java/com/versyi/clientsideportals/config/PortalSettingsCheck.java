package com.versyi.clientsideportals.config;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

public final class PortalSettingsCheck {
    private PortalSettingsCheck() {}

    public static void verify() throws Exception {
        Path folder = Files.createTempDirectory("csp-settings-check");
        Path file = folder.resolve("client_side_portals.properties");
        try {
            expect(file, true, true, "Missing settings default to arrival and weather on");
            Files.writeString(file, "snapshotArrival=false\notherSetting=preserve-me\n");
            expect(file, false, true, "An existing file without a weather setting defaults to weather on");
            PortalSettings.write(file, "destinationPrecipitation", true);
            expect(file, false, true, "Enabling weather preserves arrival and survives reload");
            PortalSettings.write(file, "snapshotArrival", true);
            expect(file, true, true, "Updating arrival preserves weather");
            PortalSettings.write(file, "destinationPrecipitation", false);
            expect(file, true, false, "Disabling weather survives reload");
            try (var input = Files.newBufferedReader(file)) {
                var props = new Properties();
                props.load(input);
                if (!"preserve-me".equals(props.getProperty("otherSetting")))
                    throw new AssertionError("Portal settings writes lost an unknown setting");
            }
            Files.writeString(file, "destinationPrecipitation=unexpected\n");
            expect(file, true, false, "Unrecognized weather values remain off");
        } finally {
            Files.deleteIfExists(file);
            Files.delete(folder);
        }
    }

    private static void expect(Path file, boolean arrival, boolean precipitation, String message) {
        if (!PortalSettings.read(file).equals(new PortalSettings.Values(arrival, precipitation)))
            throw new AssertionError(message);
    }
}
