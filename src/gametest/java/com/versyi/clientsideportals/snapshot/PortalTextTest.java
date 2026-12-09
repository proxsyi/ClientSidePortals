package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.SharedConstants;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Display;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Actual scene proof: foreground alpha, host occlusion, and detached plain text. */
@SuppressWarnings("UnstableApiUsage")
public final class PortalTextTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        if (Integer.getInteger("clientSidePortals.loopbackPort", 0) != 0) return;
        if (Boolean.getBoolean("clientSidePortals.betaFixtureOnly")
                && !Boolean.getBoolean("clientSidePortals.portalTextFixture")) return;
        try (var game = context.worldBuilder().create()) {
            game.getConnection().waitForChunksRender();
            var server = game.getServer();
            var viewer = new PortalOpening("minecraft:overworld", new BlockPos(0, 81, 2), Direction.Axis.X, 2, 3);
            server.runCommand("fill -7 81 -7 7 89 11 minecraft:air");
            server.runCommand("fill -7 80 -7 7 80 11 minecraft:stone");
            server.runCommand("fill -1 80 2 2 84 2 minecraft:obsidian");
            server.runCommand("fill 0 81 2 1 83 2 minecraft:nether_portal[axis=x]");
            server.runCommand("fill 0 81 7 1 83 7 minecraft:red_concrete");
            server.runCommand("tp @a 1.0 81 -2.0 0 0");
            server.runCommand("weather clear");
            server.runCommand("time set noon");
            context.waitFor(client -> client.player != null
                    && client.player.position().distanceToSqr(1, 81, -2) < 0.01
                    && PortalOpening.at(client.level, viewer.corner()).filter(viewer::equals).isPresent(), 180);
            try {
                var plain = scene(viewer, false);
                start(context, plain, viewer);
                int[] baseline = frame(context);

                server.runCommand("summon minecraft:text_display 1.0 82.55 1.2 {Tags:[\"csp_front\"],billboard:\"center\","
                        + "text:{text:\"WWWWWW\",color:\"white\"},background:1610612736,brightness:{block:15,sky:15}}");
                context.waitTicks(14);
                int[] foreground = frame(context);
                int blended = 0, glyphs = 0, leaked = 0;
                for (int i = 0; i < baseline.length; i++) {
                    int initial = baseline[i], pixel = foreground[i];
                    if (green(initial)) {
                        if (green(pixel) && greenValue(pixel) + 12 < greenValue(initial)) blended++;
                        if (white(pixel) && !white(initial)) glyphs++;
                        if (red(pixel)) leaked++;
                    }
                }
                if (blended < 5 || glyphs < 5 || leaked > 2)
                    throw new AssertionError("Foreground label should blend over the portal, not cut to host color: "
                            + blended + "/" + glyphs + "/" + leaked);
                PortalShowcaseCapture.still(context, "portal-text-foreground-blended");

                server.runCommand("kill @e[tag=csp_front]");
                // The portal itself emits magenta particles. Use a red-dominant
                // raspberry glyph and positively verify the same text before moving it.
                server.runCommand("summon minecraft:text_display 1.0 82.55 1.2 {Tags:[\"csp_back\"],billboard:\"center\","
                        + "text:{text:\"WWWWWW\",color:\"#FF2060\"},background:0,brightness:{block:15,sky:15}}");
                context.waitTicks(14);
                int[] rearPositiveControl = frame(context);
                int positive = 0;
                for (int i = 0; i < baseline.length; i++)
                    if (green(baseline[i]) && raspberryText(rearPositiveControl[i])) positive++;
                if (positive < 10) throw new AssertionError("Text hue positive control was not visible: " + positive);
                server.runCommand("tp @e[tag=csp_back] 1.0 82.55 4.0");
                context.waitTicks(14);
                int[] behind = frame(context);
                int leakedRear = 0;
                for (int i = 0; i < baseline.length; i++)
                    if (green(baseline[i]) && raspberryText(behind[i])) leakedRear++;
                PortalShowcaseCapture.still(context, "portal-text-rear-host-occluded");
                if (leakedRear != 0) throw new AssertionError("Host text drew through the portal: " + leakedRear);

                server.runCommand("kill @e[tag=csp_back]");
                server.runCommand("summon minecraft:text_display 1.0 82.55 1.2 {Tags:[\"csp_front\"],billboard:\"center\","
                        + "text:{text:\"WWWWWW\",color:\"#FF2060\"},background:0,brightness:{block:15,sky:15}}");
                server.runCommand("fill 0 82 0 1 83 0 minecraft:blue_concrete");
                context.waitFor(client -> client.level != null
                        && client.level.getBlockState(new BlockPos(0, 82, 0)).is(Blocks.CONCRETE.blue()), 90);
                context.waitTicks(14);
                int[] occluded = frame(context);
                int obstructed = 0, frontBleed = 0;
                for (int i = 0; i < baseline.length; i++) {
                    if (green(baseline[i]) && blue(occluded[i])) obstructed++;
                    if (green(baseline[i]) && raspberryText(occluded[i])) frontBleed++;
                }
                if (obstructed < 100 || frontBleed > 2)
                    throw new AssertionError("Host opaque block should hide both text and aperture: "
                            + obstructed + "/" + frontBleed);

                server.runCommand("kill @e[tag=csp_front]");
                server.runCommand("fill 0 82 0 1 83 0 minecraft:air");
                context.waitTicks(14);
                start(context, scene(viewer, true), viewer);
                int[] destination = frame(context);
                int detached = 0, outside = 0;
                for (int i = 0; i < baseline.length; i++) {
                    if (!cyan(destination[i]) || cyan(baseline[i])) continue;
                    if (green(baseline[i])) detached++;
                    else outside++;
                }
                if (detached < 10 || outside > 10)
                    throw new AssertionError("Destination text should appear only within portal: "
                            + detached + "/" + outside);
                PortalShowcaseCapture.still(context, "portal-text-destination-clipped");
                LoggerFactory.getLogger("client_side_portals_test").info(
                        "Manual QA text: {} blend pixels, {} front glyph pixels, {} opaque-test pixels, {} destination pixels",
                        blended, glyphs, obstructed, detached);
            } finally {
                context.runOnClient(client -> {
                    PreviewSession.stop();
                    AutomaticPreviews.enable(true);
                });
            }
        }
    }

    private static void start(ClientGameTestContext context, SnapshotRegion scene, PortalOpening viewer) {
        long before = context.computeOnClient(client -> {
            AutomaticPreviews.enable(false);
            PreviewSession.startNativeNether(client, client.level, viewer, scene, SnapshotBlockLight.rebuild(scene));
            return PreviewSession.frameCount();
        });
        context.waitFor(client -> PreviewSession.frameCount() > before + 4, 200);
    }

    private static int[] frame(ClientGameTestContext context) {
        var f = new CompletableFuture<int[]>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) { f.complete(image.getPixels()); }
        }));
        context.waitFor(client -> f.isDone(), 120);
        return f.join();
    }

    private static SnapshotRegion scene(PortalOpening viewer, boolean label) {
        var destination = new PortalOpening("minecraft:the_nether", new BlockPos(4, 49, 4), Direction.Axis.X, 2, 3);
        var air = Blocks.AIR.defaultBlockState();
        var strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
        var states = new PalettedContainer<>(air, strategy);
        for (int y = 0; y < 5; y++) for (int x = 3; x < 7; x++) {
            states.set(x, y, 4, x == 3 || x == 6 || y == 0 || y == 4 ? Blocks.OBSIDIAN.defaultBlockState()
                    : Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS, Direction.Axis.X));
        }
        for (int x = 1; x < 10; x++) for (int z = 5; z < 11; z++) {
            states.set(x, 0, z, Blocks.SEA_LANTERN.defaultBlockState());
            for (int y = 1; y < 6; y++) states.set(x, y, 10, Blocks.CONCRETE.lime().defaultBlockState());
        }
        var codec = PalettedContainer.codecRW(BlockState.CODEC, strategy, air);
        var section = new CompoundTag();
        section.putInt("x", 0);
        section.putInt("y", 3);
        section.putInt("z", 0);
        section.put("states", codec.encodeStart(NbtOps.INSTANCE, states).getOrThrow());
        var sections = new ListTag();
        sections.add(section);
        var tag = new CompoundTag();
        tag.putInt("schema", SnapshotRegion.SCHEMA);
        tag.putInt("dataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        tag.put("viewer", viewer.toTag());
        tag.put("destination", destination.toTag());
        tag.putInt("minSectionY", 0);
        tag.putInt("maxSectionY", 16);
        tag.putLongArray("loadedColumns", new long[]{ChunkPos.pack(0, 0)});
        tag.put("sections", sections);
        var position = new Vec3(5, 50.55, 6.2);
        var dto = new SnapshotTexts(position, "CACHED TEXT", 140, 255, 0xff00ffff, (byte) 0,
                Display.BillboardConstraints.CENTER, 0, 0, 1, LightCoordsUtil.FULL_BRIGHT, new Matrix4f());
        var entry = dto.toTag();
        var invalid = entry.copy();
        invalid.putDouble("x", 1_000_000);
        var longer = entry.copy();
        longer.putString("label", "x".repeat(PortalTexts.MAX_TEXT + 1));
        var records = new ListTag();
        if (label) records.add(entry);
        records.add(invalid);
        records.add(longer);
        tag.put("texts", records);
        if (SnapshotDecor.read(tag, 0, 16, Set.of(ChunkPos.pack(0, 0))).texts().size() != (label ? 1 : 0)
                || entry.contains("clickEvent") || entry.contains("entity"))
            throw new AssertionError("Text snapshot validation or visual-only schema failed");
        try {
            var file = Files.createTempFile("portal-display-text-", ".nbt");
            try {
                NbtIo.writeCompressed(tag, file);
                return SnapshotRegion.read(file, viewer, codec);
            } finally {
                Files.deleteIfExists(file);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static int r(int c) { return c >>> 16 & 255; }
    private static int greenValue(int c) { return c >>> 8 & 255; }
    private static int b(int c) { return c & 255; }
    private static boolean green(int c) { return greenValue(c) > 55 && greenValue(c) > 1.6 * r(c) && greenValue(c) > 1.6 * b(c); }
    private static boolean cyan(int c) { return greenValue(c) > 95 && b(c) > 95 && r(c) < 65; }
    private static boolean white(int c) { return r(c) > 145 && greenValue(c) > 145 && b(c) > 145; }
    private static boolean red(int c) { return r(c) > 82 && r(c) > 1.6 * greenValue(c) && r(c) > 1.6 * b(c); }
    private static boolean blue(int c) { return b(c) > 50 && b(c) > 1.6 * greenValue(c) && b(c) > 1.6 * r(c); }
    private static boolean raspberryText(int c) {
        return r(c) > 155 && b(c) > 50 && b(c) < 155 && r(c) > 1.5 * b(c) && greenValue(c) < 80;
    }
}
