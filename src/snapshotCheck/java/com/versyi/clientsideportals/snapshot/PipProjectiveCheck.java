package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.pip.PortalPixelPolicy;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;

import java.util.ArrayList;
import java.util.List;

/** No Minecraft client, world, textures or GPU required. */
final class PipProjectiveCheck {
    private static final PortalPixelPolicy.Framebuffer FRAME = new PortalPixelPolicy.Framebuffer(854, 480);

    static void verify() {
        var aperture = new EndViewTransform.Aperture(2, 4, 3, 3, 1.25);
        var camera = new Vec3(3.1, 4.85, 1.9);
        var clip = look(new Vec3(3.5, 1.25, 5.5).subtract(camera));
        var map = PipProjectiveWindow.ROOT.throughEnd(clip, aperture, camera);
        require(map != null, "valid oblique world aperture");

        // Compare the composed result with direct 3D projection of actual tile-aligned coordinates.
        var sample = new Vec3(3.8, 1.25, 4.75);
        double x = (sample.x - aperture.minX()) / aperture.columns() * 2 - 1;
        double y = (1 - (sample.z - aperture.minZ()) / aperture.rows()) * 2 - 1;
        var expected = new Vector4f((float) (sample.x - camera.x), (float) (sample.y - camera.y),
                (float) (sample.z - camera.z), 1).mul(clip);
        var actual = map.project(x, y, 1);
        close(actual.x / actual.z, expected.x / expected.w, "off-axis X uses changed clip w");
        close(actual.y / actual.z, expected.y / expected.w, "world-anchored stable V orientation");
        var local = map.back(actual.x / actual.z, actual.y / actual.z);
        close(local.x / local.z, x, "backprojection preserves the sight ray X");
        close(local.y / local.z, y, "backprojection preserves the sight ray Y");

        // Model two disjoint columns of actual painted tiles, not a rectangular apparent opening.
        var tiles = new ArrayList<List<Vector3fc>>();
        for (int row = 4; row <= 6; row++) {
            tiles.add(aperture.quad(new BlockPos(2, 1, row), camera));
            tiles.add(aperture.quad(new BlockPos(4, 1, row), camera));
        }
        var visible = PipScreenMask.projectTiles(clip, tiles, FRAME, null, PipProjectiveWindow.ROOT);
        require(visible != null && visible.coverage().onScreen(), "both independent tile columns visible");
        var gap = PipScreenMask.projectTiles(new Matrix4f(), List.of(quad(-.2f, -.2f, .2f, .2f)), FRAME, visible, map);
        require(gap != null && !gap.coverage().onScreen(), "a nested view in the missing centre tile is not drawn");
        var side = PipScreenMask.projectTiles(new Matrix4f(), List.of(quad(-.8f, -.2f, -.5f, .2f)), FRAME, visible, map);
        require(side != null && side.coverage().onScreen() && side.coverage().coveredPixels() < visible.coverage().coveredPixels(),
                "a valid side tile remains after clipping through both windows");
        var bounds = side.boundsIn(map, FRAME);
        require(bounds != null, "visible projection back into child's viewport stays nondegenerate");
        close(bounds.left(), -.8, "look ray bounds measured in local stable UV, not root X");
        close(bounds.right(), -.5, "right ray bound is recoverable from clipped root polygon");

        var second = new EndViewTransform.Aperture(5, 8, 3, 3, .75);
        var secondEye = new Vec3(6.2, 3.5, 7.0);
        var secondClip = look(new Vec3(6.5, .75, 9.5).subtract(secondEye));
        var secondMap = PipProjectiveWindow.ROOT.throughEnd(secondClip, second, secondEye);
        var composed = map.throughEnd(secondClip, second, secondEye);
        require(secondMap != null && composed != null, "two valid independent stable apertures");
        var intermediate = secondMap.project(.31, -.47, 1);
        var viaBoth = map.project(intermediate.x, intermediate.y, intermediate.z);
        var viaComposition = composed.project(.31, -.47, 1);
        close(viaBoth.x / viaBoth.z, viaComposition.x / viaComposition.z, "compose exact nested perspective X");
        close(viaBoth.y / viaBoth.z, viaComposition.y / viaComposition.z, "compose exact nested perspective Y");
    }

    private static Matrix4f look(Vec3 direction) {
        return new Matrix4f().perspective((float) Math.toRadians(70), 854f / 480f, 640, .05f, true)
                .lookAt(0, 0, 0, (float) direction.x, (float) direction.y, (float) direction.z, 0, 1, 0);
    }

    private static List<Vector3f> quad(float l, float b, float r, float t) {
        return List.of(new Vector3f(l, b, .5f), new Vector3f(r, b, .5f),
                new Vector3f(r, t, .5f), new Vector3f(l, t, .5f));
    }

    private static void close(double got, double expected, String label) {
        require(Math.abs(got - expected) < .00003, label + ": expected " + expected + ", got " + got);
    }

    private static void require(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
