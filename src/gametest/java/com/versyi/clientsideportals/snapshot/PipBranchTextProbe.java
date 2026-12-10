package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Display.TextDisplay;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;

/** Literal display glyph and preserved plaque color in the final, actually composed host framebuffer. */
@SuppressWarnings("UnstableApiUsage")
final class PipBranchTextProbe {
    static final boolean ENABLED = Boolean.getBoolean("clientSidePortals.testPipBranchText");
    static final Label NEAR = new Label("minecraft:overworld", "CSP_NEAR", new Vec3(26, 152.0, 20), 0xffffc120);
    static final Label LEAF = new Label("minecraft:the_nether", "CSP_LEAF", new Vec3(-7.5, 152.0, 43), 0xffff2060);
    private static final BlockPos BLOCKER = new BlockPos(0, 152, -1);

    record Label(String dimension, String text, Vec3 position, int background) {}
    private record Raster(int w, int h, int[] pixels) {}
    private record Plaque(int colored, int outside, int glyphs) {}

    private PipBranchTextProbe() {}

    static void create(TestServerContext server) {
        for (var label : new Label[]{NEAR, LEAF}) {
            var pos = label.position;
            server.runCommand("execute in " + label.dimension + " run summon minecraft:text_display "
                    + pos.x + " " + pos.y + " " + pos.z + " {Tags:[\"" + label.text
                    + "\"],text:{text:\"" + label.text + "\",color:\"white\"},background:" + label.background
                    + ",interpolation_duration:0,billboard:\"center\",view_range:2f,brightness:{block:15,sky:15},"
                    + "transformation:{scale:[3f,3f,3f],translation:[0f,0f,0f],left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f]}}");
        }
    }

    static void removeLive(TestServerContext server) {
        for (var label : new Label[]{NEAR, LEAF})
            server.runCommand("execute in " + label.dimension + " run kill @e[type=minecraft:text_display,tag=" + label.text + "]");
    }

    static boolean hasLive(Minecraft client, Label label) {
        if (client.level == null || !client.level.dimension().identifier().toString().equals(label.dimension)) return false;
        for (var entity : client.level.entitiesForRendering())
            if (entity instanceof TextDisplay && entity.position().distanceToSqr(label.position) < .01) return true;
        return false;
    }

    static void requireCaptured(CompoundTag root, Label label) {
        var records = root.getListOrEmpty("texts");
        for (int i = 0; i < records.size(); i++) {
            var value = records.getCompoundOrEmpty(i);
            if (value.getStringOr("label", "").equals(label.text)
                    && value.getIntOr("background", 0) == label.background) return;
        }
        throw new AssertionError("Did not capture the actual observed display at " + label.position + ": " + label.text);
    }

    static void assertNoHostLabels(ClientGameTestContext context) {
        context.waitFor(c -> !hasLive(c, NEAR) && !hasLive(c, LEAF), 80);
        var baseline = render(context);
        for (var pixel : baseline.pixels)
            if (rose(pixel) || gold(pixel)) throw new AssertionError("A host color contaminates the label-only proof");
    }

    static void verifyText(ClientGameTestContext context, PreviewSession.PipBranchProof near,
                           PreviewSession.PipBranchProof leaf, String name) {
        var image = render(context);
        var gold = plaque(image, near, leaf, false);
        var rose = plaque(image, leaf, near, true);
        require(gold, near != null, "near sibling");
        require(rose, leaf != null, "deep leaf");
        PortalShowcaseCapture.still(context, name);
        LoggerFactory.getLogger("client_side_portals_test").info("{}: near {}, leaf {}", name, gold, rose);
    }

