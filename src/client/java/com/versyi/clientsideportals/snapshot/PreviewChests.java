package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.vertex.PoseStack;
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
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.LightLayer;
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

    static int draw(Minecraft client, CommandEncoder encoder, PreviewTarget target, List<Chest> chests,
                    Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f plane, SnapshotBlockLight light,
                    boolean netherLighting, SnapshotAtmosphere atmosphere) {
        if (chests.isEmpty() || light == null) return 0;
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

        var geometry = new NativePreviewProps.Geometry(client);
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
            var pos = chest.position;
            int packed = LightCoordsUtil.pack(light.at(pos, LightLayer.BLOCK).orElse(0),
                    light.at(pos, LightLayer.SKY).orElse(0));
            geometry.submitLitAtlasModel(closedModel, 0f, pose, atlas, sprite, packed);
            pose.popPose();
            visible++;
        }
        geometry.drawLitModels(encoder, target.target(), clip, plane, netherLighting, target.lightmap(client),
                eye, atmosphere, Math.max(16, client.options.getEffectiveRenderDistance() * 16f));
        return visible;
    }

    record Chest(BlockPos position, Direction facing) {}
}
