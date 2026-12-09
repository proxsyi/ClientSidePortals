package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.SharedConstants;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/** Pixel proof for the detached native solid, cutout, and translucent layers. */
@SuppressWarnings("UnstableApiUsage")
public final class TransparentTerrainTest implements FabricClientGameTest {
    private static final int WIDTH = 384, HEIGHT = 128;

    @Override public void runTest(ClientGameTestContext context) {
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")
                || Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            var snapshot = scene();
            var pixels = new CompletableFuture<int[]>();
            context.runOnClient(client -> {
                var eye = new Vec3(8.5, 2.5, 14);
                var projection = new Matrix4f().setOrtho(-6, 6, -2, 2, 30, 0.1f, true)
                        .lookAt(8.5f, 2.5f, 14, 8.5f, 2.5f, 8, 0, 1, 0);
                PreviewMeshProbe.compile(client, client.level, snapshot, SnapshotBlockLight.rebuild(snapshot), mesh -> {
                    var solid = List.of(ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT).stream()
                            .map(mesh.renderedLayers::get).filter(Objects::nonNull).toList();
                    var glass = mesh.renderedLayers.get(ChunkSectionLayer.TRANSLUCENT);
                    if (solid.size() != 2 || glass == null || mesh.transparencyState == null)
                        throw new AssertionError("Native coverage fixture omitted a solid, cutout, or translucent pass");
                    var target = new PreviewTarget(WIDTH, HEIGHT);
                    target.draw(client, solid, glass, mesh.transparencyState, projection, new Vector4f(0, 0, 0, 1), eye);
                    Screenshot.takeScreenshot(target.target(), image -> {
                        try (image) {
                            pixels.complete(image.getPixels());
                        } finally {
                            target.close();
                        }
                    });
                });
            });
            context.waitFor(client -> pixels.isDone(), 120);
            int[] image = pixels.join();
            int open = markerPixels(image, 3, 54, 74);
            int glass = markerPixels(image, 5, 54, 74);
            int leaves = markerPixels(image, 7, 54, 74);
            int slabUpper = markerPixels(image, 9, 54, 62);
            int slabLower = markerPixels(image, 9, 66, 74);
            int wall = markerPixels(image, 11, 54, 74);
            int stained = markerPixels(image, 13, 54, 74);
            String result = "open=" + open + ", glass=" + glass + ", leaves=" + leaves + ", slab upper="
                    + slabUpper + ", slab lower=" + slabLower + ", opaque=" + wall + ", stained glass=" + stained;
            if (open < 350 || glass < 280 || leaves < 8 || leaves >= open * 0.9
                    || slabUpper < 140 || slabLower > 10 || wall > 10 || stained < 100)
                throw new AssertionError("Behind-block native GPU visibility did not match shape: " + result);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Detached visibility preserved the marker behind glass, leaf holes, and the open slab half: {}", result);
        }
    }

    private static int markerPixels(int[] image, int blockX, int y0, int y1) {
        int center = (blockX - 2) * (WIDTH / 12);
        int count = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = center - 10; x < center + 10; x++) {
                int pixel = image[y * WIDTH + x];
                int r = pixel >>> 16 & 255, g = pixel >>> 8 & 255, b = pixel & 255;
                if (r > 34 && r > g * 1.6 && r > b * 1.6) count++;
            }
        }
        return count;
    }

    private static SnapshotRegion scene() {
        var viewer = new PortalOpening("minecraft:overworld", new BlockPos(0, 81, 2), Direction.Axis.X, 2, 3);
        var destination = new PortalOpening("minecraft:the_nether", new BlockPos(4, 49, 4), Direction.Axis.X, 2, 3);
        var air = Blocks.AIR.defaultBlockState();
        var strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        var states = new PalettedContainer<>(air, strategy);
        for (int y = 0; y < 5; y++) {
            for (int x = 3; x < 7; x++) {
                states.set(x, y, 4, x == 3 || x == 6 || y == 0 || y == 4 ? Blocks.OBSIDIAN.defaultBlockState()
                        : Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS, Direction.Axis.X));
            }
        }
        for (int x = 2; x <= 14; x++) {
            for (int z = 8; z <= 11; z++) states.set(x, 0, z, Blocks.SEA_LANTERN.defaultBlockState());
        }
        var covers = List.of(air, Blocks.GLASS.defaultBlockState(), Blocks.OAK_LEAVES.defaultBlockState(),
                Blocks.SMOOTH_STONE_SLAB.defaultBlockState(), Blocks.SMOOTH_STONE.defaultBlockState(),
                Blocks.STAINED_GLASS.lightGray().defaultBlockState());
        for (int lane = 0; lane < covers.size(); lane++) {
            int x = 3 + lane * 2;
            states.set(x, 2, 9, Blocks.CONCRETE.red().defaultBlockState());
            states.set(x, 2, 10, covers.get(lane));
        }
        var codec = PalettedContainer.codecRW(BlockState.CODEC, strategy, air);
        var section = new CompoundTag();
        section.putInt("x", 0);
        section.putInt("y", 3);
        section.putInt("z", 0);
        section.put("states", codec.encodeStart(NbtOps.INSTANCE, states).getOrThrow());
        var sections = new ListTag();
        sections.add(section);
        var tag = new CompoundTag();
        tag.putInt("schema", SnapshotRegion.SCHEMA);
        tag.putInt("dataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        tag.put("viewer", viewer.toTag());
        tag.put("destination", destination.toTag());
        tag.putInt("minSectionY", 0);
        tag.putInt("maxSectionY", 16);
        tag.putLongArray("loadedColumns", new long[]{ChunkPos.pack(0, 0)});
        tag.put("sections", sections);
        try {
            var file = Files.createTempFile("portal-transparent-terrain-", ".nbt");
            try {
                NbtIo.writeCompressed(tag, file);
                return SnapshotRegion.read(file, viewer, codec);
            } finally {
                Files.deleteIfExists(file);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
