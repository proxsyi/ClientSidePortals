package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.client.renderer.blockentity.state.ChestRenderState;
import net.minecraft.client.renderer.blockentity.state.ChestRenderState.ChestMaterialType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.entity.LidBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;

/** Records only native chest render state. Detached models hold their last observed pose, without ticking. */
final class PreviewChests {
    private static final int LIMIT = 16;

    private PreviewChests() {}

    static void record(Minecraft client, BlockEntity entity, CompoundTag marker, Vec3 eye) {
        if (!(entity instanceof LidBlockEntity)) return;
        var renderer = client.getBlockEntityRenderDispatcher().<BlockEntity, ChestRenderState>getRenderer(entity);
        // Minecraft selects renderer family, materials, and the combined double-chest lid.
        if (renderer == null || !ChestRenderer.class.isInstance(renderer)) return;
        var nativeState = renderer.createRenderState();
        renderer.extractRenderState(entity, nativeState, 1.0f, eye, null);
        if (nativeState.material == null || !Float.isFinite(nativeState.open)) return;
        var pose = new CompoundTag();
        pose.putString("material", nativeState.material.name());
        pose.putFloat("lid", Math.clamp(nativeState.open, 0, 1));
        marker.put("chestVisual", pose);
    }

    static Visual read(CompoundTag marker) {
        var pose = marker.getCompoundOrEmpty("chestVisual");
        var material = pose.getStringOr("material", "");
        for (var value : ChestMaterialType.values()) {
            if (value.name().equals(material)) {
                float lid = pose.getFloatOr("lid", 0);
                return new Visual(value, Float.isFinite(lid) ? Math.clamp(lid, 0, 1) : 0f);
            }
        }
        return null;
    }

    static List<Chest> capture(SnapshotRegion region) {
        var supported = new ArrayList<Chest>();
        for (var marker : region.decor().blockEntities()) {
            var visual = marker.chestVisual();
            if (visual == null && !marker.id().equals(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(BlockEntityTypes.CHEST))) continue;
            var type = BuiltInRegistries.BLOCK_ENTITY_TYPE.getOptional(marker.id()).orElse(null);
            var state = region.blockState(marker.position()).orElse(null);
            if (type == null || state == null || !type.isValid(state) || !state.hasProperty(ChestBlock.FACING)) continue;
            var shape = state.getOptionalValue(ChestBlock.TYPE).orElse(ChestType.SINGLE);
            if (visual == null) {
                // Original schemas only supported closed, ordinary single chests.
                if (!state.is(Blocks.CHEST) || shape != ChestType.SINGLE) continue;
                visual = new Visual(ChestMaterialType.REGULAR, 0);
            }
            supported.add(new Chest(marker.position(), state.getValue(ChestBlock.FACING), type, shape, visual,
                    shape == ChestType.SINGLE ? null : doubledNeighbor(region, marker.position(), state)));
        }
        return List.copyOf(supported);
    }

    private static BlockPos doubledNeighbor(SnapshotRegion region, BlockPos pos,
                                            BlockState state) {
        var otherPos = pos.relative(ChestBlock.getConnectedDirection(state));
        var other = region.blockState(otherPos).orElse(null);
        if (other == null || !other.is(state.getBlock()) || !other.hasProperty(ChestBlock.TYPE)
                || other.getValue(ChestBlock.TYPE) == ChestType.SINGLE
                || other.getValue(ChestBlock.FACING) != state.getValue(ChestBlock.FACING)
                || ChestBlock.getConnectedDirection(other) != ChestBlock.getConnectedDirection(state).getOpposite())
            return null;
        return otherPos;
    }

    static int draw(Minecraft client, CommandEncoder encoder, PreviewTarget target, List<Chest> chests,
                    Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f plane, SnapshotBlockLight light,
                    boolean netherLighting, SnapshotAtmosphere atmosphere) {
        if (chests.isEmpty() || light == null) return 0;
        var geometry = new NativePreviewProps.Geometry(client, true);
        var pose = new PoseStack();
        var camera = new CameraRenderState();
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
            var state = new ChestRenderState();
            state.blockEntityType = chest.type();
            state.blockPos = chest.position();
            state.type = chest.shape();
            state.facing = chest.facing();
            state.material = seasonal(chest.visual().material());
            state.open = chest.visual().lid();
            state.lightCoords = LightCoordsUtil.pack(channel(light, chest, LightLayer.BLOCK),
                    channel(light, chest, LightLayer.SKY));
            var renderer = client.getBlockEntityRenderDispatcher().<BlockEntity, ChestRenderState>getRenderer(state);
            if (renderer == null || !ChestRenderer.class.isInstance(renderer)) continue;
            pose.pushPose();
            pose.translate(center.add(-0.5, -0.5, -0.5));
            int before = geometry.quads;
            renderer.submit(state, pose, geometry, camera);
            pose.popPose();
            if (geometry.quads > before) visible++;
        }
        geometry.drawLitModels(encoder, target.target(), clip, plane, netherLighting, target.lightmap(client),
                eye, atmosphere, Math.max(16, client.options.getEffectiveRenderDistance() * 16f));
        return visible;
    }

    private static ChestMaterialType seasonal(ChestMaterialType material) {
        if (material != ChestMaterialType.REGULAR && material != ChestMaterialType.CHRISTMAS) return material;
        return ChestRenderer.xmasTextures() ? ChestMaterialType.CHRISTMAS : ChestMaterialType.REGULAR;
    }

    private static int channel(SnapshotBlockLight light, Chest chest, LightLayer channel) {
        int own = light.at(chest.position(), channel).orElse(0);
        return chest.neighbor() == null ? own : Math.max(own, light.at(chest.neighbor(), channel).orElse(0));
    }

    record Visual(ChestMaterialType material, float lid) {}
    record Chest(BlockPos position, Direction facing, BlockEntityType<?> type, ChestType shape, Visual visual,
                 BlockPos neighbor) {}
}
