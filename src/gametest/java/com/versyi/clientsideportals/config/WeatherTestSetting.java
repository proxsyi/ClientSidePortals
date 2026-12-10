package com.versyi.clientsideportals.config;

/** Exercise the real Mod Menu setting, only in the disposable fixture profile. */
public final class WeatherTestSetting {
    private WeatherTestSetting() {}

    public static void set(boolean enabled) {
        PortalSettings.setDestinationPrecipitation(enabled);
    }
}
