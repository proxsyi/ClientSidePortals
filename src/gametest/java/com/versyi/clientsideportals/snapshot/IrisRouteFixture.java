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
        String mode = System.getProperty("clientSidePortals.expectedIrisMode");
        if ("no-iris".equals(mode)) {
            if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("iris"))
                throw new AssertionError("No-Iris control loaded Iris");
            LoggerFactory.getLogger("client_side_portals_test").info("Iris route verified Iris-absent control");
            return;
        }
        if ("shader-off".equals(mode)) {
            if (!net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("iris"))
                throw new AssertionError("Shader-off control did not load Iris");
            try {
                var api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
                var instance = api.getMethod("getInstance").invoke(null);
                if (Boolean.TRUE.equals(api.getMethod("isShaderPackInUse").invoke(instance)))
                    throw new AssertionError("Shader-off control is still using a shader pack");
                LoggerFactory.getLogger("client_side_portals_test").info("Iris route verified shader-off control");
                return;
            } catch (ReflectiveOperationException | LinkageError failure) {
                throw new AssertionError("Could not verify Iris shader-off control", failure);
            }
        }
        String expected = System.getProperty("clientSidePortals.expectedIrisPack");
        if (expected == null) return;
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
}
