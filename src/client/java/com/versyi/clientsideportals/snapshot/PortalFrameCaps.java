package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import java.util.ArrayList;
import java.util.List;

/** Joins matching frames and caps only observed obsidian at unequal frames. */
final class PortalFrameCaps {
    private static final Identifier OBSIDIAN = Identifier.withDefaultNamespace("block/obsidian");
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};
    private static long draws;

    private PortalFrameCaps() {}
    static long drawCount() { return draws; }

    static List<BlockPos> capture(SnapshotRegion region, PortalOpening frame) {
        var faces = new ArrayList<BlockPos>();
        boolean alongX = frame.axis() == Direction.Axis.X;
        int w = frame.width(), h = frame.height();
        for (int y = -1; y <= h; y++) {
            for (int u = -1; u <= w; u++) {
                if (y >= 0 && y < h && u >= 0 && u < w) continue;
                var pos = frame.corner().offset(alongX ? u : 0, y, alongX ? 0 : u);
                if (region.blockState(pos).filter(state -> state.is(Blocks.OBSIDIAN)).isPresent()) faces.add(pos);
            }
        }
        return List.copyOf(faces);
    }

    record InnerFace(BlockPos block, Direction inward, int blockLight, int skyLight) {}
    record Strip(float minDepth, float maxDepth) {}

    static List<InnerFace> innerFaces(PortalOpening frame, List<BlockPos> obsidian, SnapshotBlockLight light) {
        var faces = new ArrayList<InnerFace>();
        for (var block : obsidian) {
            var inward = innerDirection(frame, block);
            if (inward == null) continue;
            var inside = block.relative(inward);
            faces.add(new InnerFace(block, inward, light.at(inside, LightLayer.BLOCK).orElse(0),
                    light.at(inside, LightLayer.SKY).orElse(0)));
        }
        return List.copyOf(faces);
    }

    static Direction innerDirection(PortalOpening frame, BlockPos block) {
        var corner = frame.corner();
        boolean alongX = frame.axis() == Direction.Axis.X;
        if ((alongX ? block.getZ() != corner.getZ() : block.getX() != corner.getX())) return null;
        int across = alongX ? block.getX() - corner.getX() : block.getZ() - corner.getZ();
        int vertical = block.getY() - corner.getY();
        if (across >= 0 && across < frame.width()) {
            if (vertical == -1) return Direction.UP;
            if (vertical == frame.height()) return Direction.DOWN;
        }
        if (vertical >= 0 && vertical < frame.height()) {
            if (across == -1) return alongX ? Direction.EAST : Direction.SOUTH;
            if (across == frame.width()) return alongX ? Direction.WEST : Direction.NORTH;
        }
        return null; // Corner cells do not have a face flush with the opening.
    }

    static Strip bridgeDepth(float travel, float film, float beyondCenter) {
        float from = 0.5f - travel * film;
        float to = 0.5f + travel * beyondCenter;
        return new Strip(Math.min(from, to), Math.max(from, to));
    }

    static PreviewTarget.Layer bridge(Minecraft client, CommandEncoder encoder, PortalOpening frame,
                                      List<InnerFace> faces, Vec3 origin, Strip strip) {
        if (faces.isEmpty() || !(client.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS)
                instanceof TextureAtlas atlas)) return null;
        var tile = atlas.getSprite(OBSIDIAN);
        if (tile == atlas.missingSprite()) return null;
        boolean alongX = frame.axis() == Direction.Axis.X;
        CardinalLighting lighting = frame.dimension().equals("minecraft:the_nether")
                ? CardinalLighting.NETHER : CardinalLighting.DEFAULT;
        // The detached terrain shader accepts the vanilla BLOCK layout only. A
        // host BufferBuilder can be extended by Iris mid-pass; never ask it to
        // reinterpret this procedural strip as shader-pack terrain.
        var format = ChunkSectionLayer.SOLID.vertexFormat();
        if (!DefaultVertexFormat.BLOCK.equals(format) || format.getVertexSize() != 28) return null;
        var data = MemoryUtil.memAlloc(Math.multiplyExact(faces.size(), 4 * format.getVertexSize()));
        try {
            for (var face : faces) {
                var block = face.block();
                var d = face.inward();
                int shade = Math.round(lighting.byFace(d) * 255);
                // The strip is clipped from the full cube face: UVs run in the
                // native direction over the original block, not over the sliver.
                for (int i = 0; i < 4; i++) {
                    boolean first = i == 1 || i == 2;
                    boolean second = i >= 2;
                    float x, y, z;
                    if (d.getAxis() == Direction.Axis.Y) {
                        x = alongX ? (first ? 1 : 0) : (second ? strip.minDepth() : strip.maxDepth());
                        z = alongX ? (second ? strip.minDepth() : strip.maxDepth()) : (first ? 0 : 1);
                        if (d == Direction.DOWN) {
                            if (alongX) x = 1 - x; else z = 1 - z;
                        }
                        y = d == Direction.UP ? 1 : 0;
                    } else {
                        float depth = switch (d) {
                            case EAST, NORTH -> first ? strip.minDepth() : strip.maxDepth();
                            default -> first ? strip.maxDepth() : strip.minDepth();
                        };
                        x = alongX ? (d == Direction.EAST ? 1 : 0) : depth;
                        z = alongX ? depth : (d == Direction.SOUTH ? 1 : 0);
                        y = second ? 1 : 0;
                    }
                    float u = switch (d) { case NORTH -> 1 - x; case WEST -> z; case EAST -> 1 - z; default -> x; };
                    float v = switch (d) { case UP -> z; case DOWN -> 1 - z; default -> 1 - y; };
                    data.putFloat((float) (block.getX() - origin.x) + x)
                            .putFloat((float) (block.getY() - origin.y) + y)
                            .putFloat((float) (block.getZ() - origin.z) + z)
                            .put((byte) shade).put((byte) shade).put((byte) shade).put((byte) 255)
                            .putFloat(tile.getU(u)).putFloat(tile.getV(v))
                            .putShort((short) (face.blockLight() << 4)).putShort((short) (face.skyLight() << 4));
                }
            }
            var vertices = encoder.transientMemory().uploadGpu(data.flip(), 16, GpuBuffer.USAGE_VERTEX);
            return new PreviewTarget.Layer(vertices, Math.multiplyExact(faces.size(), 6), 0, 0, 0, null, true);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    static void draw(Minecraft client, CommandEncoder encoder, RenderTarget target, PortalOpening frame,
                     List<BlockPos> faces, Vec3 origin, Matrix4f clip, Vector4f exitPlane, double normalOffset) {
        if (faces.isEmpty() || !(client.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS)
                instanceof TextureAtlas atlas)) return;
        var tile = atlas.getSprite(OBSIDIAN);
        if (tile == atlas.missingSprite()) return;
        boolean alongX = frame.axis() == Direction.Axis.X;
        PreviewDrops.drawAtlas(encoder, target, atlas, clip, exitPlane, faces.size() * 6, data -> {
            int offset = 0;
            for (var pos : faces) {
                float x = (float) (pos.getX() + (alongX ? 0 : 0.5 + normalOffset) - origin.x);
                float y = (float) (pos.getY() - origin.y);
                float z = (float) (pos.getZ() + (alongX ? 0.5 + normalOffset : 0) - origin.z);
                for (int vertex : TRIANGLES) {
                    boolean right = vertex == 1 || vertex == 2;
                    boolean top = vertex >= 2;
                    data.putFloat(offset, x + (alongX && right ? 1 : 0))
                            .putFloat(offset + 4, y + (top ? 1 : 0))
                            .putFloat(offset + 8, z + (!alongX && right ? 1 : 0))
                            .putFloat(offset + 12, right ? tile.getU1() : tile.getU0())
                            .putFloat(offset + 16, top ? tile.getV0() : tile.getV1());
                    offset += 20;
                }
            }
        });
        draws++;
    }
}
