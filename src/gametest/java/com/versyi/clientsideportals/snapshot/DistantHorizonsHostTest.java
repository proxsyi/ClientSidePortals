package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.LoggerFactory;

/** Prove the optional provider has an active host render target, not destination LOD. */
@SuppressWarnings("UnstableApiUsage")
public final class DistantHorizonsHostTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        if (!Boolean.getBoolean("clientSidePortals.requireDistantHorizons")) return;
        var loader = FabricLoader.getInstance();
        var mod = loader.getModContainer("distanthorizons").orElseThrow(
                () -> new AssertionError("Pinned Distant Horizons fixture was not staged"));
        if (loader.isModLoaded("iris") || loader.isModLoaded("voxy"))
            throw new AssertionError("Host LOD smoke requires the standalone profile");
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            context.waitFor(client -> client.level != null && hasRenderer(), 320);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Distant Horizons {} supplied an active host color target", mod.getMetadata().getVersion());
        }
    }

    private static boolean hasRenderer() {
        try {
            var delayed = Class.forName("com.seibel.distanthorizons.api.DhApi$Delayed");
            var render = delayed.getField("renderProxy").get(null);
            if (render == null) return false;
            var proxy = Class.forName("com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy");
            var result = proxy.getMethod("getDhColorTextureBlazeWrapper").invoke(render);
            if (!result.getClass().getField("success").getBoolean(result)) return false;
            var texture = result.getClass().getField("payload").get(result);
            if (texture == null) return false;
            var wrapper = Class.forName("com.seibel.distanthorizons.api.interfaces.render.IDhApiBlazeTextureWrapper");
            return (int) wrapper.getMethod("getWidth").invoke(texture) > 0
                    && (int) wrapper.getMethod("getHeight").invoke(texture) > 0;
        } catch (java.lang.reflect.InvocationTargetException failure) {
            if (failure.getCause() instanceof IllegalStateException) return false;
            throw new AssertionError("Distant Horizons host render API failed", failure.getCause());
        } catch (ReflectiveOperationException | LinkageError failure) {
            throw new AssertionError("Distant Horizons host render API unavailable", failure);
        }
    }
}
