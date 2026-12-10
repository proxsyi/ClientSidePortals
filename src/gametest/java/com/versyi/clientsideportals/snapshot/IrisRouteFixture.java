package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import org.slf4j.LoggerFactory;

/** Reject a vanilla fallback or accidental pack substitution before capturing a pinned Iris route. */
final class IrisRouteFixture {
    private IrisRouteFixture() {}

    static void reload(ClientGameTestContext context, java.util.Properties newOptions) {
        context.runOnClient(client -> {
            try {
                var iris = Class.forName("net.irisshaders.iris.Iris");
                if (newOptions != null)
                    iris.getMethod("queueShaderPackOptionsFromProperties", java.util.Properties.class).invoke(null, newOptions);
                iris.getMethod("reload").invoke(null);
                verify();
            } catch (ReflectiveOperationException | LinkageError failure) {
                throw new AssertionError("Could not reload the isolated Iris client", failure);
            }
        });
        context.waitFor(client -> client.gui.screen() == null, 240);
        context.waitTicks(24);
    }

    static void verify() {
        String expected = System.getProperty("clientSidePortals.expectedIrisPack");
        if (expected == null) return;
        if (net.minecraft.client.Minecraft.getInstance().options
                .getSoundSourceVolume(net.minecraft.sounds.SoundSource.MASTER) != 0)
            throw new AssertionError("Pinned Iris fixture must be muted");
        var loader = net.fabricmc.loader.api.FabricLoader.getInstance();
        if (!loader.isDevelopmentEnvironment() || !version(loader, "iris").equals("1.11.7+mc26.3")
                || !version(loader, "sodium").equals("0.9.2+mc26.3"))
            throw new AssertionError("Pinned Iris fixture requires the verified development ABI");
        if (Boolean.getBoolean("clientSidePortals.testNativeArrivalSky")
                || Boolean.getBoolean("clientSidePortals.testNativeArrivalWeatherTime"))
            throw new AssertionError("Independent stock sky/weather options must remain off for the Iris smoke");
        try {
            var api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            var instance = api.getMethod("getInstance").invoke(null);
            if (!Boolean.TRUE.equals(api.getMethod("isShaderPackInUse").invoke(instance))) {
                throw new AssertionError("Iris is not using shaders for route capture");
            }
            var iris = Class.forName("net.irisshaders.iris.Iris");
            String selected = (String) iris.getMethod("getCurrentPackName").invoke(null);
            if (!expected.equals(selected)) {
                throw new AssertionError("Expected " + expected + " but Iris loaded " + selected);
            }
            LoggerFactory.getLogger("client_side_portals_test").info("Iris route verified active pack {}", selected);
        } catch (ReflectiveOperationException | LinkageError failure) {
            throw new AssertionError("Pinned Iris API did not expose active pack", failure);
        }
    }

    private static String version(net.fabricmc.loader.api.FabricLoader loader, String mod) {
        return loader.getModContainer(mod).map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("");
    }
}
