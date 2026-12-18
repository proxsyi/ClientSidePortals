package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.pip.PortalPixelPolicy.Framebuffer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import java.nio.file.Path;
import java.util.List;

final class PipApertureIndexCheck {
    private static final String DIMENSION = "minecraft:the_nether";
    private static final Framebuffer FRAME = new Framebuffer(1600, 900);
    private static final Vector4f OPEN = new Vector4f(0, 0, 0, 1);

    static void verify() throws Exception {
        var probeQuad = List.of(new Vector3f(-.1f, -.1f, 0), new Vector3f(.1f, -.1f, 0),
                new Vector3f(.1f, .1f, 0), new Vector3f(-.1f, .1f, 0));
        var distantQuad = List.of(new Vector3f(.6f, -.1f, 0), new Vector3f(.8f, -.1f, 0),
                new Vector3f(.8f, .1f, 0), new Vector3f(.6f, .1f, 0));
        var distantMask = PipScreenMask.project(new Matrix4f(), distantQuad, FRAME, null);
        var ancestorTrace = new StringBuilder();
        PipScreenMask.projectTiles(new Matrix4f(), List.of(probeQuad), FRAME, distantMask,
                PipProjectiveWindow.ROOT, null, line -> ancestorTrace.append(line));
        require(ancestorTrace.toString().contains("ancestor-mask:1;")
                        && ancestorTrace.toString().contains("visible:0"),
                "projection diagnostics identify ancestor-mask rejection");
        require(ancestorTrace.toString().contains("projected-shape=")
                        && ancestorTrace.toString().contains("ancestor-shape="),
                "projection diagnostics preserve exact root-space polygons before and after ancestor clipping: "
                        + ancestorTrace);
        var exitTrace = new StringBuilder();
        PipScreenMask.projectTiles(new Matrix4f(), List.of(probeQuad), FRAME, null,
                PipProjectiveWindow.ROOT, new Vector4f(1, 0, 0, -2), line -> exitTrace.append(line));
        require(exitTrace.toString().contains("exit-plane:1;")
                        && exitTrace.toString().contains("visible:0"),
                "projection diagnostics identify exit-plane rejection");

        var frame = new PortalOpening(DIMENSION, new BlockPos(6, 1, 1), Direction.Axis.X, 2, 3);
        var snapshot = scene(frame, true);
        var scope = new PortalCacheScope(new Object(), Path.of("fixture"));
        var index = PipApertureIndex.forScene(null, scope, snapshot, 10);
        var eye = new Vec3(0.5, 2.5, 0);
        var front = new Matrix4f().scale(1f / 32, 1f / 8, 0).translate(
                (float) -eye.x, (float) -eye.y, (float) -eye.z);
        var skipped = new CachedPortalRoute.Sighting<>(CachedPortalRoute.NETHER, frame);
        var visible = index.visible(scope, snapshot, 10, "first-depth", Vec3.ZERO, eye, front, OPEN,
                FRAME, null, PipProjectiveWindow.ROOT, skipped);
        require(visible.complete(), "small observed snapshot completed");
        var upright = visible.candidates().stream().filter(p -> p.sighting().opening() instanceof PortalOpening).toList();
        require(upright.size() == 2 && upright.stream().allMatch(p -> p.tiles().size() == 6),
                "both disjoint upright siblings are indexed once each and exactly");
        var first = upright.getFirst();
        require(first.mask().coverage().left() > FRAME.width() * .5
                        && first.mask().coverage().right() < FRAME.width() * .75,
                "off-center sibling falls between legacy 5×5 ray columns");
        require(first.mask().coverage().right() < upright.getLast().mask().coverage().left(),
                "siblings retain independent disjoint masks");
        var clipped = index.visible(scope, snapshot, 10, "first-depth", Vec3.ZERO, eye, front,
                new Vector4f(1, 0, 0, -2), FRAME, null, PipProjectiveWindow.ROOT, skipped);
        var half = clipped.candidates().stream().filter(p -> p.sighting().equals(first.sighting())).findFirst().orElseThrow();
        require(Math.abs(half.mask().coverage().coveredPixels() * 2 - first.mask().coverage().coveredPixels()) < .01,
                "an aperture crossing the parent's exit is conservatively clipped, not dropped or shown through it");

        var repeated = index.visible(scope, snapshot, 10, "repeated-depth", Vec3.ZERO, eye, front, OPEN,
                FRAME, null, PipProjectiveWindow.ROOT, skipped).candidates().getFirst();
        require(repeated.key().aperture().equals(first.key().aperture()) && !repeated.key().equals(first.key()),
                "one exact aperture can have distinct view identities by parent path");

        var above = new Vec3(8.5, 7, 6.5);
        var down = new Matrix4f().scale(.25f, .25f, 0).rotateX((float) (Math.PI * .5)).translate(
                (float) -above.x, (float) -above.y, (float) -above.z);
        var fromAbove = index.visible(scope, snapshot, 10, "top", Vec3.ZERO, above, down, OPEN,
                FRAME, null, PipProjectiveWindow.ROOT, skipped);
        var end = fromAbove.candidates().stream().filter(p -> p.sighting().opening() instanceof EndPortalPatch).toList();
        require(end.size() == 1 && end.getFirst().tiles().size() == 8
                        && !end.getFirst().tiles().contains(new BlockPos(8, 1, 6)),
                "exact End tile set retains its center hole; unknown-boundary patch was not invented");
        require(!end.getFirst().mask().containsPixel(FRAME.width() / 2, FRAME.height() / 2)
                        && end.getFirst().mask().containsPixel(FRAME.width() / 2 - 200, FRAME.height() / 2),
                "integer screenshot pixel center detects an End tile but not the center hole");
        var onlyHole = PipScreenMask.project(new Matrix4f(), List.of(new Vector3f(-.07f, -.07f, 0),
                new Vector3f(.07f, -.07f, 0), new Vector3f(.07f, .07f, 0), new Vector3f(-.07f, .07f, 0)), FRAME, null);
        var holeTrace = new StringBuilder();
        var holeQuery = index.visible(scope, snapshot, 10, "top", Vec3.ZERO, above, down, OPEN, FRAME, onlyHole,
                PipProjectiveWindow.ROOT, skipped, line -> holeTrace.append(line).append('\n'));
        require(holeQuery.candidates().stream().noneMatch(p -> p.sighting().opening() instanceof EndPortalPatch),
                "ancestor wholly inside a hole cannot project a child");
        require(holeTrace.toString().contains("index-query=apertures:4;complete:true")
                        && holeTrace.toString().contains("outcome:zero-coverage"),
                "empty projection diagnostics distinguish indexed apertures clipped by the ancestor mask: " + holeTrace);
        require(index == PipApertureIndex.forScene(index, scope, snapshot, 10), "looking away/back reuses the index");
        require(index != PipApertureIndex.forScene(index, scope, snapshot, 11)
                && !index.visible(scope, snapshot, 11, "dirty", Vec3.ZERO, eye, front, OPEN, FRAME,
                        null, PipProjectiveWindow.ROOT, skipped).complete(), "dirty generation invalidates stale output");
        var newScope = new PortalCacheScope(new Object(), scope.directory());
        require(!index.current(newScope, snapshot, 10)
                && !index.current(scope, scene(frame, false), 10), "world identity and snapshot replacement invalidate independently");
        System.out.println("PIP discovery verified off-grid siblings, exact End hole/unknown edge, parent plane, route scope and generation");
    }

