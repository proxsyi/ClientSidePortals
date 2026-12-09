package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

@SuppressWarnings("UnstableApiUsage")
public final class PortalSpriteAnimationTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        if (Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        try (var animated = context.worldBuilder().create()) {
            animated.getConnection().waitForChunksRender();
            DetachedMeshTest.assertAnimatedPortalBlocks(context, animated.getServer());
        }
    }
}
