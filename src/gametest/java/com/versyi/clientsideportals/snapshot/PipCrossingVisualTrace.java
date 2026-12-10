package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.pip.PortalPixelPolicy.Framebuffer;
import com.versyi.clientsideportals.transition.PortalTransitions;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Positive fixture only. Native GPU frames are sampled after GUI/HUD blending, not intermediate textures. */
public final class PipCrossingVisualTrace {
    private static final String HOLD = "clientSidePortals.testHoldCreativeArrivalScene";
    private static final String OW = "execute in minecraft:overworld run ";
    private static final int FRAME_BUDGET = 160;
    private static PipCrossingVisualTrace active;
    private final PortalOpening child;
    private final BlockPos endTile;
    private final ArrayList<Frame> arrival = new ArrayList<>(), altered = new ArrayList<>();
    private Frame source;
    private Camera camera;
    private long latest, lastHeld, lastBlend, lastLive;
    private boolean armed, firstNative, oblique;
    private int oldWidth, oldHeight;

    private record Camera(long id, Matrix4f clip, Vec3 eye) {}
    private record Stats(int deepInside, int deepOutside, int foregroundOverlap, int foregroundLeak) {}
    private record Frame(long id, String phase, Framebuffer frame, CompletableFuture<Stats> stats) {}

    PipCrossingVisualTrace(PortalOpening child, BlockPos endTile) {
        this.child = child;
        this.endTile = endTile;
    }

    void install() {
        active = this;
    }

    void camera(LevelRenderContext ctx) {
        if (active != this) return;
        var view = ctx.levelState().cameraRenderState;
        if (view == null || !view.initialized || !view.isFirstPerson) return;
        camera = new Camera(PreviewSession.worldFrameCount(),
                HostProjection.withView(view.projectionMatrix, view.viewRotationMatrix), view.pos);
    }

    public static void afterGameRender() {
        if (active != null) active.measure(Minecraft.getInstance());
    }

