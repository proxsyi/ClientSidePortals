package com.versyi.clientsideportals.render;

import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** Verifies copied render inputs and the exact old shader upload layout, without opening a device. */
public final class PortalDrawRequestCheck {
    public static void verify() {
        var clip = new Matrix4f().translate(2, 3, 4);
        var first = new Vector3f(1, 2, 3);
        var firstUv = new Vector2f(.25f, .75f);
        var quad = new ArrayList<>(List.of(first, new Vector3f(4, 5, 6),
                new Vector3f(7, 8, 9), new Vector3f(10, 11, 12)));
        var uvs = List.of(firstUv, new Vector2f(.5f, .75f), new Vector2f(.5f, .5f), new Vector2f(.25f, .5f));
        var stable = PortalDrawRequest.Geometry.stable(clip, List.of(quad), List.of(uvs));
        var screen = PortalDrawRequest.Geometry.screen(clip, List.of(quad));
        first.set(99, 99, 99);
        firstUv.set(0, 0);
        clip.identity();
        quad.clear();

        var matrix = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder());
        stable.writeClip(matrix);
        check(matrix.getFloat(48) == 2 && matrix.getFloat(52) == 3 && matrix.getFloat(56) == 4,
                "clip matrix must be an immutable, column-major upload");
        check(stable.stable() && !screen.stable() && stable.vertexCount() == 6 && stable.vertexBytes() == 120,
                "four aperture corners must produce exactly two triangles");
        int[] corners = {1, 4, 7, 1, 7, 10};
        float[][] defaultUvs = {{0, 1}, {1, 1}, {1, 0}, {0, 1}, {1, 0}, {0, 0}};
        float[][] fixedUvs = {{.25f, .75f}, {.5f, .75f}, {.5f, .5f}, {.25f, .75f}, {.5f, .5f}, {.25f, .5f}};
        verifyUpload(stable, corners, fixedUvs);
        verifyUpload(screen, corners, defaultUvs);
        var aperture = List.of(new Vector3f(-0.46f, -0.12f, 0.5f), new Vector3f(0.33f, -0.12f, 0.5f),
                new Vector3f(0.33f, 0.36f, 0.5f), new Vector3f(-0.46f, 0.36f, 0.5f));
        var bounded = PortalRasterWindow.fromMask(new Matrix4f(), aperture, 512, 288);
        check(bounded != null && bounded.width() * bounded.height() < 512 * 288 / 3,
                "off-center raster window must stay conservative and bounded");
        check(PortalRasterWindow.fromMask(new Matrix4f().setPerspective(0.9f, 1f, 0.1f, 50f),
                        aperture, 512, 288) == null,
                "unbounded near-plane projection must keep the full target");
        check(PortalDrawRequest.Geometry.screen(clip, java.util.Collections.nCopies(128, aperture)).vertexCount()
                        == 128 * 6,
                "maximum valid mask must keep all geometry");
        try {
            PortalDrawRequest.Geometry.screen(clip, java.util.Collections.nCopies(129, aperture));
            throw new AssertionError("unbounded quad input must fail");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
        try {
            PortalDrawRequest.Geometry.screen(clip, List.of(quad));
            throw new AssertionError("empty aperture quad must fail");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
        try {
            PortalDrawRequest.Geometry.stable(clip,
                    List.of(List.of(new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f())),
                    List.of(List.of(new Vector2f())));
            throw new AssertionError("mismatched aperture UVs must fail");
        } catch (IllegalArgumentException expected) {
            // Expected.
        }
    }

    private static void verifyUpload(PortalDrawRequest.Geometry geometry, int[] corners, float[][] uv) {
        var packed = ByteBuffer.allocateDirect(geometry.vertexBytes()).order(ByteOrder.nativeOrder());
        geometry.writeVertices(packed);
        for (int i = 0; i < corners.length; i++) {
            int at = i * 20;
            check(packed.getFloat(at) == corners[i] && packed.getFloat(at + 4) == corners[i] + 1
                            && packed.getFloat(at + 8) == corners[i] + 2
                            && packed.getFloat(at + 12) == uv[i][0] && packed.getFloat(at + 16) == uv[i][1],
                    "native vertex winding, format or UVs changed at index " + i);
        }
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
