package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.object.chest.ChestModel;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.client.renderer.blockentity.state.ChestRenderState.ChestMaterialType;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;

/** Closed vanilla single-chest visuals. Never creates a block entity or loads its inventory. */
final class PreviewChests {
    private static final Identifier CHEST = Identifier.withDefaultNamespace("chest");
    private static final int LIMIT = 16;
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};
    private static EntityModelSet cachedModels;
    private static ChestModel closedModel;

    private PreviewChests() {}

    static List<Chest> capture(SnapshotRegion region) {
        var supported = new ArrayList<Chest>();
        for (var marker : region.decor().blockEntities()) {
            if (!CHEST.equals(marker.id())) continue;
            var state = region.blockState(marker.position()).orElse(null);
            if (state != null && state.is(Blocks.CHEST) && state.getValue(ChestBlock.TYPE) == ChestType.SINGLE)
                supported.add(new Chest(marker.position(), state.getValue(ChestBlock.FACING)));
        }
        return List.copyOf(supported);
    }

    static int draw(Minecraft client, CommandEncoder encoder, RenderTarget target, List<Chest> chests,
                    Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f plane) {
        if (chests.isEmpty()) return 0;
        var material = ChestRenderer.xmasTextures() ? ChestMaterialType.CHRISTMAS : ChestMaterialType.REGULAR;
        var id = Sheets.chooseSprite(material, ChestType.SINGLE);
        if (!(client.getTextureManager().getTexture(id.atlasLocation()) instanceof TextureAtlas atlas)) return 0;
        var sprite = atlas.getSprite(id.texture());
        if (sprite == atlas.missingSprite()) return 0;
        var models = client.getEntityModels();
        if (models != cachedModels) {
            closedModel = new ChestModel(models.bakeLayer(ChestRenderer.LAYERS.single()));
            closedModel.setupAnim(0f);
            cachedModels = models;
        }

        var vertices = new ChestVertices();
        var pose = new PoseStack();
        var project = new Vector4f();
        int visible = 0;
        for (var chest : chests) {
            if (visible == LIMIT) break;
            Vec3 center = Vec3.atCenterOf(chest.position).subtract(origin);
            if (center.distanceToSqr(eye) > 40 * 40) continue;
            project.set((float) center.x, (float) center.y, (float) center.z, 1);
            if (project.dot(plane) < -0.9f) continue;
            project.mul(clip);
            if (project.w <= -1 || Math.abs(project.x) > project.w * 1.2 + 2
                    || Math.abs(project.y) > project.w * 1.2 + 2) continue;
            pose.pushPose();
            pose.translate(center.add(-0.5, -0.5, -0.5));
            pose.mulPose(ChestRenderer.modelTransformation(chest.facing));
            closedModel.renderToBuffer(pose, vertices, 0, 0, -1);
            pose.popPose();
            visible++;
        }
        if (visible == 0 || vertices.data.isEmpty()) return 0;
        PreviewDrops.drawAtlas(encoder, target, atlas, clip, plane, vertices.data.size() / 4 * TRIANGLES.length, buffer -> {
            int offset = 0;
            for (int quad = 0; quad < vertices.data.size(); quad += 4) {
                for (int index : TRIANGLES) {
                    var v = vertices.data.get(quad + index);
                    buffer.putFloat(offset, v.x).putFloat(offset + 4, v.y).putFloat(offset + 8, v.z)
                            .putFloat(offset + 12, sprite.getU(v.u)).putFloat(offset + 16, sprite.getV(v.v));
                    offset += 20;
                }
            }
        });
        return visible;
    }

    record Chest(BlockPos position, Direction facing) {}
    private record Vertex(float x, float y, float z, float u, float v) {}

    private static final class ChestVertices implements VertexConsumer {
        final List<Vertex> data = new ArrayList<>();
        private float x, y, z;

        @Override public VertexConsumer addVertex(float x, float y, float z) {
            this.x = x; this.y = y; this.z = z;
            return this;
        }
        @Override public VertexConsumer setUv(float u, float v) { data.add(new Vertex(x, y, z, u, v)); return this; }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
        @Override public VertexConsumer setColor(int argb) { return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setUv3(float u, float v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
        @Override public VertexConsumer setLineWidth(float width) { return this; }
    }
}