    static void verifyForeground(ClientGameTestContext context, TestServerContext server,
                                 PreviewSession.PipBranchProof near, PreviewSession.PipBranchProof leaf) {
        var baseline = render(context);
        require(plaque(baseline, near, leaf, false), true, "near sibling");
        require(plaque(baseline, leaf, near, true), true, "deep leaf");
        PortalShowcaseCapture.still(context, "pip-text-separated-branches");
        // A real host block is closer than the root aperture. Cover the
        // right ray while leaving the left (deep) positive as a control.
        server.runCommand("fill 0 151 -1 0 153 -1 minecraft:blue_concrete");
        try {
            context.waitFor(c -> c.level.getBlockState(BLOCKER).is(Blocks.CONCRETE.blue())
                    && c.levelRenderer.isSectionCompiledAndVisible(BLOCKER, 0), 120);
            var covered = render(context);
            if (covered.w != baseline.w || covered.h != baseline.h)
                throw new AssertionError("Viewport changed during the paired foreground witness");
            int overlap = 0, original = 0;
            for (int y = 0; y < covered.h; y++) for (int x = 0; x < covered.w; x++) {
                int i = x + y * covered.w;
                if (near.mask().containsPixel(x,y) && gold(baseline.pixels[i])) {
                    original++;
                    if (blue(covered.pixels[i])) overlap++;
                }
            }
            var remaining = plaque(covered, near, leaf, false);
            if (overlap < 20 || overlap < original / 2
                    || remaining.colored > original - overlap || remaining.outside != 0)
                throw new AssertionError("Opaque foreground failed to clip the right plaque: "
                        + overlap + "/" + original + " backed by host blue; " + remaining);
            require(plaque(covered, leaf, near, true), true, "unoccluded deep control");
            PortalShowcaseCapture.still(context, "pip-text-native-foreground");
            LoggerFactory.getLogger("client_side_portals_test").info(
                    "Nested labels respected native foreground: blue host wrote {}/{} former right plaque pixels", overlap, original);
        } finally {
            server.runCommand("fill 0 151 -1 0 153 -1 minecraft:air");
            context.waitFor(c -> c.level.getBlockState(BLOCKER).isAir()
                    && c.levelRenderer.isSectionCompiledAndVisible(BLOCKER, 0), 120);
        }
        verifyText(context, near, leaf, "pip-text-foreground-removed");
    }

    private static void require(Plaque sample, boolean expected, String role) {
        if (sample.outside != 0 || expected && (sample.colored < 12 || sample.glyphs < 4)
                || !expected && (sample.colored != 0 || sample.glyphs != 0))
            throw new AssertionError("Nested " + role + " glyph/plaque missing, escaped viewport or wrong sibling: " + sample);
    }

    private static Plaque plaque(Raster image, PreviewSession.PipBranchProof expected,
                                 PreviewSession.PipBranchProof other, boolean isRose) {
        int inside = 0, outside = 0, minX = image.w, minY = image.h, maxX = -1, maxY = -1;
        for (int y = 0; y < image.h; y++) for (int x = 0; x < image.w; x++) {
            int p = image.pixels[x + y * image.w];
            if (!(isRose ? rose(p) : gold(p))) continue;
            if (expected == null || !expected.mask().containsPixel(x,y) || other != null && other.mask().containsPixel(x,y)) {
                outside++;
                continue;
            }
            inside++;
            minX = Math.min(minX, x); minY = Math.min(minY, y);
            maxX = Math.max(maxX, x); maxY = Math.max(maxY, y);
        }
        int glyphs = 0;
        // White glyph pixels within the observed plaque footprint are distinct
        // from the colored geometry markers and cannot satisfy plaque color alone.
        for (int y = minY; y <= maxY; y++) for (int x = minX; x <= maxX; x++)
            if (expected.mask().containsPixel(x,y) && white(image.pixels[x + y * image.w])) glyphs++;
        return new Plaque(inside, outside, glyphs);
    }

    private static Raster render(ClientGameTestContext context) {
        var result = new CompletableFuture<Raster>();
        context.runOnClient(client -> Screenshot.takeScreenshot(client.gameRenderer.mainRenderTarget(), image -> {
            try (image) { result.complete(new Raster(image.getWidth(), image.getHeight(), image.getPixels())); }
            catch (RuntimeException error) { result.completeExceptionally(error); }
        }));
        context.waitFor(client -> result.isDone(), 120);
        return result.join();
    }

    private static int red(int p) { return p >>> 16 & 255; }
    private static int green(int p) { return p >>> 8 & 255; }
    private static int blueComponent(int p) { return p & 255; }
    private static boolean rose(int p) {
        return red(p) > 140 && green(p) < 84 && blueComponent(p) > 58 && red(p) > blueComponent(p) * 1.55;
    }
    private static boolean gold(int p) {
        return red(p) > 162 && green(p) > 105 && red(p) > green(p) * 1.12 && blueComponent(p) < green(p) * .38;
    }
    private static boolean blue(int p) {
        return blueComponent(p) > 50 && blueComponent(p) > Math.max(red(p), green(p)) * 1.5;
    }
    private static boolean white(int p) { return Math.min(red(p), Math.min(green(p), blueComponent(p))) > 170; }
}
