package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.LoggerFactory;

/** Ensures a shader test cannot silently pass against Iris's vanilla fallback. */
@SuppressWarnings("UnstableApiUsage")
public final class IrisShaderActivationTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        if (!Boolean.getBoolean("clientSidePortals.requireIrisShader")) return;
        final var loader = FabricLoader.getInstance();
        final var iris = loader.getModContainer("iris").orElseThrow(
                () -> new AssertionError("The isolated Iris test profile is missing Iris"));
        final var sodium = loader.getModContainer("sodium").orElseThrow(
                () -> new AssertionError("The isolated Iris test profile is missing Sodium"));
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            boolean shaderActive = context.computeOnClient(client -> irisShaderActive());
            if (!shaderActive) throw new AssertionError("Iris fell back to vanilla rendering; check shader compile logs");
            LoggerFactory.getLogger("client_side_portals_test").info("Shader test active: Iris {} with Sodium {}",
                    iris.getMetadata().getVersion(), sodium.getMetadata().getVersion());
        }
    }

    private static boolean irisShaderActive() {
        // Resolve only for the optional Iris profile. Normal Sodium builds do not load Iris classes.
        try {
            var api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            var instance = api.getMethod("getInstance").invoke(null);
            return Boolean.TRUE.equals(api.getMethod("isShaderPackInUse").invoke(instance));
        } catch (ReflectiveOperationException | LinkageError failure) {
            throw new AssertionError("Could not query the public Iris API v0", failure);
        }
    }
}
