package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Files;
import org.slf4j.LoggerFactory;

/** Run with an absent or ABI-incompatible native library override. */
@SuppressWarnings("UnstableApiUsage")
public final class NativeVisibilityFallbackTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (var singleplayer = context.worldBuilder().create()) {
            singleplayer.getConnection().waitForChunksRender();
            var server = singleplayer.getServer();
            server.runCommand("forceload add -16 -16 16 16");
            server.runCommand("fill -1 95 4 2 99 4 minecraft:obsidian");
            server.runCommand("fill 0 96 4 1 98 4 minecraft:air");
            server.runCommand("setblock 0 96 4 minecraft:fire");
            context.waitFor(client -> client.level != null
                    && client.level.getBlockState(new BlockPos(0, 96, 4)).is(Blocks.NETHER_PORTAL), 120);
            server.runCommand("gamemode creative @a");
            server.runCommand("tp @a 0.5 96 4.5 180 0");
            context.waitFor(client -> client.level != null && client.level.dimension().equals(Level.NETHER)
                    && client.player != null && client.gui.screen() == null, 240);
            var cache = server.computeOnServer(instance -> instance.getWorldPath(LevelResource.ROOT)
                    .resolve("client-side-portals"));
            if (Files.exists(cache))
                throw new AssertionError("Unsupported platform unexpectedly produced a portal cache");
            context.runOnClient(client -> {
                if (NativeScreenPlanes.available() || AutomaticPreviews.enabled()
                        || NativeScreenPlanes.callCount() != 0 || PreviewSession.activeTarget() != null)
                    throw new AssertionError("Unavailable Rust visibility must leave portals vanilla");
            });
        }
        LoggerFactory.getLogger("client_side_portals_test").info("Missing/incompatible Rust library allowed a vanilla Nether crossing without a preview");
    }
}
