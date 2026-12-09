package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;

/** Temporary snapshot-only terrain while the actual native section models are compiling. */
final class CoarseOverworldTerrain {
    private static final int NEAR_CELL_SIZE = 4;
    private static final int SMALL_SNAPSHOT_SECTIONS = 160;
    private static final int LARGE_SNAPSHOT_SECTIONS = 1280;

    private CoarseOverworldTerrain() {}

    static Prepared prepare(SnapshotRegion region) {
        if (!region.destinationDimension().equals("minecraft:overworld")) return new Prepared(List.of());
        SectionPos anchor = SectionPos.of(region.destinationAnchor());
        BlockPos portal = region.destinationAnchor();
        int ox = anchor.x() * 16, oy = anchor.y() * 16, oz = anchor.z() * 16;
        var occupiedNear = new HashMap<Long, Bounds>();
        var occupiedFar = new HashMap<Long, Bounds>();
        var precise = new HashMap<Long, Bounds>();
        var pos = new BlockPos.MutableBlockPos();
        int count = region.sectionCount();
        // Never drop distant captured columns merely to stay in budget. Instead lower the
        // sampling resolution for whole large snapshots, with the same exact bounds per cell.
        int farStep = count > LARGE_SNAPSHOT_SECTIONS ? 16 : count > SMALL_SNAPSHOT_SECTIONS ? 8 : NEAR_CELL_SIZE;
        var materials = new SectionMaterials();
        for (SectionPos section : region.sectionsNear(anchor, count)) {
            boolean near = Math.abs(section.x() - anchor.x()) <= 1
                    && Math.abs(section.y() - anchor.y()) <= 1 && Math.abs(section.z() - anchor.z()) <= 1;
            int step = near ? NEAR_CELL_SIZE : farStep;
            var occupied = step == NEAR_CELL_SIZE ? occupiedNear : occupiedFar;
            int xOrigin = section.x() * 16 - ox, yOrigin = section.y() * 16 - oy, zOrigin = section.z() * 16 - oz;
            materials.reset();
            region.forEachSectionState(section, materials::accept);
            if (materials.solid == null) continue;
            for (int y = yOrigin; y < yOrigin + 16; y += step) {
                for (int z = zOrigin; z < zOrigin + 16; z += step) {
                    for (int x = xOrigin; x < xOrigin + 16; x += step) {
                        boolean detailed = near && Math.abs(x + ox + 2 - portal.getX()) <= 6
                                && Math.abs(y + oy + 2 - portal.getY()) <= 6 && Math.abs(z + oz + 2 - portal.getZ()) <= 6;
                        // A one-block floor must never be extruded to fill a coarse cell.
                        if (!detailed && materials.uniform) {
                            occupied.put(BlockPos.asLong(x, y, z), new Bounds(x, y, z, step, materials.solid));
                            continue;
                        }
                        Bounds cell = null;
                        for (int dy = 0; dy < step; dy++) {
                            for (int dz = 0; dz < step; dz++) {
                                for (int dx = 0; dx < step; dx++) {
                                    BlockState state = materials.solid;
                                    if (!materials.uniform) {
                                        pos.set(x + dx + ox, y + dy + oy, z + dz + oz);
                                        state = region.blockState(pos).orElse(null);
                                        if (state == null || !state.isSolidRender()) continue;
                                    }
                                    int px = x + dx, py = y + dy, pz = z + dz;
                                    if (detailed) {
                                        precise.put(BlockPos.asLong(px, py, pz), new Bounds(px, py, pz, state));
                                    } else if (cell == null) {
                                        cell = new Bounds(px, py, pz, state);
                                    } else {
                                        cell.add(px, py, pz, state);
                                    }
                                }
                            }
                        }
                        if (cell != null) {
                            int volume = (cell.x1 - cell.x0) * (cell.y1 - cell.y0) * (cell.z1 - cell.z0);
                            // Widely spaced isolated blocks must not become a sprawling opaque wall.
                            if (cell.count * 2 >= volume) occupied.put(BlockPos.asLong(x, y, z), cell);
                        }
                    }
                }
            }
        }
        var surfaces = new ArrayList<Surface>();
        shell(occupiedNear, NEAR_CELL_SIZE, surfaces);
        shell(occupiedFar, farStep, surfaces);
        shell(precise, 1, surfaces);
        return new Prepared(List.copyOf(surfaces));
    }

    private static void shell(HashMap<Long, Bounds> cells, int step, List<Surface> surfaces) {
        for (var entry : cells.entrySet()) {
            BlockPos p = BlockPos.of(entry.getKey());
            Bounds box = entry.getValue();
            for (Direction face : Direction.values()) {
                Bounds next = cells.get(BlockPos.asLong(p.getX() + face.getStepX() * step,
                        p.getY() + face.getStepY() * step, p.getZ() + face.getStepZ() * step));
                if (next == null || !box.coveredBy(next, face)) {
                    surfaces.add(new Surface(box.x0, box.y0, box.z0, box.x1, box.y1, box.z1, face,
                            face == Direction.UP ? box.top : box.material));
                }
            }
        }
    }

