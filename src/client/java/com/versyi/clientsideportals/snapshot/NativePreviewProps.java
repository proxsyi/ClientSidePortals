package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.compat.iris.NativeArrivalPipelines;
import com.versyi.clientsideportals.config.PortalSettings;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.client.renderer.block.BlockModelResolver;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.state.BoatRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.ItemClusterRenderState;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.client.resources.model.sprite.SpriteId;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

/** Vanilla render-state transforms and models; submits geometry only into the detached target. */
final class NativePreviewProps {
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/snapshot_props");
    private static final RenderPipeline PIPELINE = RenderPipelines.register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/snapshot_props"))
            .withVertexShader(SHADER).withFragmentShader(SHADER)
            .withBindGroupLayout(BindGroupLayout.builder()
                    .withUniform("PropView", UniformType.UNIFORM_BUFFER)
                    .withUniform("PropTexture", UniformType.COMBINED_IMAGE_SAMPLER).build())
            .withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT)
            .withDepthStencilState(DepthStencilState.DEFAULT)
            .withCull(false).build());
    private static final Identifier BOAT_SHADER = Identifier.fromNamespaceAndPath("client_side_portals", "core/snapshot_boats");
    private static final VertexFormat BOAT_VERTICES = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
            .addAttribute("UV0", GpuFormat.RG32_FLOAT)
            .addAttribute("Normal", GpuFormat.RGB32_FLOAT).build();
    private static final RenderPipeline BOAT_PIPELINE = RenderPipelines.register(RenderPipeline.builder()
            .withLocation(Identifier.fromNamespaceAndPath("client_side_portals", "pipeline/snapshot_boats"))
            .withVertexShader(BOAT_SHADER).withFragmentShader(BOAT_SHADER)
            .withBindGroupLayout(BindGroupLayout.builder()
                    .withUniform("BoatView", UniformType.UNIFORM_BUFFER)
                    .withUniform("Lighting", UniformType.UNIFORM_BUFFER)
                    .withUniform("BoatTexture", UniformType.COMBINED_IMAGE_SAMPLER)
                    .withUniform("BoatLightmap", UniformType.COMBINED_IMAGE_SAMPLER).build())
            .withVertexBinding(0, BOAT_VERTICES)
            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
            .withColorTargetState(ColorTargetState.DEFAULT)
            .withDepthStencilState(DepthStencilState.DEFAULT)
            .withCull(false).build());
    // Match the two cardinal-light vectors in vanilla Lighting.updateLevel().
    private static final Vector3f BOAT_LIGHT_0 = new Vector3f(0.2f, 1f, -0.7f).normalize();
    private static final Vector3f BOAT_LIGHT_1 = new Vector3f(-0.2f, 1f, 0.7f).normalize();
    private static final Vector3f BOAT_NETHER_LIGHT_1 = new Vector3f(-0.2f, -1f, 0.7f).normalize();
    private static final int LIMIT = 48;
    private static final int MAX_QUADS = 8192;
    private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};

    private NativePreviewProps() {}
    // Client-thread cache: a prepared map texture is reused while the
    // observed colour array reference is unchanged (the observation cache
    // in LocalPreviewProps only replaces it when the saved data changed).
    private static final java.util.Map<net.minecraft.world.level.saveddata.maps.MapId, byte[]> MAP_PREPARED_COLORS =
            new java.util.HashMap<>();
    private static final java.util.Map<net.minecraft.world.level.saveddata.maps.MapId, Identifier> MAP_TEXTURES =
            new java.util.HashMap<>();
    static void register() {}

    static int draw(Minecraft client, CommandEncoder encoder, RenderTarget target, LocalPreviewProps.View props,
                    Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f plane) {
        return draw(client, encoder, target, props, origin, eye, clip, plane, false);
    }

    static int draw(Minecraft client, CommandEncoder encoder, RenderTarget target, LocalPreviewProps.View props,
                    Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f plane, boolean netherLighting) {
        return draw(client, encoder, target, props, origin, eye, clip, plane, netherLighting,
                client.gameRenderer.levelLightmap());
    }

    static int draw(Minecraft client, CommandEncoder encoder, RenderTarget target, LocalPreviewProps.View props,
                    Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f plane, boolean netherLighting, GpuTextureView lightmap) {
        return draw(client, encoder, target, props, origin, eye, clip, plane, netherLighting, lightmap, 0.0f, 0.0f);
    }

    static int draw(Minecraft client, CommandEncoder encoder, RenderTarget target, LocalPreviewProps.View props,
                    Vec3 origin, Vec3 eye, Matrix4f clip, Vector4f plane, boolean netherLighting, GpuTextureView lightmap,
                    float cameraYaw, float cameraPitch) {
        if (!PortalSettings.nativeEntityPreviews()) return 0;
        if (props == null || props.items().isEmpty() && props.boats().isEmpty()
                && props.fallingBlocks().isEmpty() && props.primedTnts().isEmpty()
                && props.paintings().isEmpty() && props.experienceOrbs().isEmpty()
                && props.lightnings().isEmpty() && props.generic().isEmpty()) return 0;
        var output = new Geometry(client, true);
        var pose = new PoseStack();
        var camera = new CameraRenderState();
        camera.yRot = cameraYaw;
        camera.xRot = cameraPitch;
        // Camera-facing renderers (fireworks) rotate by camera.orientation;
        // use the CENTER-equivalent camera quaternion for the detached eye.
        float camDeg = 0.017453292f;
        camera.orientation = new org.joml.Quaternionf().rotationYXZ(
                -camDeg * (cameraYaw - 180.0f), -camDeg * cameraPitch, 0);
        int rendered = 0;
        for (var item : props.items()) {
            if (rendered == LIMIT) break;
            var pos = item.position().subtract(origin);
            if (item.stack().isEmpty() || !visible(pos, eye, clip, plane, 0.6f)) continue;
            var state = new ItemEntityRenderState();
            state.entityType = EntityTypes.ITEM;
            state.lightCoords = item.packedLight();
            state.ageInTicks = props.itemAge(item);
            state.bobOffset = item.bobOffset();
            state.count = ItemClusterRenderState.getRenderedAmount(item.stack().getCount());
            state.seed = ItemClusterRenderState.getSeedForItemStack(item.stack());
            state.outlineColor = EntityRenderState.NO_OUTLINE;
            client.getItemModelResolver().updateForTopItem(state.item, item.stack(), ItemDisplayContext.GROUND,
                    null, null, item.entityId());
            pose.pushPose();
            pose.translate(pos);
            var before = output.quads;
            client.getEntityRenderDispatcher().getRenderer(state).submit(state, pose, output, camera);
            pose.popPose();
            if (output.quads > before) rendered++;
        }
        for (var boat : props.boats()) {
            if (rendered == LIMIT) break;
            var pos = boat.position().subtract(origin);
            if (!visible(pos, eye, clip, plane, 1.6f)) continue;
            var state = new BoatRenderState();
            state.entityType = boat.type();
            state.lightCoords = boat.packedLight();
            state.ageInTicks = boat.age();
            state.yRot = boat.yaw();
            state.hurtTime = boat.hurtTime();
            state.hurtDir = boat.hurtDir();
            state.damageTime = boat.damage();
            state.bubbleAngle = boat.bubbleAngle();
            state.rowingTimeLeft = boat.rowingLeft();
            state.rowingTimeRight = boat.rowingRight();
            state.isUnderWater = boat.underwater();
            state.outlineColor = EntityRenderState.NO_OUTLINE;
            pose.pushPose();
            pose.translate(pos);
            var before = output.quads;
            client.getEntityRenderDispatcher().getRenderer(state).submit(state, pose, output, camera);
            pose.popPose();
            if (output.quads > before) rendered++;
        }
        for (var falling : props.fallingBlocks()) {
            if (rendered == LIMIT) break;
            var pos = falling.position().subtract(origin);
            if (!visible(pos, eye, clip, plane, 0.8f)) continue;
            if (output.addFallingBlock(falling, pos)) rendered++;
        }
        for (var tnt : props.primedTnts()) {
            if (rendered == LIMIT) break;
            var pos = tnt.position().subtract(origin);
            if (!visible(pos, eye, clip, plane, 0.8f)) continue;
            if (output.addPrimedTnt(tnt, pos)) rendered++;
        }
        for (var painting : props.paintings()) {
            if (rendered == LIMIT) break;
            var pos = painting.position().subtract(origin);
            float radius = 0.5f + Math.max(painting.variant().width(), painting.variant().height()) * 0.5f;
            if (!visible(pos, eye, clip, plane, radius)) continue;
            // PaintingRenderer's per-cell custom geometry wedges the detached
            // Metal queue (its readback fence never completes), so append the
            // bytecode-verified front/back quads into the byTexture batch the
            // same way framed-map decorations do.
            var before = output.quads;
            if (output.addPainting(painting, pos)) rendered++;
            if (output.quads == before) continue;
        }
        for (var bolt : props.lightnings()) {
            if (rendered == LIMIT) break;
            var pos = bolt.position().subtract(origin);
            if (!visible(pos, eye, clip, plane, 48.0f)) continue;
            if (output.addLightning(bolt, pos)) rendered++;
        }
        for (var orb : props.experienceOrbs()) {
            if (rendered == LIMIT) break;
            var pos = orb.position().subtract(origin);
            if (!visible(pos, eye, clip, plane, 0.6f)) continue;
            if (output.addExperienceOrb(orb, pos, cameraYaw, cameraPitch)) rendered++;
        }
        // Generic path: any entity not handled above (every current and future
        // mob, decoration, projectile-visual or vehicle) renders through a
        // disposable, never-ticking, never-added "shadow" instance of its own
        // vanilla EntityType, restored with its own synced data via the same
        // mechanism Minecraft's own networking layer uses to sync any entity -
        // then drawn with that entity's own real, unmodified vanilla renderer.
        // No per-species branch is added here as new content ships.
        for (var generic : props.generic()) {
            if (rendered == LIMIT) break;
            var pos = generic.position().subtract(origin);
            if (!visible(pos, eye, clip, plane, 2.0f)) continue;
            Entity shadow;
            try {
                shadow = generic.type().create(client.level, net.minecraft.world.entity.EntitySpawnReason.LOAD);
                if (shadow == null) continue;
            } catch (RuntimeException unsupported) { continue; }
            shadow.setPos(pos);
            // Vanilla's LivingEntityRenderer.extractRenderState (via
            // ItemModelResolver.updateForLiving) reads entity.getId(), which
            // throws for a never-added entity until an ID is assigned. The
            // captured network ID is restored exactly as the real client
            // would, so extractRenderState runs unmodified for every living
            // entity type - no per-species branch needed.
            shadow.setId(generic.id());
            shadow.setYRot(generic.yaw());
            shadow.setXRot(generic.pitch());
            shadow.setOldPosAndRot();
            shadow.tickCount = generic.age();
            shadow.setPose(generic.pose());
            try {
                shadow.getEntityData().assignValues(generic.syncedValues());
            } catch (RuntimeException unsupported) { continue; }
            if (shadow instanceof net.minecraft.world.entity.LivingEntity living) {
                living.yBodyRot = generic.bodyRot();
                living.yBodyRotO = generic.bodyRot();
                walkAnimation(living.walkAnimation, generic.walkPos(), generic.walkSpeed());
            }
            // Display entities build their renderer-facing sub-state only in
            // tick() (Display.tick -> createFreshRenderState ->
            // updateRenderSubState), which a never-ticking shadow never runs -
            // so renderState()/the block sub-model stay null/empty and the
            // real renderer submits nothing. Running that same refresh here,
            // on the shadow only, via Display's own protected methods is the
            // generic equivalent for block/item/text displays (and any future
            // Display subtype) with no per-species branch.
            if (shadow instanceof net.minecraft.world.entity.Display) {
                try {
                    var fresh = DisplayCreateFresh == null ? null : DisplayCreateFresh.invoke(shadow);
                    if (fresh != null && DisplayRenderStateField != null) DisplayRenderStateField.set(shadow, fresh);
                    if (DisplayUpdateSubState != null) DisplayUpdateSubState.invoke(shadow, false, 0.0f);
                } catch (ReflectiveOperationException ignored) { /* best-effort: renderer submits nothing */ }
            }
            EntityRenderState state;
            net.minecraft.client.renderer.entity.EntityRenderer<Entity, EntityRenderState> renderer;
            try {
                @SuppressWarnings("unchecked")
                var typed = (net.minecraft.client.renderer.entity.EntityRenderer<Entity, EntityRenderState>)
                        client.getEntityRenderDispatcher().getRenderer(shadow);
                renderer = typed;
                state = renderer.createRenderState(shadow, 1f);
            } catch (RuntimeException unsupported) {
                continue;
            }
            state.lightCoords = generic.packedLight();
            state.nameTag = null;
            state.scoreText = null;
            state.leashStates = null;
            state.shadowPieces.clear();
            state.displayFireAnimation = false;
            state.outlineColor = EntityRenderState.NO_OUTLINE;
            // Framed maps use the same per-cell custom-geometry pattern as
            // paintings, proven unsafe in this detached pass (see addPainting);
            // detect any MapId-typed field generically, suppress vanilla's own
            // attempt before submit, and append the map quad afterward through
            // the bytecode-verified, proven-safe addFramedMap path instead.
            net.minecraft.world.level.saveddata.maps.MapId framedMapId = null;
            java.lang.reflect.Field mapIdField = null;
            for (var field : state.getClass().getFields()) {
                if (field.getType() == net.minecraft.world.level.saveddata.maps.MapId.class) { mapIdField = field; break; }
            }
            if (mapIdField != null) {
                try {
                    framedMapId = (net.minecraft.world.level.saveddata.maps.MapId) mapIdField.get(state);
                    if (framedMapId != null) mapIdField.set(state, null);
                } catch (ReflectiveOperationException ignored) { framedMapId = null; }
            }
            // With Fabric Renderer API active, the framed map is consumed by
            // the mesh submit path and the extracted MapId field can come
            // back null even though the shadow's item carries the map. Fall
            // back to the shadow's own item: any entity whose held item
            // stack carries a MAP_ID component is in the same situation -
            // technique detection, not a species branch.
            if (framedMapId == null && shadow instanceof net.minecraft.world.entity.decoration.ItemFrame frameEntity) {
                framedMapId = frameEntity.getItem().get(net.minecraft.core.component.DataComponents.MAP_ID);
            }
            // The destination dimension's map data never rides entity sync
            // (nor a map packet to a player in another dimension), so the
            // captured colors/decorations are installed on the client level
            // for this draw; addFramedMap then reads them through the same
            // vanilla getMapData path a real framed map would use.
            if (generic.map() != null && client.level != null) {
                try {
                    var captured = net.minecraft.world.level.saveddata.maps.MapItemSavedData.createFresh(
                            0, 0, (byte) 0, false, true, client.level.dimension());
                    System.arraycopy(generic.map().colors(), 0, captured.colors, 0,
                            Math.min(generic.map().colors().length, captured.colors.length));
                    for (var decoration : generic.map().decorations()) {
                        captured.addClientSideDecorations(java.util.List.of(decoration));
                    }
                    client.level.overrideMapData(generic.map().id(), captured);
                } catch (RuntimeException ignored) { /* best-effort: framed map draws without it */ }
            }
            pose.pushPose();
            pose.translate(pos);
            var before = output.quads;
            var meshBefore = output.blockModelMeshSubmits;
            try {
                renderer.submit(state, pose, output, camera);
            } catch (RuntimeException unsupported) {
                pose.popPose();
                continue;
            }
            // Attached block-model supplement: fires only when this entity's
            // primary submit did not route any block model through the FRAPI
            // mesh path (snapshot unchanged). A renderer whose submit emits
            // model geometry but never calls BlockModelRenderState.submit
            // (minecart display block) still gets its attached block drawn;
            // one whose submit does route it (block display body) is not
            // double-drawn. Detected generically by the render state's own
            // BlockModelRenderState field, not by species.
            if (output.blockModelMeshSubmits == meshBefore && output.addAttachedBlockModels(state, pose)) rendered++;
            if (framedMapId != null && shadow instanceof net.minecraft.world.entity.decoration.ItemFrame frame
                    && output.addFramedMap(framedMapId, pos, frame.getDirection(), frame.getRotation(), generic.packedLight())) {
                rendered++;
            }
            pose.popPose();
            if (output.quads > before) rendered++;
        }
        output.draw(encoder, target, clip, plane);
        output.drawBoats(encoder, target, clip, plane, netherLighting, lightmap);
        return rendered;
    }

    private static net.minecraft.world.entity.Display.RenderState displayRenderState(
            org.joml.Vector3f translation, org.joml.Quaternionf leftRotation, org.joml.Vector3f scale,
            org.joml.Quaternionf rightRotation, net.minecraft.world.entity.Display.BillboardConstraints billboard,
            int brightnessOverride, float shadowRadius, float shadowStrength, int glowColorOverride) {
        return new net.minecraft.world.entity.Display.RenderState(
                net.minecraft.world.entity.Display.GenericInterpolator.constant(
                        new com.mojang.math.Transformation(new org.joml.Vector3f(translation),
                                new org.joml.Quaternionf(leftRotation), new org.joml.Vector3f(scale),
                                new org.joml.Quaternionf(rightRotation))),
                billboard, brightnessOverride,
                net.minecraft.world.entity.Display.FloatInterpolator.constant(shadowRadius),
                net.minecraft.world.entity.Display.FloatInterpolator.constant(shadowStrength),
                glowColorOverride);
    }


    // WalkAnimationState's position/speed fields have no public setter (only
    // the no-op-safe update()/setSpeed() mutators); reflection restores the
    // exact observed values onto the shadow entity generically, for any
    // LivingEntity subtype, the same way DISPLAY_CREATE_TRANSFORMATION above
    // reaches a package-private vanilla accessor.
    private static final java.lang.reflect.Field WALK_ANIM_POSITION = walkAnimField("position");
    private static final java.lang.reflect.Field WALK_ANIM_SPEED = walkAnimField("speed");

    // Display's render-state refresh hooks are protected/private on the
    // Display base class (same pattern as LocalPreviewProps'
    // DISPLAY_CREATE_TRANSFORMATION); resolved once, best-effort.
    private static final java.lang.reflect.Method DisplayCreateFresh = displayMethod("createFreshRenderState");
    private static final java.lang.reflect.Method DisplayUpdateSubState = displayMethod("updateRenderSubState", boolean.class, float.class);
    private static final java.lang.reflect.Field DisplayRenderStateField = displayField("renderState");

    private static java.lang.reflect.Method displayMethod(String name, Class<?>... params) {
        try {
            var method = net.minecraft.world.entity.Display.class.getDeclaredMethod(name, params);
            method.setAccessible(true);
            return method;
        } catch (ReflectiveOperationException failure) {
            return null;
        }
    }

    private static java.lang.reflect.Field displayField(String name) {
        try {
            var field = net.minecraft.world.entity.Display.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException failure) {
            return null;
        }
    }

    private static java.lang.reflect.Field walkAnimField(String name) {
        try {
            var field = net.minecraft.world.entity.WalkAnimationState.class.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("WalkAnimationState." + name + " unavailable", failure);
        }
    }

    private static void walkAnimation(net.minecraft.world.entity.WalkAnimationState state, float position, float speed) {
        try {
            WALK_ANIM_POSITION.setFloat(state, position);
            WALK_ANIM_SPEED.setFloat(state, speed);
        } catch (ReflectiveOperationException ignored) { /* best-effort: animation pose only */ }
    }

    static boolean visible(Vec3 pos, Vec3 eye, Matrix4f clip, Vector4f plane, float margin) {
        if (pos.distanceToSqr(eye) > 40 * 40) return false;
        var point = new Vector4f((float) pos.x, (float) pos.y, (float) pos.z, 1);
        if (point.dot(plane) < -margin) return false;
        point.mul(clip);
        return point.w > -margin && Math.abs(point.x) < point.w * 1.3f + margin
                && Math.abs(point.y) < point.w * 1.3f + margin;
    }

    // Keep the detached view independent of the source world's dynamic lightmap.
    private static int shaded(int argb, int light) {
        float brightness = 0.26f + 0.74f * Math.max(LightCoordsUtil.block(light), LightCoordsUtil.sky(light)) / 15f;
        return argb & 0xff000000 | (int) (((argb >>> 16) & 255) * brightness) << 16
                | (int) (((argb >>> 8) & 255) * brightness) << 8 | (int) ((argb & 255) * brightness);
    }

    private record Vertex(float x, float y, float z, float u, float v, int argb) {}
    private record BoatVertex(float x, float y, float z, float u, float v, float nx, float ny, float nz) {}
    private record RenderTexture(GpuTextureView view, GpuSampler sampler) {}
    private record BoatMaterial(Identifier texture, RenderTexture resolved, int packedLight) {
        BoatMaterial(Identifier texture, int packedLight) { this(texture, null, packedLight); }
        BoatMaterial(RenderTexture texture, int packedLight) { this(null, texture, packedLight); }
    }
    private record BoatDraw(GpuTextureView texture, GpuSampler sampler, GpuBufferSlice vertices,
                            GpuBufferSlice view, int count) {}

    static final class Geometry extends SubmitNodeStorage
            implements net.fabricmc.fabric.api.client.renderer.v1.render.FabricOrderedSubmitNodeCollector {
        final Minecraft client;
        final LinkedHashMap<Identifier, List<Vertex>> byTexture = new LinkedHashMap<>();
        final LinkedHashMap<BoatMaterial, List<BoatVertex>> boats = new LinkedHashMap<>();
        final IdentityHashMap<RenderType, Optional<RenderTexture>> typedTextures = new IdentityHashMap<>();
        int quads;
        int modelQuads;
        int customQuads;
        // Incremented whenever the FRAPI mesh block-model path materializes
        // quads for an entity during its primary submit. The generic loop
        // snapshots this per entity: if a renderer's submit produced model
        // geometry but never routed an attached block model (its submit
        // simply doesn't call BlockModelRenderState.submit), the snapshot
        // is unchanged and the attached-block supplement still fires;
        // if the mesh path carried it, the supplement must not double-draw.
        int blockModelMeshSubmits;
        private final boolean anyTexturedModel;

        Geometry(Minecraft client) { this(client, false); }

        Geometry(Minecraft client, boolean anyTexturedModel) {
            this.client = client;
            this.anyTexturedModel = anyTexturedModel;
        }

        @Override
        public void submitItem(PoseStack pose, ItemDisplayContext context, int light, int overlay, int outline,
                               int[] tints, ItemQuads quads, ItemStackRenderState.FoilType foil) {
            var transformed = new Vector3f();
            for (var quad : quads.all()) {
                if (this.quads == MAX_QUADS) break;
                var material = quad.materialInfo();
                var sprite = material.sprite();
                var texture = sprite.atlasLocation();
                if (sprite.isAnimated() && client.getTextureManager().getTexture(texture) instanceof TextureAtlas atlas)
                    atlas.getSprite(sprite.contents().name());
                int index = material.tintIndex();
                int tint = index >= 0 && index < tints.length ? tints[index] : -1;
                tint = shaded(tint, LightCoordsUtil.withBlock(light,
                        Math.max(LightCoordsUtil.block(light), material.lightEmission())));
                var vertices = byTexture.computeIfAbsent(texture, ignored -> new ArrayList<>());
                for (int corner = 0; corner < 4; corner++) {
                    pose.last().pose().transformPosition(quad.position(corner), transformed);
                    long uv = quad.packedUV(corner);
                    vertices.add(new Vertex(transformed.x, transformed.y, transformed.z,
                            UVPair.unpackU(uv), UVPair.unpackV(uv), tint));
                }
                this.quads++;
            }
        }

        // Block-model submits (minecart display blocks, item-frame bodies) arrive
        // here, not via submitModel. Capture SOLID-layer quads through the same
        // textured path as items; non-solid layers stay dropped (falling-block
        // precedent) rather than overdrawing through the opaque pipeline.
        @Override
        public void submitBlockModel(PoseStack pose, RenderType type, List<BlockStateModelPart> parts,
                                     int[] tints, int light, int overlay, int outline) {
            var transformed = new Vector3f();
            if (parts == null) return;
            for (var part : parts) {
                for (var direction : Direction.values()) appendBlockModelQuads(pose, transformed,
                        part.getQuads(direction), tints, light);
                appendBlockModelQuads(pose, transformed, part.getQuads(null), tints, light);
            }
        }

        // Fabric Renderer API rewrites block-model submission: in this
        // environment BlockModelRenderState.submit routes the model as a
        // FRAPI Mesh through this overload (the interface is mixed into
        // SubmitNodeCollector at runtime) and the vanilla parts list stays
        // empty, so the 7-arg overload above receives nothing. Materialize
        // mesh quads here through exactly the same solid-layer textured
        // path as the vanilla parts variant - technique-based, no
        // per-entity or per-block branching.
        @Override
        public void submitBlockModel(PoseStack pose,
                                     java.util.function.Function<ChunkSectionLayer, RenderType> layerType,
                                     boolean translucent, List<BlockStateModelPart> parts,
                                     net.fabricmc.fabric.api.client.renderer.v1.mesh.Mesh mesh,
                                     int[] tints, int light, int overlay, int outline) {
            if (mesh == null || mesh.size() == 0) {
                submitBlockModel(pose, layerType.apply(ChunkSectionLayer.SOLID), parts, tints, light, overlay, outline);
                return;
            }
            var transformed = new Vector3f();
            mesh.forEach(quad -> {
                if (this.quads >= MAX_QUADS || quad.chunkLayer() != ChunkSectionLayer.SOLID) return;
                var vertices = byTexture.computeIfAbsent(quad.atlas().getTextureLocation(),
                        ignored -> new ArrayList<>());
                int tintIndex = quad.tintIndex();
                int tint = tints != null && tintIndex >= 0 && tintIndex < tints.length ? tints[tintIndex] : -1;
                int effectiveLight = LightCoordsUtil.withBlock(light,
                        Math.max(LightCoordsUtil.block(light), LightCoordsUtil.block(quad.lightmap(0))));
                int argb = shaded(quad.color(0) & tint, effectiveLight);
                for (int corner = 0; corner < 4; corner++) {
                    pose.last().pose().transformPosition(quad.copyPos(corner, transformed), transformed);
                    vertices.add(new Vertex(transformed.x, transformed.y, transformed.z,
                            quad.u(corner), quad.v(corner), argb));
                }
                this.quads++;
            });
            blockModelMeshSubmits++;
            if (parts != null && !parts.isEmpty()) {
                submitBlockModel(pose, layerType.apply(ChunkSectionLayer.SOLID), parts, tints, light, overlay, outline);
            }
        }

        private void appendBlockModelQuads(PoseStack pose, Vector3f transformed, List<BakedQuad> quads,
                                           int[] tints, int light) {
            for (var quad : quads) {
                if (this.quads == MAX_QUADS) break;
                var material = quad.materialInfo();
                if (material.layer() != ChunkSectionLayer.SOLID) continue;
                var sprite = material.sprite();
                var texture = sprite.atlasLocation();
                if (sprite.isAnimated() && client.getTextureManager().getTexture(texture) instanceof TextureAtlas atlas)
                    atlas.getSprite(sprite.contents().name());
                int index = material.tintIndex();
                int tint = tints != null && index >= 0 && index < tints.length ? tints[index] : -1;
                tint = shaded(tint, LightCoordsUtil.withBlock(light,
                        Math.max(LightCoordsUtil.block(light), material.lightEmission())));
                var vertices = byTexture.computeIfAbsent(texture, ignored -> new ArrayList<>());
                for (int corner = 0; corner < 4; corner++) {
                    pose.last().pose().transformPosition(quad.position(corner), transformed);
                    long uv = quad.packedUV(corner);
                    vertices.add(new Vertex(transformed.x, transformed.y, transformed.z,
                            UVPair.unpackU(uv), UVPair.unpackV(uv), tint));
                }
                this.quads++;
            }
        }

        @Override
        public <S> void submitModel(Model<? super S> model, S state, PoseStack pose, Identifier texture,
                                    int light, int overlay, int outline) {
            if (quads >= MAX_QUADS || !anyTexturedModel) return;
            addModel(model, state, pose, new BoatMaterial(texture, light), light, overlay, -1, null);
        }

        @Override
        public <S> void submitModel(Model<? super S> model, S state, PoseStack pose, RenderType type,
                                    int light, int overlay, int color, UvMapping mapping, int outline) {
            if (!anyTexturedModel || color != -1 || quads >= MAX_QUADS) return;
            material(type).ifPresent(texture -> addModel(model, state, pose, new BoatMaterial(texture, light),
                    light, overlay, color, mapping));
        }

        @Override
        public <S> void submitModel(Model<S> model, S state, PoseStack pose, int light, int overlay, int color,
                                    SpriteId id, SpriteGetter lookup, int outline) {
            if (!anyTexturedModel || color != -1 || quads >= MAX_QUADS
                    || !(client.getTextureManager().getTexture(id.atlasLocation()) instanceof TextureAtlas atlas)) return;
            var sprite = lookup.get(id);
            if (sprite == null || sprite == atlas.missingSprite()) return;
            var texture = new RenderTexture(atlas.getTextureView(), atlas.getSampler());
            addModel(model, state, pose, new BoatMaterial(texture, light), light, overlay, color, sprite);
        }

        private <S> void addModel(Model<? super S> model, S state, PoseStack pose, BoatMaterial material,
                                  int light, int overlay, int color, UvMapping mapping) {
            var sampler = new BoatVertices((MAX_QUADS - quads) * 4);
            model.setupAnim(state);
            try {
                model.renderToBuffer(pose, mapping == null ? sampler : mapping.wrap(sampler), light, overlay, color);
            } finally {
                model.resetPose();
            }
            modelQuads += appendGeometry(material, sampler);
        }

        @Override
        public void submitCustomGeometry(PoseStack pose, RenderType type, CustomGeometryRenderer renderer) {
            if (!anyTexturedModel || quads >= MAX_QUADS) return;
            material(type).ifPresent(texture -> {
                var sampler = new BoatVertices((MAX_QUADS - quads) * 4);
                renderer.render(pose.last(), sampler);
                if (sampler.uniformWhite && sampler.light >= 0) {
                    int added = appendGeometry(new BoatMaterial(texture, sampler.light), sampler);
                    customQuads += added;
                    modelQuads += added;
                }
            });
        }

        boolean addFallingBlock(LocalPreviewProps.FallingBlock falling, Vec3 position) {
            BlockState state = falling.state();
            if (state.getRenderShape() != RenderShape.MODEL) return false;
            var model = client.getModelManager().getBlockStateModelSet().get(state);
            var parts = new ArrayList<BlockStateModelPart>();
            model.collectParts(RandomSource.create(falling.startPos().asLong()), parts);
            if (parts.isEmpty() || !supportedFallingBlock(parts)) return false;

            var pose = new PoseStack();
            pose.translate(position);
            pose.translate(-0.5, 0, -0.5);
            int before = quads;
            for (var part : parts) {
                for (var direction : Direction.values())
                    appendFallingBlockQuads(pose, part.getQuads(direction), falling.packedLight());
                appendFallingBlockQuads(pose, part.getQuads(null), falling.packedLight());
            }
            return quads > before;
        }

        /**
         * Appends any block-model layer attached to an entity's primary model
         * (enderman carried block, minecart display block, block-display's
         * own body) that the FRAAPI collector in this detached pass cannot
         * carry through the normal submit path (same limitation as item-frame
         * bodies, worked around via the solid-layer textured path above).
         * Detected generically by the render state's own BlockModelRenderState
         * -typed field, not by entity species: it already carries its own
         * correct relative transform (set up during createRenderState), so no
         * per-species offset math is needed - a future entity with a similar
         * attached block layer is covered the same way, automatically.
         */
        boolean addAttachedBlockModels(EntityRenderState state, PoseStack pose) {
            boolean drew = false;
            for (var field : state.getClass().getFields()) {
                if (field.getType() != net.minecraft.client.renderer.block.BlockModelRenderState.class) continue;
                try {
                    var model = (net.minecraft.client.renderer.block.BlockModelRenderState) field.get(state);
                    if (model == null || model.isEmpty()) continue;
                    int before = quads;
                    model.submit(pose, this, state.lightCoords, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY,
                            EntityRenderState.NO_OUTLINE);
                    if (quads > before) drew = true;
                } catch (ReflectiveOperationException | RuntimeException ignored) { /* best-effort */ }
            }
            return drew;
        }

        boolean addFramedMap(net.minecraft.world.level.saveddata.maps.MapId mapId, Vec3 pos,
                            net.minecraft.core.Direction direction, int rotation, int packedLight) {
            if (quads >= MAX_QUADS) return false;
            var data = client.level.getMapData(mapId);
            if (data == null) return false;
            Identifier texture = MAP_TEXTURES.get(mapId);
            if (texture == null || MAP_PREPARED_COLORS.get(mapId) != data.colors) {
                texture = client.getMapTextureManager().prepareMapTexture(mapId, data);
                MAP_PREPARED_COLORS.put(mapId, data.colors);
                MAP_TEXTURES.put(mapId, texture);
                if (MAP_TEXTURES.size() > 64) {
                    MAP_TEXTURES.clear();
                    MAP_PREPARED_COLORS.clear();
                }
            }
            // Vanilla ItemFrameRenderer map pose (bytecode-verified): frame
            // orientation from direction, 0.4375 out, rotation ZP steps plus
            // 180 flip, then 1/128 scale and (-64,-64,-1) offset into
            // MapRenderer's quad space.
            var pose = new PoseStack();
            pose.translate(pos);
            var dir = direction;
            pose.translate(dir.getStepX() * 0.46875, dir.getStepY() * 0.46875, dir.getStepZ() * 0.46875);
            float xRot;
            float yRot;
            if (dir.getAxis().isHorizontal()) {
                xRot = 0.0f;
                yRot = 180.0f - dir.toYRot();
            } else {
                xRot = -90.0f * dir.getAxisDirection().getStep();
                yRot = 180.0f;
            }
            pose.rotateDegrees(Axis.XP, xRot);
            pose.rotateDegrees(Axis.YP, yRot);
            pose.translate(0.0f, 0.0f, 0.4375f);
            pose.rotateDegrees(Axis.ZP, (rotation % 4) * 90.0f);
            pose.rotateDegrees(Axis.ZP, 180.0f);
            pose.scale(0.0078125f, 0.0078125f, 0.0078125f);
            pose.translate(-64.0f, -64.0f, -1.0f);
            int before = quads;
            var transformed = new Vector3f();
            int tint = shaded(-1, packedLight);
            var vertices = byTexture.computeIfAbsent(texture, ignored -> new ArrayList<>());
            // Vanilla MapRenderer quad order/UVs: (0,128)(128,128)(128,0)(0,0).
            float[][] corners = {{0.0f, 128.0f, 0.0f, 1.0f}, {128.0f, 128.0f, 1.0f, 1.0f},
                    {128.0f, 0.0f, 1.0f, 0.0f}, {0.0f, 0.0f, 0.0f, 0.0f}};
            for (var corner : corners) {
                pose.last().pose().transformPosition(new Vector3f(corner[0], corner[1], -0.01f), transformed);
                vertices.add(new Vertex(transformed.x, transformed.y, transformed.z, corner[2], corner[3], tint));
            }
            quads++;
            // Vanilla MapRenderer decorations (bytecode-verified): per
            // decoration, translate (x/2+64, y/2+64, -0.02), rotate ZP
            // rot*360/16, scale (4,4,3), translate (-0.125, 0.125, 0),
            // then the unit sprite quad at z=-index*0.001. Only decorations
            // flagged renderOnFrame draw on a frame; name labels are not
            // observed (Components stay server-side).
            int decorationIndex = 0;
            for (var decoration : data.getDecorations()) {
                if (!decoration.renderOnFrame() || quads >= MAX_QUADS) continue;
                var sprite = client.getAtlasManager()
                        .getAtlasOrThrow(net.minecraft.data.AtlasIds.MAP_DECORATIONS)
                        .getSprite(decoration.getSpriteLocation());
                if (sprite == null) continue;
                var spriteVertices = byTexture.computeIfAbsent(sprite.atlasLocation(), ignored -> new ArrayList<>());
                pose.pushPose();
                pose.translate(decoration.x() / 2.0f + 64.0f, decoration.y() / 2.0f + 64.0f, -0.02f);
                pose.rotateDegrees(Axis.ZP, decoration.rot() * 360.0f / 16.0f);
                pose.scale(4.0f, 4.0f, 3.0f);
                pose.translate(-0.125f, 0.125f, 0.0f);
                float z = decorationIndex * -0.001f;
                float[][] quad = {{-1.0f, -1.0f, sprite.getU0(), sprite.getV0()},
                        {1.0f, 1.0f, sprite.getU1(), sprite.getV0()},
                        {1.0f, -1.0f, sprite.getU1(), sprite.getV1()},
                        {-1.0f, -1.0f, sprite.getU0(), sprite.getV1()}};
                for (var corner : quad) {
                    pose.last().pose().transformPosition(new Vector3f(corner[0], corner[1], z), transformed);
                    spriteVertices.add(new Vertex(transformed.x, transformed.y, transformed.z, corner[2], corner[3], tint));
                }
                pose.popPose();
                quads++;
                decorationIndex++;
            }
            return quads > before;
        }


        boolean addLightning(LocalPreviewProps.Lightning bolt, Vec3 pos) {
            if (quads + 208 > MAX_QUADS) return false;
            // Vanilla LightningBoltRenderer (bytecode-verified): seeded
            // random walk over 8 segments, 4 cross layers, main bolt plus
            // 2 branches, 4 planes per segment, unlit (0.45, 0.45, 0.5, 0.3).
            // The custom-geometry submit cannot be captured (colored,
            // texture-less), so the segment math is replicated into the
            // byTexture batch over a 1x1 white texture.
            float[] xs = new float[8];
            float[] zs = new float[8];
            float accX = 0.0f;
            float accZ = 0.0f;
            var walk = net.minecraft.util.RandomSource.createThreadLocalInstance(bolt.seed());
            for (int i = 7; i >= 0; i--) {
                xs[i] = accX;
                zs[i] = accZ;
                accX += walk.nextInt(11) - 5;
                accZ += walk.nextInt(11) - 5;
            }
            float endX = accX;
            float endZ = accZ;
            // Vanilla alpha is 0.3 (translucent pipeline); the detached
            // props pipeline is alpha-cutout (discards < 0.5), so keep the
            // vanilla RGB and raise only the alpha byte — translucency is
            // the documented divergence, like painting's single-light pass.
            int tint = (255 << 24) | (114 << 16) | (114 << 8) | 127;
            var vertices = byTexture.computeIfAbsent(
                    Identifier.fromNamespaceAndPath("client_side_portals", "textures/misc/white.png"),
                    ignored -> new ArrayList<>());
            var transformed = new Vector3f();
            int before = quads;
            for (int layer = 0; layer < 4; layer++) {
                var rand = net.minecraft.util.RandomSource.createThreadLocalInstance(bolt.seed());
                for (int branch = 0; branch < 3; branch++) {
                    boolean main = branch == 0;
                    int startIndex = main ? 0 : (7 - branch) - 3 + 1;
                    float xOff = xs[startIndex] - endX;
                    float zOff = zs[startIndex] - endZ;
                    for (int i = 7; i >= startIndex; i--) {
                        float startX = xOff;
                        float startZ = zOff;
                        if (main) {
                            xOff += rand.nextInt(11) - 5;
                            zOff += rand.nextInt(11) - 5;
                        } else {
                            xOff += rand.nextInt(31) - 15;
                            zOff += rand.nextInt(31) - 15;
                        }
                        float thickness = 0.1f + layer * 0.2f;
                        float startThickness = thickness;
                        if (main) {
                            thickness *= 1 + i * 0.1f;
                            startThickness *= 1 + (i - 1) * 0.1f;
                        }
                        boolean[][] planes = {
                                {false, false, true, false},
                                {true, false, true, true},
                                {true, true, false, true},
                                {false, true, false, false}};
                        for (boolean[] planeFlags : planes) {
                            float[][] corners = {
                                    {xOff + (planeFlags[0] ? startThickness : -startThickness), i * 16.0f,
                                            zOff + (planeFlags[1] ? thickness : -thickness)},
                                    {startX + (planeFlags[0] ? thickness : -thickness), (i + 1) * 16.0f,
                                            zOff + (planeFlags[1] ? thickness : -thickness)},
                                    {startX + (planeFlags[2] ? thickness : -thickness), (i + 1) * 16.0f,
                                            zOff + (planeFlags[3] ? thickness : -thickness)},
                                    {xOff + (planeFlags[2] ? startThickness : -startThickness), i * 16.0f,
                                            zOff + (planeFlags[3] ? startThickness : -startThickness)}};
                            for (float[] corner : corners) {
                                poseLightning(pos, corner, transformed);
                                vertices.add(new Vertex(transformed.x, transformed.y, transformed.z, 0.0f, 0.0f, tint));
                            }
                            quads++;
                        }
                    }
                }
            }
            return quads > before;
        }

        private static void poseLightning(Vec3 pos, float[] corner, Vector3f out) {
            out.set((float) pos.x + corner[0], (float) pos.y + corner[1], (float) pos.z + corner[2]);
        }

        boolean addPainting(LocalPreviewProps.Painting painting, Vec3 pos) {
            if (quads + 2 > MAX_QUADS) return false;
            var atlas = client.getAtlasManager().getAtlasOrThrow(net.minecraft.data.AtlasIds.PAINTINGS);
            var front = atlas.getSprite(painting.variant().assetId());
            var back = atlas.getSprite(Identifier.withDefaultNamespace("back"));
            if (front == null || back == null) return false;
            // Vanilla PaintingRenderer (bytecode-verified): YP rotation
            // 180 - direction*90, front quad at z=-0.03125 with mirrored U,
            // back quad at z=+0.03125. Per-cell light variation collapses to
            // the single observed packed light in the detached pass.
            var pose = new PoseStack();
            pose.translate(pos);
            pose.rotateDegrees(Axis.YP, 180.0f - painting.direction().get2DDataValue() * 90.0f);
            float hw = painting.variant().width() * 0.5f;
            float hh = painting.variant().height() * 0.5f;
            int tint = shaded(-1, painting.packedLight());
            var transformed = new Vector3f();
            var frontVertices = byTexture.computeIfAbsent(front.atlasLocation(), ignored -> new ArrayList<>());
            float[] frontU = {front.getU1(), front.getU0(), front.getU0(), front.getU1()};
            float[] frontV = {front.getV1(), front.getV1(), front.getV0(), front.getV0()};
            float[][] corners = {{-hw, -hh}, {hw, -hh}, {hw, hh}, {-hw, hh}};
            for (int i = 0; i < 4; i++) {
                pose.last().pose().transformPosition(new Vector3f(corners[i][0], corners[i][1], -0.03125f), transformed);
                frontVertices.add(new Vertex(transformed.x, transformed.y, transformed.z, frontU[i], frontV[i], tint));
            }
            quads++;
            var backVertices = byTexture.computeIfAbsent(back.atlasLocation(), ignored -> new ArrayList<>());
            float[] backU = {back.getU0(), back.getU1(), back.getU1(), back.getU0()};
            float[] backV = {back.getV1(), back.getV1(), back.getV0(), back.getV0()};
            for (int i = 0; i < 4; i++) {
                pose.last().pose().transformPosition(new Vector3f(corners[i][0], corners[i][1], 0.03125f), transformed);
                backVertices.add(new Vertex(transformed.x, transformed.y, transformed.z, backU[i], backV[i], tint));
            }
            quads++;
            return true;
        }

        boolean addExperienceOrb(LocalPreviewProps.ExperienceOrb orb, Vec3 pos,
                                 float cameraYaw, float cameraPitch) {
            if (quads + 1 > MAX_QUADS) return false;
            // Vanilla ExperienceOrbRenderer (bytecode-verified): icon cell
            // in the 4x4 experience_orb sheet, pulse tint from age, quad
            // raised 0.1, rotated to the camera orientation, scaled 0.3.
            int icon = orb.icon();
            float u0 = (icon % 4) * 16 / 64f;
            float u1 = u0 + 16 / 64f;
            float v0 = (icon / 4) * 16 / 64f;
            float v1 = v0 + 16 / 64f;
            float half = orb.age() / 2f;
            int r = (int) ((net.minecraft.util.Mth.sin(half) + 1) * 0.5f * 255f);
            int b = (int) ((net.minecraft.util.Mth.sin(half + 4.1887903f) + 1) * 0.1f * 255f);
            int tint = shaded(0xff000000 | (r << 16) | (255 << 8) | b, orb.packedLight());
            var pose = new PoseStack();
            pose.translate((float) pos.x, (float) (pos.y + 0.1), (float) pos.z);
            float deg = 0.017453292f;
            pose.rotate(new org.joml.Quaternionf().rotationYXZ(
                    -deg * (cameraYaw - 180.0f), -deg * cameraPitch, 0));
            pose.scale(0.3f, 0.3f, 0.3f);
            var vertices = byTexture.computeIfAbsent(
                    Identifier.withDefaultNamespace("textures/entity/experience/experience_orb.png"),
                    ignored -> new ArrayList<>());
            float[][] corners = {{-0.5f, -0.25f, u0, v1}, {0.5f, -0.25f, u1, v1},
                    {0.5f, 0.75f, u1, v0}, {-0.5f, 0.75f, u0, v0}};
            var transformed = new Vector3f();
            for (float[] corner : corners) {
                pose.last().pose().transformPosition(new Vector3f(corner[0], corner[1], 0), transformed);
                vertices.add(new Vertex(transformed.x, transformed.y, transformed.z, corner[2], corner[3], tint));
            }
            quads++;
            return true;
        }

        boolean addPrimedTnt(LocalPreviewProps.PrimedTnt tnt, Vec3 position) {
            BlockState state = tnt.state();
            if (state.getRenderShape() != RenderShape.MODEL) return false;
            var model = client.getModelManager().getBlockStateModelSet().get(state);
            var parts = new ArrayList<BlockStateModelPart>();
            model.collectParts(RandomSource.create(BlockPos.containing(tnt.position()).asLong()), parts);
            if (parts.isEmpty() || !supportedFallingBlock(parts)) return false;

            // Vanilla TntRenderer pose: rise half a block, swell during the last
            // 10 fuse ticks, yaw -90 into block space, shift, yaw back. The white
            // flash alternates every 5 ticks while burning (TntRenderer.isLit).
            var pose = new PoseStack();
            pose.translate(position);
            pose.translate(0, 0.5, 0);
            if (tnt.fuse() < 10) {
                float swell = 1.0f + tntSwell(tnt.fuse());
                pose.scale(swell, swell, swell);
            }
            pose.rotateDegrees(Axis.YP, -90);
            pose.translate(-0.5, -0.5, 0.5);
            pose.rotateDegrees(Axis.YP, 90);
            boolean lit = tntLit(tnt.fuse());
            int before = quads;
            for (var part : parts) {
                for (var direction : Direction.values())
                    appendPrimedTntQuads(pose, part.getQuads(direction), tnt.packedLight(), lit);
                appendPrimedTntQuads(pose, part.getQuads(null), tnt.packedLight(), lit);
            }
            return quads > before;
        }

        private static float tntSwell(float fuse) {
            float amount = Math.max(0f, Math.min(1f, 1f - fuse / 10f));
            amount *= amount;
            amount *= amount;
            return amount * 0.3f;
        }

        private static boolean tntLit(float fuse) {
            return fuse >= 0 && (int) (fuse / 5) % 2 == 0;
        }

        private void appendPrimedTntQuads(PoseStack pose, List<BakedQuad> quads, int light, boolean lit) {
            var transformed = new Vector3f();
            for (var quad : quads) {
                if (this.quads == MAX_QUADS) break;
                var material = quad.materialInfo();
                var sprite = material.sprite();
                var texture = sprite.atlasLocation();
                if (sprite.isAnimated() && client.getTextureManager().getTexture(texture) instanceof TextureAtlas atlas)
                    atlas.getSprite(sprite.contents().name());
                int argb = lit ? -1 : shaded(-1, LightCoordsUtil.withBlock(light,
                        Math.max(LightCoordsUtil.block(light), material.lightEmission())));
                var vertices = byTexture.computeIfAbsent(texture, ignored -> new ArrayList<>());
                for (int corner = 0; corner < 4; corner++) {
                    pose.last().pose().transformPosition(quad.position(corner), transformed);
                    long uv = quad.packedUV(corner);
                    vertices.add(new Vertex(transformed.x, transformed.y, transformed.z,
                            UVPair.unpackU(uv), UVPair.unpackV(uv), argb));
                }
                this.quads++;
            }
        }

        private static boolean supportedFallingBlock(List<BlockStateModelPart> parts) {
            for (var part : parts) {
                for (var direction : Direction.values())
                    if (!supportedFallingBlockQuads(part.getQuads(direction))) return false;
                if (!supportedFallingBlockQuads(part.getQuads(null))) return false;
            }
            return true;
        }

        private static boolean supportedFallingBlockQuads(List<BakedQuad> quads) {
            return quads.stream().allMatch(quad -> quad.materialInfo().layer() == ChunkSectionLayer.SOLID
                    && quad.materialInfo().tintIndex() < 0);
        }

        private void appendFallingBlockQuads(PoseStack pose, List<BakedQuad> quads, int light) {
            var transformed = new Vector3f();
            for (var quad : quads) {
                if (this.quads == MAX_QUADS) break;
                var material = quad.materialInfo();
                var sprite = material.sprite();
                var texture = sprite.atlasLocation();
                if (sprite.isAnimated() && client.getTextureManager().getTexture(texture) instanceof TextureAtlas atlas)
                    atlas.getSprite(sprite.contents().name());
                int argb = shaded(-1, LightCoordsUtil.withBlock(light,
                        Math.max(LightCoordsUtil.block(light), material.lightEmission())));
                var vertices = byTexture.computeIfAbsent(texture, ignored -> new ArrayList<>());
                for (int corner = 0; corner < 4; corner++) {
                    pose.last().pose().transformPosition(quad.position(corner), transformed);
                    long uv = quad.packedUV(corner);
                    vertices.add(new Vertex(transformed.x, transformed.y, transformed.z,
                            UVPair.unpackU(uv), UVPair.unpackV(uv), argb));
                }
                this.quads++;
            }
        }

        private Optional<RenderTexture> material(RenderType type) {
            if (type.hasBlending() || type.isOutline() || type.format() != DefaultVertexFormat.ENTITY
                    || type.primitiveTopology() != PrimitiveTopology.QUADS) return Optional.empty();
            // Ask Minecraft for the native base texture, but never submit the host render pass.
            // Additional geometry modes/texture units are not compatible with this detached pipeline.
            return typedTextures.computeIfAbsent(type, value -> {
                var textures = value.prepare().textures();
                var base = textures.stream().filter(texture -> texture.name().equals("Sampler0")).findFirst();
                if (textures.stream().anyMatch(texture -> !(texture.name().equals("Sampler0")
                        || texture.name().equals("Sampler1") || texture.name().equals("Sampler2"))))
                    return Optional.empty();
                return base.filter(texture -> texture.textureView() != null && texture.sampler() != null)
                        .map(texture -> new RenderTexture(texture.textureView(), texture.sampler()));
            });
        }

        private int appendGeometry(BoatMaterial material, BoatVertices sampler) {
            if (sampler.data.size() % 4 != 0) return 0;
            int accepted = Math.min(MAX_QUADS - quads, sampler.data.size() / 4);
            if (accepted <= 0) return 0;
            boats.computeIfAbsent(material, ignored -> new ArrayList<>()).addAll(sampler.data.subList(0, accepted * 4));
            quads += accepted;
            return accepted;
        }

        void draw(CommandEncoder encoder, RenderTarget target, Matrix4f clip, Vector4f plane) {
            if (quads == 0) return;
            var heap = encoder.transientMemory();
            int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
            com.mojang.renderpearl.api.buffers.GpuBufferSlice uniform;
            try (var mapped = heap.allocateGpuMapped(80, alignment, GpuBuffer.USAGE_UNIFORM)) {
                clip.get(0, mapped.data());
                plane.get(64, mapped.data());
                uniform = mapped.slice();
            }
            var draws = new ArrayList<Draw>();
            for (var entry : byTexture.entrySet()) {
                var vertices = entry.getValue();
                if (vertices.isEmpty()) continue;
                // Vanilla entity textures can upload lazily; never resolve a texture inside the render pass.
                var texture = client.getTextureManager().getTexture(entry.getKey());
                if (texture.getTextureView() == null || texture.getSampler() == null) continue;
                int count = vertices.size() / 4 * 6;
                GpuBufferSlice slice;
                try (var mapped = heap.allocateGpuMapped(count * 24, 16, GpuBuffer.USAGE_VERTEX)) {
                    var data = mapped.data();
                    int offset = 0;
                    for (int quad = 0; quad < vertices.size(); quad += 4) {
                        for (int corner : TRIANGLES) {
                            var v = vertices.get(quad + corner);
                            data.putFloat(offset, v.x).putFloat(offset + 4, v.y).putFloat(offset + 8, v.z)
                                    .putFloat(offset + 12, v.u).putFloat(offset + 16, v.v)
                                    .put(offset + 20, (byte) (v.argb >>> 16)).put(offset + 21, (byte) (v.argb >>> 8))
                                    .put(offset + 22, (byte) v.argb).put(offset + 23, (byte) (v.argb >>> 24));
                            offset += 24;
                        }
                    }
                    slice = mapped.slice();
                }
                draws.add(new Draw(texture.getTextureView(), texture.getSampler(), slice, count));
            }
            if (draws.isEmpty()) return;
            try (var pass = encoder.createRenderPass(() -> "Native detached item and boat models",
                    target.getColorTextureView(), Optional.empty(), target.getDepthTextureView(), OptionalDouble.empty())) {
                pass.setPipeline(NativeArrivalPipelines.compiled(PIPELINE));
                pass.setUniform("PropView", uniform);
                for (var draw : draws) {
                    pass.setUniform("PropTexture", draw.texture, draw.sampler);
                    pass.setVertexBuffer(0, draw.vertices);
                    pass.draw(draw.count, 1, 0, 0);
                }
            }
        }
        void drawBoats(CommandEncoder encoder, RenderTarget target, Matrix4f clip, Vector4f plane,
                       boolean netherLighting, GpuTextureView lightmap) {
            drawLitModels(encoder, target, clip, plane, netherLighting, lightmap, Vec3.ZERO,
                    null, 8192);
        }

        void drawLitModels(CommandEncoder encoder, RenderTarget target, Matrix4f clip, Vector4f plane,
                           boolean netherLighting, GpuTextureView lightmap, Vec3 eye,
                           SnapshotAtmosphere atmosphere, float fogRenderEnd) {
            if (boats.isEmpty()) return;
            var heap = encoder.transientMemory();
            int alignment = RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
            var secondary = netherLighting ? BOAT_NETHER_LIGHT_1 : BOAT_LIGHT_1;
            GpuBufferSlice lighting;
            try (var mapped = heap.allocateGpuMapped(32, alignment, GpuBuffer.USAGE_UNIFORM)) {
                mapped.data().putFloat(0, BOAT_LIGHT_0.x).putFloat(4, BOAT_LIGHT_0.y)
                        .putFloat(8, BOAT_LIGHT_0.z).putFloat(12, 0f)
                        .putFloat(16, secondary.x).putFloat(20, secondary.y)
                        .putFloat(24, secondary.z).putFloat(28, 0f);
                lighting = mapped.slice();
            }
            var draws = new ArrayList<BoatDraw>();
            for (var entry : boats.entrySet()) {
                var vertices = entry.getValue();
                if (vertices.isEmpty()) continue;
                var texture = entry.getKey().resolved();
                if (texture == null) {
                    var nativeTexture = client.getTextureManager().getTexture(entry.getKey().texture());
                    texture = new RenderTexture(nativeTexture.getTextureView(), nativeTexture.getSampler());
                }
                if (texture.view() == null || texture.sampler() == null) continue;
                int count = vertices.size() / 4 * 6;
                GpuBufferSlice slice, view;
                try (var mapped = heap.allocateGpuMapped(count * 32, 16, GpuBuffer.USAGE_VERTEX)) {
                    var data = mapped.data();
                    int offset = 0;
                    for (int quad = 0; quad < vertices.size(); quad += 4) {
                        for (int corner : TRIANGLES) {
                            var v = vertices.get(quad + corner);
                            data.putFloat(offset, v.x).putFloat(offset + 4, v.y).putFloat(offset + 8, v.z)
                                    .putFloat(offset + 12, v.u).putFloat(offset + 16, v.v)
                                    .putFloat(offset + 20, v.nx).putFloat(offset + 24, v.ny).putFloat(offset + 28, v.nz);
                            offset += 32;
                        }
                    }
                    slice = mapped.slice();
                }
                try (var mapped = heap.allocateGpuMapped(144, alignment, GpuBuffer.USAGE_UNIFORM)) {
                    clip.get(0, mapped.data());
                    plane.get(64, mapped.data());
                    int light = entry.getKey().packedLight();
                    mapped.data().putInt(80, LightCoordsUtil.block(light) << 4)
                            .putInt(84, LightCoordsUtil.sky(light) << 4).putInt(88, atmosphere == null ? 0 : 1).putInt(92, 0);
                    mapped.data().putFloat(96, (float) eye.x).putFloat(100, (float) eye.y)
                            .putFloat(104, (float) eye.z).putFloat(108, 0);
                    var color = atmosphere == null ? new Vector4f() : atmosphere.clearColor();
                    color.get(112, mapped.data());
                    float start = atmosphere == null ? 0 : atmosphere.fogStart();
                    float end = atmosphere == null ? 1 : atmosphere.fogEnd();
                    float fogRenderStart = fogRenderEnd - Math.clamp(fogRenderEnd / 10f, 4, 64);
                    mapped.data().putFloat(128, start).putFloat(132, end)
                            .putFloat(136, fogRenderStart).putFloat(140, fogRenderEnd);
                    view = mapped.slice();
                }
                draws.add(new BoatDraw(texture.view(), texture.sampler(), slice, view, count));
            }
            if (draws.isEmpty()) return;
            var nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            try (var pass = encoder.createRenderPass(() -> "Native detached lit entity models", target.getColorTextureView(),
                    Optional.empty(), target.getDepthTextureView(), OptionalDouble.empty())) {
                pass.setPipeline(NativeArrivalPipelines.compiled(BOAT_PIPELINE));
                pass.setUniform("Lighting", lighting);
                // Per-boat UVs address the independent destination block and sky levels.
                pass.setUniform("BoatLightmap", lightmap, nearest);
                for (var draw : draws) {
                    pass.setUniform("BoatView", draw.view);
                    pass.setUniform("BoatTexture", draw.texture, draw.sampler);
                    pass.setVertexBuffer(0, draw.vertices);
                    pass.draw(draw.count, 1, 0, 0);
                }
            }
        }
    }

    private record Draw(GpuTextureView texture, GpuSampler sampler, GpuBufferSlice vertices, int count) {}

    private static final class BoatVertices implements VertexConsumer {
        final List<BoatVertex> data = new ArrayList<>();
        private final int limit;
        private float x, y, z, u, v;
        private int vertexColor = -1;
        private int vertexLight = -1;
        private int light = -1;
        private boolean uniformWhite = true;

        BoatVertices(int limit) { this.limit = limit; }

        private void record(float x, float y, float z, float u, float v, float nx, float ny, float nz,
                            int color, int packedLight) {
            if (data.size() >= limit) return;
            uniformWhite &= color == -1 && (light < 0 || light == packedLight);
            light = packedLight;
            data.add(new BoatVertex(x, y, z, u, v, nx, ny, nz));
        }

        // ModelPart.Cube passes transformed normals with each submitted vertex.
        @Override public void addVertex(float x, float y, float z, int color, float u, float v, int overlay,
                                        int light, float nx, float ny, float nz) {
            record(x, y, z, u, v, nx, ny, nz, color, light);
        }
        @Override public VertexConsumer addVertex(float x, float y, float z) {
            this.x = x; this.y = y; this.z = z;
            return this;
        }
        @Override public VertexConsumer setUv(float u, float v) { this.u = u; this.v = v; return this; }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) {
            return setColor(a << 24 | r << 16 | g << 8 | b);
        }
        @Override public VertexConsumer setColor(int argb) { this.vertexColor = argb; return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { this.vertexLight = u | v << 16; return this; }
        @Override public VertexConsumer setUv3(float u, float v) { return this; }
        @Override public VertexConsumer setNormal(float nx, float ny, float nz) {
            record(x, y, z, u, v, nx, ny, nz, vertexColor, vertexLight);
            return this;
        }
        @Override public VertexConsumer setLineWidth(float width) { return this; }
    }
}
