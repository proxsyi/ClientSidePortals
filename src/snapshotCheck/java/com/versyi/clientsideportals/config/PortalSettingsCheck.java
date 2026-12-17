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
            if (!PortalSettings.read(file).nestedPortalPreviews())
                throw new AssertionError("Existing files must default to nested previews on");
            if (!PortalSettings.read(file).projectilePreviews())
                throw new AssertionError("Existing files must default to projectile previews on");
            if (!PortalSettings.read(file).nativeEntityPreviews())
                throw new AssertionError("Existing files must default to native entity previews on");
            PortalSettings.write(file, "nativeEntityPreviews", false);
            if (PortalSettings.read(file).nativeEntityPreviews())
                throw new AssertionError("Disabling native entity previews must survive reload");
            PortalSettings.write(file, "destinationPrecipitation", true);
            if (PortalSettings.read(file).nativeEntityPreviews())
                throw new AssertionError("Unrelated writes must preserve the native-entity opt-out");
            PortalSettings.write(file, "projectilePreviews", false);
            if (PortalSettings.read(file).projectilePreviews())
                throw new AssertionError("Disabling projectile previews must survive reload");
            PortalSettings.write(file, "snapshotArrival", true);
            if (PortalSettings.read(file).projectilePreviews())
                throw new AssertionError("Unrelated writes must preserve the projectile-preview opt-out");
            PortalSettings.write(file, "nestedPortalPreviews", false);
            if (PortalSettings.read(file).nestedPortalPreviews())
                throw new AssertionError("Disabling nested previews must survive reload");
            PortalSettings.write(file, "snapshotArrival", true);
            if (PortalSettings.read(file).nestedPortalPreviews())
                throw new AssertionError("Unrelated writes must preserve nested opt-out");
            try (var input = Files.newBufferedReader(file)) {
                var props = new Properties();
                props.load(input);
                if (!"preserve-me".equals(props.getProperty("otherSetting")))
                    throw new AssertionError("Portal settings writes lost an unknown setting");
            }
            Files.writeString(file, "destinationPrecipitation=unexpected\n");
            expect(file, true, false, "Unrecognized weather values remain off");

            String malformed = "snapshotArrival=false\notherSetting=preserve-me\nbroken=" + "\\" + "u12G4\n";
            Files.writeString(file, malformed);
            try {
                PortalSettings.write(file, "projectilePreviews", false);
                throw new AssertionError("A settings write must not replace a malformed file with partial defaults");
            } catch (java.io.IOException expected) {
                if (!malformed.equals(Files.readString(file)))
                    throw new AssertionError("A rejected settings write changed the original file", expected);
            }
        } finally {
            Files.deleteIfExists(file);
            Files.delete(folder);
        }
    }

    private static void expect(Path file, boolean arrival, boolean precipitation, String message) {
        if (PortalSettings.read(file).snapshotArrival() != arrival
                || PortalSettings.read(file).destinationPrecipitation() != precipitation)
            throw new AssertionError(message);
    }
}
