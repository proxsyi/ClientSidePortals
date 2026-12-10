package com.versyi.clientsideportals.snapshot;

import java.lang.foreign.MemorySegment;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkTrackingView;

/** Exact resident selection, with a bounded reusable FFM block per preview. */
final class ResidentVisibility {
    private ResidentVisibility() {}

    static final class Batch {
        private final SectionPos[] order = new SectionPos[NativeScreenPlanes.BATCH_CAPACITY];
        private final float[] positions = new float[order.length * 3];
        private final MemorySegment points = MemorySegment.ofArray(positions);

        void collect(Iterable<SectionPos> candidates, List<SectionPos> output, SectionPos anchor,
                     int chunkX, int chunkZ, int distance, ApertureSectionCull.Planes planes) {
            int count = 0;
            for (var section : candidates) {
                if (!ChunkTrackingView.isInViewDistance(chunkX, chunkZ, distance, section.x(), section.z())) continue;
                order[count] = section;
                int offset = count * 3;
                positions[offset] = (section.x() - anchor.x()) * 16f;
                positions[offset + 1] = (section.y() - anchor.y()) * 16f;
                positions[offset + 2] = (section.z() - anchor.z()) * 16f;
                if (++count == order.length) {
                    flush(output, planes.nativePlanes(), count);
                    count = 0;
                }
            }
            if (count != 0) flush(output, planes.nativePlanes(), count);
        }

        private void flush(List<SectionPos> output, NativeScreenPlanes planes, int count) {
            long visible;
            if (planes == null) {
                visible = -1L;
            } else if (count == 1) {
                visible = planes.intersects(positions[0], positions[1], positions[2]) ? 1L : 0L;
            } else {
                visible = planes.visibleMask(points, 0, count);
            }
            if (count != Long.SIZE) visible &= (1L << count) - 1;
            while (visible != 0) {
                int i = Long.numberOfTrailingZeros(visible);
                output.add(order[i]);
                visible &= visible - 1;
            }
            Arrays.fill(order, 0, count, null);
        }
    }

    /** The resident map changes much less often than the camera matrix. */
    static final class Packed {
        private static final int PACKED_LIMIT = 1024;
        private SectionPos[] order = new SectionPos[0];
        private float[] positions = new float[0];
        private MemorySegment points = MemorySegment.ofArray(positions);
        private Iterable<SectionPos> previous;
        private SectionPos anchor;
        private long revision;
        private int x, z, radius, count;
        private boolean overflow;
        private Batch overflowBatch;

        void collect(Iterable<SectionPos> candidates, List<SectionPos> output, SectionPos anchor,
                     int chunkX, int chunkZ, int distance, ApertureSectionCull.Planes planes, long geometryRevision) {
            if (previous != candidates || !anchor.equals(this.anchor) || geometryRevision != revision
                    || chunkX != x || chunkZ != z || distance != radius) {
                repack(candidates, anchor, chunkX, chunkZ, distance, geometryRevision);
            }
            if (overflow) {
                if (overflowBatch == null) overflowBatch = new Batch();
                overflowBatch.collect(candidates, output, anchor, chunkX, chunkZ, distance, planes);
                return;
            }
            var nativePlanes = planes.nativePlanes();
            for (int offset = 0; offset < count; offset += NativeScreenPlanes.BATCH_CAPACITY) {
                int size = Math.min(NativeScreenPlanes.BATCH_CAPACITY, count - offset);
                long mask;
                if (nativePlanes == null) mask = -1;
                else if (size == 1) {
                    int i = offset * 3;
                    mask = nativePlanes.intersects(positions[i], positions[i + 1], positions[i + 2]) ? 1 : 0;
                } else mask = nativePlanes.visibleMask(points, offset, size);
                if (size != Long.SIZE) mask &= (1L << size) - 1;
                while (mask != 0) {
                    output.add(order[offset + Long.numberOfTrailingZeros(mask)]);
                    mask &= mask - 1;
                }
            }
        }

        private void repack(Iterable<SectionPos> candidates, SectionPos anchor, int chunkX, int chunkZ,
                            int distance, long geometryRevision) {
            int previousCount = count;
            previous = candidates;
            this.anchor = anchor;
            revision = geometryRevision;
            x = chunkX;
            z = chunkZ;
            radius = distance;
            count = 0;
            overflow = false;
            for (var section : candidates) {
                if (!ChunkTrackingView.isInViewDistance(x, z, radius, section.x(), section.z())) continue;
                if (count == PACKED_LIMIT) {
                    overflow = true;
                    Arrays.fill(order, null);
                    count = 0;
                    return;
                }
                if (count == order.length) {
                    int length = Math.max(16, count * 2);
                    order = Arrays.copyOf(order, length);
                    positions = Arrays.copyOf(positions, length * 3);
                    points = MemorySegment.ofArray(positions);
                }
                order[count] = section;
                int i = count++ * 3;
                positions[i] = (section.x() - anchor.x()) * 16f;
                positions[i + 1] = (section.y() - anchor.y()) * 16f;
                positions[i + 2] = (section.z() - anchor.z()) * 16f;
            }
            if (previousCount > count) Arrays.fill(order, count, previousCount, null);
        }
    }

}
