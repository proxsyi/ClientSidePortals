package com.versyi.clientsideportals.config;

import java.nio.file.Path;
import net.fabricmc.loader.api.FabricLoader;

/** Uses the exact setter invoked by the Mod Menu widget, only in the disposable fixture. */
public final class DisposablePipSetting {
    private DisposablePipSetting() {}

    public static void turnOffAndVerifyPersisted() {
        Path actual = FabricLoader.getInstance().getConfigDir().resolve("client_side_portals.properties");
        if (!FabricLoader.getInstance().isDevelopmentEnvironment()
                || !actual.toAbsolutePath().toString().contains("portal-client-test"))
            throw new AssertionError("Never change a human player's PIP setting from this fixture");
        PortalSettings.setNestedPortalPreviews(false);
        if (PortalSettings.nestedPortalPreviews() || PortalSettings.read(actual).nestedPortalPreviews())
            throw new AssertionError("Real PIP setting was not saved as Off");
    }

    public static void restore() { PortalSettings.setNestedPortalPreviews(true); }
}