    private void measure(Minecraft client) {
        var view = camera;
        if (view == null || view.id <= latest || client.level == null || client.gui.screen() != null) return;
        latest = view.id;
        var target = client.gameRenderer.mainRenderTarget();
        var frame = new Framebuffer(target.width, target.height);
        List<List<org.joml.Vector3fc>> polygons;
        boolean inEnd = client.level.dimension().equals(Level.END);
        if (inEnd) {
            if (source != null && !source.stats.isDone()) return;
            if ((source != null && source.stats.join().deepInside >= 20) || PreviewSession.pipCrossingWitness().size() < 2)
                return;
            var opening = EndPortalPatch.at(client.level, endTile).orElse(null);
            if (opening == null) return;
            var mask = EndViewTransform.Aperture.of(opening);
            polygons = opening.tiles().stream().map(tile -> mask.quad(tile, view.eye)).toList();
        } else {
            if (!client.level.dimension().equals(Level.OVERWORLD) || !armed && !oblique) return;
            var center = NetherViewTransform.center(child);
            polygons = List.of(PreviewSession.mask(child, view.eye, Math.copySign(.126, view.eye.z - center.z)));
        }
        var mask = PipScreenMask.projectTiles(view.clip, polygons, frame, null, PipProjectiveWindow.ROOT);
        if (mask == null || !mask.coverage().onScreen()) return;
        var wall = oblique ? foreground(view, frame) : null;
        String phase = "source";
        if (!inEnd) {
            long held = PortalTransitions.instantPreviewFrameCount();
            long blend = PortalTransitions.instantPreviewBlendCount();
            long live = PreviewSession.pipLiveFrames();
            phase = blend > lastBlend ? "blend" : held > lastHeld ? "held" : live > lastLive ? "live" : "none";
            firstNative |= phase.equals("live");
            lastHeld = held;
            lastBlend = blend;
            lastLive = live;
        }
        if (!inEnd && !oblique && arrival.size() >= FRAME_BUDGET)
            throw new AssertionError("Held-to-live trace exceeded the exact frame budget");
        if (!inEnd && oblique && altered.size() >= FRAME_BUDGET) return;
        var read = new CompletableFuture<Stats>();
        var capture = new Frame(view.id, phase, frame, read);
        if (inEnd) source = capture;
        else if (oblique) altered.add(capture);
        else arrival.add(capture);
        Screenshot.takeScreenshot(target, image -> {
            try (image) {
                int inside = 0, outside = 0, foreground = 0, leak = 0;
                for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
                    int rgb = image.getPixel(x, y), r = rgb >>> 16 & 255, g = rgb >>> 8 & 255, b = rgb & 255;
                    boolean lime = g > 80 && g > r + 35 && r > b + 25;
                    boolean red = r > 65 && r > g + 35 && r > b + 35;
                    if (!lime && (wall == null || !red)) continue;
                    boolean inChild = mask.containsPixel(x, y);
                    if (lime && inChild) inside++;
                    if (lime && !inChild) outside++;
                    if (wall != null && inChild && wall.containsPixel(x, y)) {
                        if (lime) leak++;
                        if (red) foreground++;
                    }
                }
                read.complete(new Stats(inside, outside, foreground, leak));
            } catch (RuntimeException failure) { read.completeExceptionally(failure); }
        });
    }

    void assertSource(ClientGameTestContext ctx) {
        ctx.waitFor(client -> source != null && source.stats.isDone() && source.stats.join().deepInside >= 20, 100);
        var stats = ctx.computeOnClient(client -> source.stats.join());
        if (stats.deepOutside != 0) throw new AssertionError("Deep landmark leaked outside exact End root mask: " + stats);
    }

    void armArrival() {
        lastHeld = PortalTransitions.instantPreviewFrameCount();
        lastBlend = PortalTransitions.instantPreviewBlendCount();
        lastLive = PreviewSession.pipLiveFrames();
        System.setProperty(HOLD, "true");
        armed = true;
    }

    void releaseAfterRealHold(ClientGameTestContext ctx) {
        ctx.waitFor(client -> arrival.stream().filter(item -> item.phase.equals("held")).count() >= 4, 120);
        ctx.runOnClient(client -> System.clearProperty(HOLD));
    }

    void checkObliqueAndAspect(ClientGameTestContext ctx, TestServerContext server) {
        ctx.waitFor(client -> firstNative && arrival.size() >= 7 && arrival.stream().allMatch(f -> f.stats.isDone()), 100);
        var trace = ctx.computeOnClient(client -> {
            armed = false;
            return List.copyOf(arrival);
        });
        boolean held = false, blend = false, live = false;
        long previous = -1;
        for (var frame : trace) {
            var stats = frame.stats.join();
            if ((previous >= 0 && frame.id != previous + 1) || stats.deepInside < 20 || stats.deepOutside != 0
                    || frame.phase.equals("none"))
                throw new AssertionError("Gap, blank or leaked first playable frame " + frame.id + " " + frame.phase + " " + stats);
            previous = frame.id;
            held |= frame.phase.equals("held");
            blend |= frame.phase.equals("blend");
            live |= frame.phase.equals("live");
        }
        if (!held || !blend || !live)
            throw new AssertionError("Missing individual held, blend or live final-frame samples " + trace.stream().map(Frame::phase).toList());

        server.runCommand(OW + "fill 64 85 4 64 88 4 minecraft:red_concrete");
        server.runCommand(OW + "tp @a 66.25 85 1.3 10 0");
        ctx.waitFor(client -> client.level.getBlockState(new BlockPos(64, 85, 4)).is(Blocks.CONCRETE.red())
                && Math.abs(client.player.getYRot() - 10) < 1, 100);
        var old = ctx.computeOnClient(client -> {
            var display = client.getWindow();
            oldWidth = display.getScreenWidth();
            oldHeight = display.getScreenHeight();
            oblique = true;
            var f = client.gameRenderer.mainRenderTarget();
            return new Framebuffer(f.width, f.height);
        });
        ctx.waitFor(client -> altered.stream().anyMatch(item -> item.stats.isDone() && item.stats.join().foregroundOverlap >= 12), 100);
        ctx.runOnClient(client -> {
            if (old.width() >= old.height() * 1.45) client.getWindow().setWindowed(780, 650);
            else client.getWindow().setWindowed(960, 540);
        });
        ctx.waitFor(client -> altered.stream().anyMatch(item -> !item.frame.equals(old)
                && Math.abs(item.frame.width() / (double) item.frame.height() - old.width() / (double) old.height()) > .05
                && item.stats.isDone()), 120);
        var obliqueTrace = ctx.computeOnClient(client -> { oblique = false; return List.copyOf(altered); });
        int views = 0;
        for (var frame : obliqueTrace) {
            if (!frame.stats.isDone()) continue;
            var stats = frame.stats.join();
            if (stats.deepInside < 20 || stats.deepOutside != 0 || stats.foregroundLeak != 0)
                throw new AssertionError("Oblique/resize gap or leak " + frame.id + " " + frame.frame + " " + stats);
            if (stats.foregroundOverlap >= 12) views++;
        }
        if (views < 2) throw new AssertionError("Oblique control did not capture foreground depth overlap in two frames");
        LoggerFactory.getLogger("client_side_portals_test").info(
                "PIP final framebuffer: {} uninterrupted geometric held/blend/live frames, {} oblique/aspect frames, {} foreground-overlap samples",
                trace.size(), obliqueTrace.size(), views);
    }

    private PipScreenMask foreground(Camera view, Framebuffer frame) {
        // Sample strictly inside the declared foreground's face to avoid rasterization disagreements at its boundary.
        var e = view.eye;
        float x = (float) (64.07 - e.x), y = (float) (85.08 - e.y), z = (float) (4 - e.z);
        return PipScreenMask.project(view.clip, List.of(new Vector3f(x, y, z), new Vector3f(x + .86f, y, z),
                new Vector3f(x + .86f, y + 3.84f, z), new Vector3f(x, y + 3.84f, z)), frame, null);
    }

    void close() {
        if (active == this) active = null;
        System.clearProperty(HOLD);
        if (oldWidth > 0 && oldHeight > 0) Minecraft.getInstance().getWindow().setWindowed(oldWidth, oldHeight);
    }
}
