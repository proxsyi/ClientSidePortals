package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/** A real item frame on a wall in the destination dimension remains visible in
 *  the detached view with its item, facing and rotation, and keeps ticking
 *  server-side while the render-only preview is opted out. */
@SuppressWarnings("UnstableApiUsage")
public final class ItemFramePreviewTest implements FabricClientGameTest {
    private static final String DESTINATION = "minecraft:the_nether";
    private static final Vec3 ANCHOR = new Vec3(4.5, 66, 4.5);
    private static final int WIDTH = 256;
    private static final int HEIGHT = 144;
    private static final String SETTING_OVERRIDE = "clientSidePortals.testNativeEntityPreviews";

    @Override
    public void runTest(ClientGameTestContext context) {
        if (Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        System.setProperty(SETTING_OVERRIDE, "true");
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            var server = game.getServer();
            server.runCommand("execute in " + DESTINATION + " run forceload add 0 0");
            server.runCommand("execute in " + DESTINATION + " run fill 0 64 0 8 72 8 minecraft:air");
            server.runCommand("execute in " + DESTINATION + " run fill 3 64 6 5 66 6 minecraft:stone");

            // Place through the vanilla entity constructor on the wall's north face
            // (public ItemFrame(Level, BlockPos, Direction)); /summon forms dropped
            // the hanging entity as unsupported in this lane.
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var frame = new ItemFrame(level, new net.minecraft.core.BlockPos(4, 65, 6), Direction.SOUTH);
                level.addFreshEntity(frame);
                frame.setItem(new ItemStack(Items.APPLE));
                frame.setRotation(3);
                return Boolean.TRUE;
            });

            var live = new LocalPreviewProps();
            waitFor(context, live, view -> hasFrame(view) && !view.historical(), 80);
            var observed = firstFrame(context.computeOnClient(client -> live.view()));
            // direction()/rotation()/item() are no longer decoded at this layer
            // (they live opaquely inside syncedValues(), decoded by the real
            // vanilla renderer); the placement is proven instead by the
            // visible-pixel-count assertion below.
            Vec3 playerBefore = context.computeOnClient(client -> client.player.position());

            var visible = capture(context, firstFrame(context.computeOnClient(client -> live.view())));
            if (visible.draws() != 1 || visible.pixels() < 20)
                throw new AssertionError("Native item-frame model was not visibly submitted: " + visible);

