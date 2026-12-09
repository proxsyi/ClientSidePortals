package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;

/** Caps only observed obsidian at the detached destination's clipped center plane. */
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
