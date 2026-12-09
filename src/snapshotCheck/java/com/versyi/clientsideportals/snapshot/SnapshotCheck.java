package com.versyi.clientsideportals.snapshot;

import com.mojang.serialization.Codec;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class SnapshotCheck {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        Strategy<BlockState> strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        BlockState air = Blocks.AIR.defaultBlockState();
        Codec<PalettedContainer<BlockState>> codec = PalettedContainer.codecRW(BlockState.CODEC, strategy, air);
        PortalOpening viewer = new PortalOpening("minecraft:overworld", new BlockPos(0, 281, 2), Direction.Axis.X, 2, 3);
        PortalOpening dest = new PortalOpening("minecraft:the_nether", new BlockPos(-4, 49, -3), Direction.Axis.X, 2, 3);
        PalettedContainer<BlockState> data = new PalettedContainer<>(air, strategy);
        BlockState portal = Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS, Direction.Axis.X);
        for (int y = 49; y < 52; y++) {
            for (int x = -4; x < -2; x++) {
                data.set(x & 15, y & 15, -3 & 15, portal);
            }
        }

        data.set(15, 4, 12, Blocks.GLOWSTONE.defaultBlockState());
        CompoundTag section = new CompoundTag();
        section.putInt("x", -1);
        section.putInt("y", 3);
        section.putInt("z", -1);
        section.put("states", codec.encodeStart(NbtOps.INSTANCE, data).getOrThrow());
        ListTag sections = new ListTag();
        sections.add(section);
        CompoundTag root = new CompoundTag();
        root.putInt("schema", SnapshotRegion.SCHEMA);
        root.putInt("dataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        root.put("viewer", viewer.toTag());
        root.put("destination", dest.toTag());
        root.putInt("minSectionY", 0);
        root.putInt("maxSectionY", 16);
        root.putLongArray("loadedColumns", new long[]{ChunkPos.pack(-1, -1), ChunkPos.pack(0, -1)});
        root.put("sections", sections);

        Path file = Files.createTempFile("client-side-portals-test-", ".nbt");
        try {
            NbtIo.writeCompressed(root, file);
            SnapshotRegion region = SnapshotRegion.read(file, viewer, codec);
            require(region.sectionCount() == 1 && region.destination().equals(dest), "metadata round trip");
            require(region.blockState(dest.corner()).orElseThrow().equals(portal), "negative-coordinate palette lookup");
            require(region.blockState(new BlockPos(-1, 75, -1)).orElseThrow().isAir(), "captured empty section is air");
            require(region.blockState(new BlockPos(0, 75, 0)).isEmpty(), "uncaptured chunk is not air");
            SnapshotBlockLight light = SnapshotBlockLight.rebuild(region);
            require(light.at(new BlockPos(-1, 52, -4)).orElseThrow() == 15, "light source level");
            require(light.at(new BlockPos(0, 52, -4)).orElseThrow() == 14, "light across a captured chunk boundary");
            require(light.at(new BlockPos(0, 75, 0)).isEmpty(), "discard light outside captured chunks");
            rejected(() -> SnapshotRegion.read(file, dest, codec), "mismatched source portal");

            sections.add(section.copy());
            NbtIo.writeCompressed(root, file);
            rejected(() -> SnapshotRegion.read(file, viewer, codec), "duplicate section");
            sections.remove(1);

            section.putInt("y", 16);
            NbtIo.writeCompressed(root, file);
            rejected(() -> SnapshotRegion.read(file, viewer, codec), "out-of-range section");
            section.putInt("y", 3);

            root.putInt("schema", 99);
            NbtIo.writeCompressed(root, file);
            rejected(() -> SnapshotRegion.read(file, viewer, codec), "incompatible schema");
        } finally {
            Files.deleteIfExists(file);
        }
        System.out.println("Portal snapshot checks passed.");

        if (args.length == 1) {
            try (var files = Files.list(Path.of(args[0]))) {
                int count = 0;
                for (Path path : files.filter(p -> p.getFileName().toString().endsWith(".nbt")).sorted().toList()) {
                    CompoundTag tag = NbtIo.readCompressed(path, NbtAccounter.create(96L * 1024 * 1024));
                    CompoundTag from = tag.getCompound("viewer").orElseThrow();
                    int[] pos = from.getIntArray("corner").orElseThrow();
                    var key = new PortalOpening(from.getString("dimension").orElseThrow(),
                            new BlockPos(pos[0], pos[1], pos[2]),
                            from.getStringOr("axis", "").equals("x") ? Direction.Axis.X : Direction.Axis.Z,
                            from.getInt("width").orElseThrow(), from.getInt("height").orElseThrow());
                    SnapshotRegion read = SnapshotRegion.read(path, key, codec);
                    System.out.printf("Decoded %s -> %s (%d sections)%n", key.dimension(),
                            read.destination().dimension(), read.sectionCount());
                    count++;
                }
                require(count > 0, "live cache directory contains at least one snapshot");
            }
        }
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static void rejected(CheckedRead step, String reason) throws Exception {
        try {
            step.run();
            throw new AssertionError("Reader accepted " + reason);
        } catch (IOException expected) {
            // Correct failure mode.
        }
    }

    private interface CheckedRead {
        void run() throws Exception;
    }
}