    static Uploaded upload(Minecraft client, Prepared prepared) {
        if (prepared.surfaces.isEmpty()) return new Uploaded(null, List.of());
        var models = client.getModelManager().getBlockStateModelSet();
        var sprites = new IdentityHashMap<BlockState, TextureAtlasSprite>();
        try (var storage = new ByteBufferBuilder(prepared.surfaces.size() * 112)) {
            var builder = new BufferBuilder(storage, PrimitiveTopology.QUADS, ChunkSectionLayer.SOLID.vertexFormat());
            for (Surface face : prepared.surfaces) {
                var sprite = sprites.computeIfAbsent(face.material, state -> models.get(state).particleMaterial().sprite());
                face.emit(builder, sprite);
            }
            try (var mesh = builder.buildOrThrow()) {
                var buffer = RenderSystem.getDevice().createBuffer(() -> "Coarse portal snapshot",
                        GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
                return new Uploaded(buffer, List.of(new PreviewTarget.Layer(buffer.slice(), mesh.drawState().indexCount())));
            }
        }
    }

    record Prepared(List<Surface> surfaces) {}

    record Uploaded(GpuBuffer buffer, List<PreviewTarget.Layer> layers) implements AutoCloseable {
        @Override public void close() {
            if (buffer != null) buffer.close();
        }
    }

    record Surface(int x0, int y0, int z0, int x1, int y1, int z1, Direction face, BlockState material) {
        private void emit(BufferBuilder out, TextureAtlasSprite texture) {
            int shade = switch (face) {
                case UP -> 255;
                case DOWN -> 127;
                case NORTH, SOUTH -> 204;
                case EAST, WEST -> 153;
            };
            // Use the vanilla particle texture for this material; the full mesh will restore
            // exact per-face UVs, light propagation, tints, fluids and non-solid block models.
            float u0 = texture.getU(.04f), u1 = texture.getU(.96f);
            float v0 = texture.getV(.04f), v1 = texture.getV(.96f);
            int block = material.getLightEmission() * 16;
            switch (face) {
                case UP -> quad(out, shade, block, u0, u1, v0, v1, x0,y1,z0, x0,y1,z1, x1,y1,z1, x1,y1,z0);
                case DOWN -> quad(out, shade, block, u0, u1, v0, v1, x0,y0,z1, x0,y0,z0, x1,y0,z0, x1,y0,z1);
                case NORTH -> quad(out, shade, block, u0, u1, v0, v1, x1,y0,z0, x0,y0,z0, x0,y1,z0, x1,y1,z0);
                case SOUTH -> quad(out, shade, block, u0, u1, v0, v1, x0,y0,z1, x1,y0,z1, x1,y1,z1, x0,y1,z1);
                case WEST -> quad(out, shade, block, u0, u1, v0, v1, x0,y0,z0, x0,y0,z1, x0,y1,z1, x0,y1,z0);
                case EAST -> quad(out, shade, block, u0, u1, v0, v1, x1,y0,z1, x1,y0,z0, x1,y1,z0, x1,y1,z1);
            }
        }

        private static void quad(BufferBuilder out, int shade, int block, float u0, float u1, float v0, float v1,
                                 int ax, int ay, int az, int bx, int by, int bz,
                                 int cx, int cy, int cz, int dx, int dy, int dz) {
            vertex(out, shade, block, ax, ay, az, u0, v1);
            vertex(out, shade, block, bx, by, bz, u1, v1);
            vertex(out, shade, block, cx, cy, cz, u1, v0);
            vertex(out, shade, block, dx, dy, dz, u0, v0);
        }

        private static void vertex(BufferBuilder out, int shade, int block, int x, int y, int z, float u, float v) {
            out.addVertex(x, y, z).setColor(shade, shade, shade, 255).setUv(u, v).setUv2(block, 240);
        }
    }

    private static final class SectionMaterials {
        private BlockState solid;
        private boolean uniform;
        private int count;

        void reset() {
            solid = null;
            count = 0;
            uniform = true;
        }

        void accept(BlockState candidate) {
            uniform = ++count == 1;
            if (solid == null && candidate.isSolidRender()) solid = candidate;
        }
    }

    private static final class Bounds {
        private int x0, y0, z0, x1, y1, z1, count = 1;
        private final BlockState material;
        private BlockState top;

        Bounds(int x, int y, int z, BlockState state) {
            this(x, y, z, 1, state);
        }

        Bounds(int x, int y, int z, int step, BlockState state) {
            x0 = x; y0 = y; z0 = z;
            x1 = x + step; y1 = y + step; z1 = z + step;
            count = step * step * step;
            material = top = state;
        }

        void add(int x, int y, int z, BlockState state) {
            if (y + 1 > y1) top = state;
            x0 = Math.min(x0, x); y0 = Math.min(y0, y); z0 = Math.min(z0, z);
            x1 = Math.max(x1, x + 1); y1 = Math.max(y1, y + 1); z1 = Math.max(z1, z + 1);
            count++;
        }

        boolean coveredBy(Bounds next, Direction direction) {
            boolean x = next.x0 <= x0 && next.x1 >= x1;
            boolean y = next.y0 <= y0 && next.y1 >= y1;
            boolean z = next.z0 <= z0 && next.z1 >= z1;
            return switch (direction) {
                case UP -> y1 == next.y0 && x && z;
                case DOWN -> y0 == next.y1 && x && z;
                case NORTH -> z0 == next.z1 && x && y;
                case SOUTH -> z1 == next.z0 && x && y;
                case EAST -> x1 == next.x0 && y && z;
                case WEST -> x0 == next.x1 && y && z;
            };
        }
    }
}
