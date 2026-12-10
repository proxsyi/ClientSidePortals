package com.versyi.clientsideportals.snapshot;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;

import java.nio.ByteBuffer;

/** Changes only a disposable copy of one synthetic test quad, not the rendered snapshot mesh. */
final class SodiumMagmaPhaseProbe {
    private static final int UV_BINS = 32_768, STRIDE = 28;
    private static final int U = 16, V = 20;

    private SodiumMagmaPhaseProbe() {}

    static ByteBuffer variant(ChunkSectionLayer kind, ByteBuffer original, int atlasWidth, int atlasHeight) {
        if (kind != ChunkSectionLayer.SOLID) return null;
        if (!DefaultVertexFormat.BLOCK.equals(kind.vertexFormat()) || kind.vertexFormat().getVertexSize() != STRIDE)
            throw new AssertionError("Unexpected detached block layout");
        var source = original.slice().order(original.order());
        if (source.remaining() % (4 * STRIDE) != 0) throw new AssertionError("Expected four vertices per terrain quad");
        var result = ByteBuffer.allocateDirect(source.remaining()).order(source.order());
        result.put(source.duplicate()).flip();
        int hits = 0;
        for (int base = 0; base < source.limit(); base += 4 * STRIDE) {
            if (!magmaFront(source, base)) continue;
            hits++;
            replaceUv(source, result, base, U, atlasWidth);
            replaceUv(source, result, base, V, atlasHeight);
        }
        if (hits != 1) throw new AssertionError("Expected exactly one isolated test magma face, found " + hits);
        return result;
    }

    private static boolean magmaFront(ByteBuffer data, int base) {
        int corners = 0;
        for (int i = 0; i < 4; i++) {
            int v = base + i * STRIDE;
            float x = data.getFloat(v), y = data.getFloat(v + 4), z = data.getFloat(v + 8);
            if (z != 10 || x != 7 && x != 8 || y != 3 && y != 4) return false;
            corners |= 1 << ((x == 8 ? 1 : 0) + (y == 4 ? 2 : 0));
        }
        return corners == 15;
    }

    private static void replaceUv(ByteBuffer original, ByteBuffer result, int base, int offset, int extent) {
        float center = 0;
        for (int vertex = 0; vertex < 4; vertex++) center += original.getFloat(base + vertex * STRIDE + offset);
        center *= .25f;
        for (int vertex = 0; vertex < 4; vertex++) {
            int position = base + vertex * STRIDE + offset;
            result.putFloat(position, compactUv(original.getFloat(position), center, extent, 4));
        }
    }

    /**
     * Publicly distributed Sodium 0.9.4 compact UV pack/decode, only as a numeric oracle.
     * GPU-side bias negates the sign packed by CPU; Mac calibration uses 4 subtexel bits.
     */
    static float compactUv(float uv, float center, int atlasExtent, int subtexelBits) {
        int direction = uv < center ? 1 : -1;
        int packed = (Math.round(uv * UV_BINS) + direction) & (UV_BINS - 1);
        double shrink = 1.0 / UV_BINS - 1.0 / (atlasExtent * (1 << subtexelBits));
        return (float) ((double) packed / UV_BINS - direction * shrink);
    }

    static long l1(int[] first, int[] second) {
        long error = 0;
        for (int i = 0; i < first.length; i++) for (int shift = 0; shift <= 16; shift += 8)
            error += Math.abs((first[i] >>> shift & 255) - (second[i] >>> shift & 255));
        return error;
    }
}
