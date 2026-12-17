package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.Minecraft;

/**
 * Public bridge for the level-loading close gate. {@code AutomaticPreviews}
 * is package-private; mixins live outside the package. The gate holds the
 * vanilla loading screen only while a spawn-facing JOIN preview session is
 * still owed its first native draw (see {@code AutomaticPreviews}).
 */
public final class PreviewStartupGate {
    private PreviewStartupGate() {}

    public static boolean holdLoadingScreen() {
        return AutomaticPreviews.holdLoadingScreen(Minecraft.getInstance());
    }
}
