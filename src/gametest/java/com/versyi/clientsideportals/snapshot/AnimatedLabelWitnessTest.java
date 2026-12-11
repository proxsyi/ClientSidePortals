package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Display.TextDisplay;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Real native animated glyph pose versus first replay of the exact outgoing snapshot DTO. */
@SuppressWarnings("UnstableApiUsage")
public final class AnimatedLabelWitnessTest implements FabricClientGameTest {
    private static final String NAME = "CSP animated witness";
    private static final String TAG = "csp_animated_fixture";
    private static final Vec3 LABEL_POSITION = new Vec3(.5, 82.45, 4);
    private static final double SHIFT = 1.6;
    private static final int WIDTH_MIN = 320;
    private static final double MAX_POSE_DRIFT_PX = 1.5;
    private static final double MIN_ENDPOINT_DRIFT_PX = 12;

    @Override public void runTest(ClientGameTestContext context) {
        var witness = new Witness();
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            context.runOnClient(client -> LevelRenderEvents.END_MAIN.register(witness::frame));
            var server = game.getServer();
            server.runCommand("fill -7 81 -5 7 86 9 minecraft:air");
            server.runCommand("fill -7 80 -5 7 80 9 minecraft:smooth_stone");
            server.runCommand("fill -7 81 8 7 86 8 minecraft:gray_concrete");
            server.runCommand("tp @a 0.5 81 0.5 0 0");
            server.runCommand("weather clear");
            server.runCommand("time set noon");
            server.runCommand("gamerule minecraft:advance_time false");
            context.waitFor(client -> client.player.position().distanceToSqr(.5, 81, .5) < 0.001, 100);
            // Vec3Argument centers integer x/z tokens; explicitly pass decimal
            // coordinates so server spawn and client identity use the same Z.
            server.runCommand("summon minecraft:text_display 0.5 82.45 4.0 {Tags:[\"" + TAG
                    + "\"],billboard:\"center\",text:{text:\"" + NAME
                    + "\",color:\"white\"},background:-16711681,brightness:{block:15,sky:15}}");
            server.runCommand("data get entity @e[tag=" + TAG + ",limit=1] text");
            context.waitFor(client -> label(client) != null, 100);
            context.waitFor(client -> label(client) != null && label(client).textRenderState() != null, 100);
            var actualText = context.computeOnClient(client -> label(client).textRenderState().text().getString());
            require(actualText.equals(NAME), "fixture acquired correct native label", actualText);
            context.waitTicks(3);
            witness.armNative = true;
            server.runCommand("data merge entity @e[tag=" + TAG + ",limit=1] {start_interpolation:0,"
                    + "interpolation_duration:50,transformation:{translation:[1.6f,0f,0f],"
                    + "left_rotation:[0f,0f,0f,1f],scale:[1f,1f,1f],right_rotation:[0f,0f,0f,1f]}}");
            context.waitFor(client -> witness.heldNative.isDone(), 150);
            context.waitFor(client -> witness.endpoint.isDone(), 150);
            var mid = witness.heldNative.join();
            var end = witness.endpoint.join();
            require(mid.count >= 24 && end.count >= 24 && mid.width >= WIDTH_MIN, "native positive glyph controls", mid, end);
            require(mid.distance(end) >= MIN_ENDPOINT_DRIFT_PX, "commanded endpoint must differ materially", mid, end);

            server.runCommand("kill @e[tag=" + TAG + "]");
            context.waitFor(client -> label(client) == null, 100);
            witness.armBaseline = true;
            context.waitFor(client -> witness.empty.isDone(), 100);
            require(witness.empty.join().count == 0, "cyan negative control with label gone", witness.empty.join());
            witness.armReplay = true;
            context.waitFor(client -> witness.replay.isDone(), 100);
            var replay = witness.replay.join();
            require(replay.count >= 24 && replay.distance(mid) <= MAX_POSE_DRIFT_PX,
                    "first detached frame must match the native intermediate label position", mid, replay);
            require(replay.distance(end) >= MIN_ENDPOINT_DRIFT_PX - MAX_POSE_DRIFT_PX,
                    "first detached frame must not match stale commanded endpoint", end, replay);
            require(replay.width == mid.width && replay.height == mid.height
                    && Math.abs(replay.count - mid.count) <= Math.max(8, mid.count * .1),
                    "matching frame geometry and background coverage", mid, replay);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Animated label first snapshot replay: native mid {}, native endpoint {}, empty {}, detached {}; phase={}",
                    mid, end, witness.empty.join(), replay, witness.observedPhase);
        } finally {
            witness.closed = true;
        }
    }

    private static TextDisplay label(Minecraft client) {
        if (client.level == null) return null;
        for (var entity : client.level.entitiesForRendering()) {
            if (entity instanceof TextDisplay text && text.position().distanceToSqr(LABEL_POSITION) < .09) return text;
        }
        return null;
    }

    private static void require(boolean valid, String message, Object... evidence) {
        if (!valid) throw new AssertionError(message + ": " + java.util.Arrays.toString(evidence));
    }

    private static final class Witness {
        final CompletableFuture<Pixels> heldNative = new CompletableFuture<>(), endpoint = new CompletableFuture<>();
        final CompletableFuture<Pixels> empty = new CompletableFuture<>(), replay = new CompletableFuture<>();
        volatile boolean armNative, armBaseline, armReplay, closed;
        private boolean capturedMid, capturedEnd, capturedEmpty, capturedReplay;
        private SnapshotTexts saved;
        private Vec3 eye;
        private TextCameraAngles angles;
        private Matrix4f clip;
        float observedPhase;

        void frame(LevelRenderContext context) {
            if (closed) return;
            var camera = context.levelState().cameraRenderState;
            if (camera == null || !camera.initialized) return;
            var client = Minecraft.getInstance();
            var target = client.gameRenderer.mainRenderTarget();
            if (armNative && !capturedEnd) {
                var text = label(client);
                if (text == null || text.renderState() == null) return;
                float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(!client.level.tickRateManager().isEntityFrozen(text));
                // This is after native entity submission. The stock evaluator
                // recomputes the same progress without updating the entity pose.
                float progress = text.calculateInterpolationProgress(partial);
                float x = text.renderState().transformation().get(progress).getMatrix().m30();
                if (!capturedMid && progress >= .40f && progress <= .52f && x > .5f && x < .9f) {
                    capturedMid = true;
                    eye = camera.pos;
                    angles = new TextCameraAngles(camera.yRot, camera.xRot);
                    clip = HostProjection.withView(camera.projectionMatrix, camera.viewRotationMatrix);
                    observedPhase = progress;
                    var capture = NetherSnapshots.capture(client.level, text.chunkPosition(), camera.pos, 1);
                    for (var entry : capture.texts()) {
                        if (!(entry instanceof CompoundTag tag) || !tag.getStringOr("label", "").equals(NAME)) continue;
                        var pos = new Vec3(tag.getDoubleOr("x", Double.NaN), tag.getDoubleOr("y", Double.NaN),
                                tag.getDoubleOr("z", Double.NaN));
                        saved = SnapshotTexts.read(tag, pos);
                    }
                    require(saved != null, "real outgoing capture recorded the witness label");
                    screenshot(target, heldNative, "native-mid-animation");
                } else if (capturedMid && progress == 1 && Math.abs(x - SHIFT) < 0.001) {
                    capturedEnd = true;
                    verifyCamera(camera);
                    screenshot(target, endpoint, "native-commanded-endpoint");
                }
            } else if (armBaseline && !capturedEmpty) {
                capturedEmpty = true;
                verifyCamera(camera);
                screenshot(target, empty, "empty-control");
            } else if (armReplay && !capturedReplay) {
                capturedReplay = true;
                verifyCamera(camera);
                var encoder = RenderSystem.getDevice().createCommandEncoder();
                PortalTexts.drawDetached(client, encoder, target, clip, new Vector4f(0, 0, 0, 1),
                        camera.pos, Vec3.ZERO, client.gameRenderer.levelLightmap(), List.of(saved), angles);
                encoder.submit();
                screenshot(target, replay, "first-detached-replay");
            }
        }

        private void verifyCamera(net.minecraft.client.renderer.state.level.CameraRenderState camera) {
            require(camera.pos.distanceToSqr(eye) < .000001 && camera.yRot == angles.yaw()
                    && camera.xRot == angles.pitch()
                    && clip.equals(HostProjection.withView(camera.projectionMatrix, camera.viewRotationMatrix), 0.000001f),
                    "fixed native/replay camera and projection", eye, camera.pos);
        }
    }

    private static void screenshot(com.mojang.blaze3d.pipeline.RenderTarget target, CompletableFuture<Pixels> out, String name) {
        Screenshot.takeScreenshot(target, image -> {
            try (image) {
                var media = System.getProperty("clientSidePortals.mediaDir", "");
                if (!media.isBlank()) {
                    var directory = java.nio.file.Path.of(media);
                    java.nio.file.Files.createDirectories(directory);
                    image.writeToFile(directory.resolve(name + ".png"));
                }
                var width = image.getWidth(); var height = image.getHeight();
                var data = image.getPixels();
                long sx = 0, sy = 0;
                int count = 0;
                for (int y = height / 5; y < 4 * height / 5; y++) for (int x = width / 8; x < 7 * width / 8; x++) {
                    int argb = data[y * width + x];
                    int red = argb >>> 16 & 255, green = argb >>> 8 & 255, blue = argb & 255;
                    if (red < 25 && green > 170 && blue > 170) { sx += x; sy += y; count++; }
                }
                out.complete(new Pixels(width, height, count,
                        count == 0 ? Double.NaN : sx / (double) count, count == 0 ? Double.NaN : sy / (double) count));
            } catch (RuntimeException | java.io.IOException failure) {
                out.completeExceptionally(failure);
            }
        });
    }

    private record Pixels(int width, int height, int count, double x, double y) {
        double distance(Pixels other) { return Math.hypot(x - other.x, y - other.y); }
    }
}
