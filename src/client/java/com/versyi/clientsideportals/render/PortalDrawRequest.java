package com.versyi.clientsideportals.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector2fc;
import org.joml.Vector3fc;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;

/**
 * A fully prepared aperture draw. CPU geometry is defensively copied; the color/depth
 * frames and optional film texture are borrowed on the render thread until submission.
 * The source texture carries the destination visuals without exposing dimension identity,
 * routing, capture, clock, shader-pack state or nesting decisions to this renderer.
 */
public record PortalDrawRequest(RenderTarget source, RenderTarget target, Geometry geometry,
                                float reveal, Film film, PortalCrop.ScreenSampling cropSampling) {
    public PortalDrawRequest {
        Objects.requireNonNull(source);
        Objects.requireNonNull(target);
        Objects.requireNonNull(geometry);
        Objects.requireNonNull(film);
        if (source == target || !target.hasDepth())
            throw new IllegalArgumentException("Compositing requires separate targets and target depth");
    }

    public static PortalDrawRequest screen(RenderTarget source, RenderTarget target, Matrix4fc clip,
            List<? extends List<? extends Vector3fc>> quads, float reveal) {
        return screen(source, target, clip, quads, reveal, Film.NONE);
    }

    public static PortalDrawRequest screen(RenderTarget source, RenderTarget target, Matrix4fc clip,
            List<? extends List<? extends Vector3fc>> quads, float reveal, Film film) {
        return new PortalDrawRequest(source, target, Geometry.screen(clip, quads), reveal, film, null);
    }

    public static PortalDrawRequest cropScreen(RenderTarget source, RenderTarget target, Matrix4fc clip,
            List<? extends List<? extends Vector3fc>> quads, PortalCrop.ScreenSampling sampling) {
        return new PortalDrawRequest(source, target, Geometry.screen(clip, quads), 0, Film.NONE, Objects.requireNonNull(sampling));
    }

    public static PortalDrawRequest stable(RenderTarget source, RenderTarget target, Matrix4fc clip,
            List<? extends List<? extends Vector3fc>> quads, List<? extends List<? extends Vector2fc>> uvs) {
        return new PortalDrawRequest(source, target, Geometry.stable(clip, quads, uvs), 0, Film.NONE, null);
    }

    /** Optional already-resolved film material; null atlas means no film. */
    public record Film(GpuTextureView atlas, float u0, float v0, float u1, float v1,
                       float opacity, int columns, int rows) {
        static final Film NONE = new Film(null, 0, 0, 1, 1, 0, 1, 1);
    }

    /** Immutable clip-space input, packed once rather than retaining mutable JOML views. */
    public static final class Geometry {
        private static final int MAX_QUADS = 128;
        private static final int[] TRIANGLES = {0, 1, 2, 0, 2, 3};
        private static final float[] DEFAULT_UV = {0, 1, 1, 1, 1, 0, 0, 0};
        private static final int FLOATS_PER_CORNER = 5;
        private static final int CORNERS_PER_QUAD = 4;
        private final Matrix4f clip;
        private final float[] corners;
        private final boolean stable;

        private Geometry(Matrix4fc clip, List<? extends List<? extends Vector3fc>> quads,
                         List<? extends List<? extends Vector2fc>> uvs) {
            this.clip = new Matrix4f(clip);
            this.stable = uvs != null;
            if (quads.isEmpty() || quads.size() > MAX_QUADS
                    || quads.stream().anyMatch(quad -> quad.size() != CORNERS_PER_QUAD))
                throw new IllegalArgumentException("Compositing requires a bounded list of aperture quads");
            if (stable && (uvs.size() != quads.size()
                    || uvs.stream().anyMatch(quad -> quad.size() != CORNERS_PER_QUAD)))
                throw new IllegalArgumentException("Stable portal UVs must match the aperture quads");
            corners = new float[quads.size() * CORNERS_PER_QUAD * FLOATS_PER_CORNER];
            int at = 0;
            for (int q = 0; q < quads.size(); q++) {
                var quad = quads.get(q);
                for (int vertex = 0; vertex < CORNERS_PER_QUAD; vertex++) {
                    var p = quad.get(vertex);
                    var uv = stable ? uvs.get(q).get(vertex) : null;
                    corners[at++] = p.x();
                    corners[at++] = p.y();
                    corners[at++] = p.z();
                    corners[at++] = uv == null ? DEFAULT_UV[vertex * 2] : uv.x();
                    corners[at++] = uv == null ? DEFAULT_UV[vertex * 2 + 1] : uv.y();
                }
            }
        }

        static Geometry screen(Matrix4fc clip, List<? extends List<? extends Vector3fc>> quads) {
            return new Geometry(clip, quads, null);
        }

        static Geometry stable(Matrix4fc clip, List<? extends List<? extends Vector3fc>> quads,
                               List<? extends List<? extends Vector2fc>> uvs) {
            return new Geometry(clip, quads, Objects.requireNonNull(uvs));
        }

        boolean stable() { return stable; }
        int vertexCount() { return corners.length / (CORNERS_PER_QUAD * FLOATS_PER_CORNER) * TRIANGLES.length; }
        int vertexBytes() { return vertexCount() * FLOATS_PER_CORNER * Float.BYTES; }

        void writeClip(ByteBuffer data) { clip.get(0, data); }

        void writeVertices(ByteBuffer data) {
            final int quadStride = CORNERS_PER_QUAD * FLOATS_PER_CORNER;
            int offset = 0;
            for (int q = 0; q < corners.length; q += quadStride) {
                for (int index : TRIANGLES) {
                    int start = q + index * FLOATS_PER_CORNER;
                    for (int c = 0; c < FLOATS_PER_CORNER; c++) {
                        data.putFloat(offset, corners[start + c]);
                        offset += Float.BYTES;
                    }
                }
            }
        }
    }
}