    private static SnapshotRegion scene(PortalOpening frame, boolean both) throws Exception {
        var air = Blocks.AIR.defaultBlockState();
        var palette = new PalettedContainer<BlockState>(air, Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY));
        var nether = Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS, Direction.Axis.X);
        for (int y = 1; y <= 3; y++) {
            for (int x : new int[]{6, 7}) palette.set(x, y, 1, nether);
            for (int x : new int[]{1, 2}) palette.set(x, y, 9, nether);
            if (both) for (int x : new int[]{12, 13}) palette.set(x, y, 9, nether);
        }
        var end = Blocks.END_PORTAL.defaultBlockState();
        for (int z = 5; z <= 7; z++) for (int x = 7; x <= 9; x++) {
            if (x == 8 && z == 6) palette.set(x, 1, z, Blocks.BEDROCK.defaultBlockState());
            else palette.set(x, 1, z, end);
        }
        palette.set(15, 1, 4, end); // Its eastern neighbor is outside of known coverage.
        var capture = new NetherSnapshots.Capture(List.of(new ChunkPos(0, 0)),
                List.of(new NetherSnapshots.Section(0, 0, 0, palette, null)), List.of(), new ListTag(),
                new ListTag(), new ListTag(), new ListTag(), 0, 16, null,
                SnapshotAtmosphere.read(new CompoundTag(), DIMENSION),
                SnapshotLighting.read(new CompoundTag(), DIMENSION), false, CardinalLighting.Type.NETHER, SnapshotWeather.DRY);
        return SnapshotRegion.fromCapture(frame, capture);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
