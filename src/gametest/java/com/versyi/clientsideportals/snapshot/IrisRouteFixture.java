package com.versyi.clientsideportals.snapshot;

import org.slf4j.LoggerFactory;

/** Reject a vanilla fallback or accidental pack substitution before capturing a pinned Iris route. */
final class IrisRouteFixture {
    private IrisRouteFixture() {}

    static void verify() {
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