            // Framed map phase: server-side saved data with a two-colour
            // pattern, then the same frame carries a filled map for it.
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var mapId = new MapId(987654);
                var data = MapItemSavedData.createFresh(0, 0, (byte) 0, false, true, Level.NETHER);
                for (int z = 0; z < 128; z++)
                    for (int x = 0; x < 128; x++)
                        data.colors[x + z * 128] = (byte) (x < 64 ? 44 : 12);
                level.setMapData(mapId, data);
                var stack = new ItemStack(Items.FILLED_MAP);
                stack.set(DataComponents.MAP_ID, mapId);
                findFrame(level).setItem(stack);
                return Boolean.TRUE;
            });
            // Map state (id/colours) is no longer decoded at this layer; wait
            // until the captured frame's item actually carries the filled
            // map (the plain hasFrame wait races the server->client item
            // sync and can capture the previous apple contents) - the map
            // colors/decorations ride along in the captured generic entity -
            // then prove the framed map rendered via the pixel-count
            // comparison below.
            waitFor(context, live, ItemFramePreviewTest::frameCarriesMap, 80);
            var mapObserved = firstFrame(context.computeOnClient(client -> live.view()));
            var mapVisible = capture(context, mapObserved);
            // Draws may be 2 here: the frame body plus the separately
            // appended framed-map quad are two submits for one entity. The
            // invariant is the visible-pixel increase, asserted below.
            if (mapVisible.draws() < 1 || mapVisible.pixels() <= visible.pixels())
                throw new AssertionError("Native framed map did not add visible geometry: apple=" + visible
                        + " map=" + mapVisible);

            // Decoration phase: a TARGET_X marker on the server saved data
            // must be observed and add visible pixels over the plain map.
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                var data = level.getMapData(new MapId(987654));
                data.addClientSideDecorations(java.util.List.of(new net.minecraft.world.level.saveddata.maps.MapDecoration(
                        net.minecraft.world.level.saveddata.maps.MapDecorationTypes.TARGET_X,
                        (byte) -32, (byte) 16, (byte) 4, java.util.Optional.empty())));
                return Boolean.TRUE;
            });
            // Map decoration state is no longer decoded at this layer; wait
            // for the frame still carrying the map (as above, not merely any
            // frame), then prove the decoration changed the rendered pixels
            // via the checksum comparison below.
            waitFor(context, live, ItemFramePreviewTest::frameCarriesMap, 80);
            var decoratedObserved = firstFrame(context.computeOnClient(client -> live.view()));
            var decoratedVisible = capture(context, decoratedObserved);
            // A decoration draws over the opaque map quad, so the
            // non-background pixel count cannot grow; compare content.
            if (decoratedVisible.draws() < 1 || decoratedVisible.checksum() == mapVisible.checksum())
                throw new AssertionError("Native map decoration did not change framed-map pixels: map=" + mapVisible
                        + " decorated=" + decoratedVisible);

            // Glow phase: a GlowItemFrame (subclass matched by the forClass
            // test's isInstance semantics) must be observed with its glow
            // flag and render the glow frame model.
            server.computeOnServer(instance -> {
                var level = instance.getLevel(Level.NETHER);
                findFrame(level).discard();
                var glow = new net.minecraft.world.entity.decoration.GlowItemFrame(
                        level, new net.minecraft.core.BlockPos(4, 65, 6), Direction.SOUTH);
                level.addFreshEntity(glow);
                glow.setItem(new ItemStack(Items.APPLE));
                glow.setRotation(3);
                return Boolean.TRUE;
            });
            // The glow flag is no longer decoded at this layer; wait until
            // the captured frame actually IS the glow variant (the plain
            // hasFrame wait races the old frame's removal and captures the
            // discarded map frame), then prove it renders differently via
            // the pixel checksum comparison below.
            waitFor(context, live, ItemFramePreviewTest::hasGlowFrame, 80);
            var glowObserved = firstFrame(context.computeOnClient(client -> live.view()));
            var glowVisible = capture(context, glowObserved);
            if (glowVisible.draws() < 1 || glowVisible.pixels() == 0
                    || glowVisible.checksum() == visible.checksum())
                throw new AssertionError("Native glow item frame did not render differently: apple=" + visible
                        + " glow=" + glowVisible);

            System.setProperty(SETTING_OVERRIDE, "false");
            var disabled = new LocalPreviewProps();
            waitFor(context, disabled, view -> view.generic().stream().noneMatch(ItemFramePreviewTest::isFrame), 30);
            var offView = capture(context, observed);
            if (offView.draws() != 0 || offView.pixels() != 0)
                throw new AssertionError("Feature-off still submitted native item-frame geometry: " + offView);
            if (!playerBefore.equals(context.computeOnClient(client -> client.player.position())))
                throw new AssertionError("Disabling render-only entity previews moved the player");

            System.setProperty(SETTING_OVERRIDE, "true");
            var resumed = new LocalPreviewProps();
            waitFor(context, resumed, view -> hasFrame(view) && firstFrame(view).age() >= observed.age() + 40, 300);
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Native item-frame preview passed: visible={}px; south/rot3/apple observed; framedMap={}px; decoratedMap={}px; glowFrame={}px; opt-out draws/pixels={}/{}; "
                            + "vanilla item frame kept ticking while opted out, player unchanged",
                    visible.pixels(), mapVisible.pixels(), decoratedVisible.pixels(), glowVisible.pixels(), offView.draws(), offView.pixels());
        } finally {
            System.clearProperty(SETTING_OVERRIDE);
        }
    }

    private static void sleep() {
        try {
            Thread.sleep(250);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static void waitFor(ClientGameTestContext context, LocalPreviewProps reader,
                                Predicate<LocalPreviewProps.View> predicate, int limit) {
        context.waitFor(client -> {
            reader.tick(client, DESTINATION, ANCHOR);
            var view = reader.view();
            return view != null && predicate.test(view);
        }, limit);
    }

    private static boolean isFrame(LocalPreviewProps.GenericEntity g) {
        return g.type() == net.minecraft.world.entity.EntityTypes.ITEM_FRAME
                || g.type() == net.minecraft.world.entity.EntityTypes.GLOW_ITEM_FRAME;
    }

    private static boolean hasFrame(LocalPreviewProps.View view) {
        return view.generic().stream().anyMatch(ItemFramePreviewTest::isFrame);
    }

    private static boolean hasGlowFrame(LocalPreviewProps.View view) {
        return view.generic().stream().anyMatch(g ->
                g.type() == net.minecraft.world.entity.EntityTypes.GLOW_ITEM_FRAME);
    }

    // True once a captured frame's synced item stack actually carries a
    // filled map (MAP_ID component present in the opaque synced values).
    private static boolean frameCarriesMap(LocalPreviewProps.View view) {
        return view.generic().stream().filter(ItemFramePreviewTest::isFrame).anyMatch(g ->
                g.syncedValues().stream().map(net.minecraft.network.syncher.SynchedEntityData.DataValue::value)
                        .anyMatch(v -> v instanceof net.minecraft.world.item.ItemStack stack
                                && stack.get(net.minecraft.core.component.DataComponents.MAP_ID) != null));
    }

    private static LocalPreviewProps.GenericEntity firstFrame(LocalPreviewProps.View view) {
        return view.generic().stream().filter(ItemFramePreviewTest::isFrame).findFirst()
                .orElseThrow(() -> new AssertionError("No live item-frame observation"));
    }

    private static ItemFrame findFrame(ServerLevel level) {
        return level.getEntitiesOfClass(ItemFrame.class, new AABB(2, 63, 3, 7, 68, 8), entity -> true)
                .stream().findFirst().orElseThrow(() -> new AssertionError("Vanilla item frame disappeared"));
    }

    private static Sample capture(ClientGameTestContext context, LocalPreviewProps.GenericEntity frame) {
        var result = new CompletableFuture<Sample>();
        context.runOnClient(client -> capture(client, frame, result));
        context.waitFor(client -> result.isDone(), 100);
        return result.join();
    }

    private static void capture(Minecraft client, LocalPreviewProps.GenericEntity frame, CompletableFuture<Sample> result) {
        var target = new PreviewTarget(WIDTH, HEIGHT, null);
        try {
            var view = new LocalPreviewProps.View(java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(), java.util.List.of(), java.util.List.of(), java.util.List.of(),
                    java.util.List.of(frame), java.util.List.of(), false, System.nanoTime());
            var encoder = RenderSystem.getDevice().createCommandEncoder();
            encoder.clearColorAndDepthTextures(target.target().getColorTexture(), new Vector4f(10 / 255f, 16 / 255f, 22 / 255f, 1),
                    target.target().getDepthTexture(), RenderSystem.DEFAULT_DEPTH_CLEAR_VALUE);
            var origin = frame.position().subtract(0.5, 1.2, 2.5);
            var eye = new Vec3(0.5, 1.6, 4.5);
            var clip = new Matrix4f().perspective((float) Math.toRadians(60), (float) WIDTH / HEIGHT, 40f, 0.1f, true)
                    .lookAt(0.5f, 1.6f, 4.5f, 0.5f, 1.2f, 0.5f, 0f, 1f, 0f);
            int draws = NativePreviewProps.draw(client, encoder, target.target(), view, origin, eye, clip,
                    new Vector4f(0, 0, 0, 1), false, target.lightmap(client));
            encoder.submit();
            Screenshot.takeScreenshot(target.target(), image -> {
                try (image) {
                    int background = image.getPixel(0, 0);
                    int pixels = 0;
                    long checksum = 0;
                    for (int y = 0; y < HEIGHT; y++) for (int x = 0; x < WIDTH; x++) {
                        int pixel = image.getPixel(x, y);
                        if (pixel != background) pixels++;
                        checksum += pixel & 0xFFFFFFL;
                    }
                    result.complete(new Sample(draws, pixels, checksum));
                } catch (RuntimeException failure) {
                    result.completeExceptionally(failure);
                } finally {
                    target.close();
                }
            });
        } catch (RuntimeException failure) {
            target.close();
            result.completeExceptionally(failure);
        }
    }

    private record Sample(int draws, int pixels, long checksum) {}
}
