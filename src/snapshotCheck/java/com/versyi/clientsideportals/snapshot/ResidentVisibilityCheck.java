package com.versyi.clientsideportals.snapshot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Random;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkTrackingView;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/** CPU-only ordered selection parity and whole-operation benchmark; no GPU or open save. */
public final class ResidentVisibilityCheck {
    private static final SectionPos ANCHOR = SectionPos.of(0, 4, 0);
    private static volatile int observed;
    private static final int VIEWS = 16;

    public static void main(String[] args) {
        if (!NativeScreenPlanes.available()) throw new AssertionError("Bundled Rust geometry is required");
        boolean profile = args.length != 0 && args[0].equals("--benchmark");
        for (int size : new int[]{0, 1, 2, 12, 52, 64, 65, 192, 631, 1024, 2048}) {
            var fixture = new Fixture(size);
            fixture.verify();
            if (profile && size >= 12 && size <= 1024) fixture.benchmark();
        }
        System.out.println("Native resident batches matched scalar Rust and the Java reference in order; multi-section calls = "
                + NativeScreenPlanes.batchCount());
    }

    private enum Mode { JAVA_REFERENCE, RUST_SCALAR, RUST_BATCH, RUST_PACKED, RUST_REPACKED, RUST_MIXED }
    private record View(int chunkX, int chunkZ, int distance, ApertureSectionCull.Planes rust, ReferencePlane[] javaPlanes) {}

    private static final class Fixture {
        private final LinkedHashMap<SectionPos, Boolean> resident = new LinkedHashMap<>();
        private final List<View> views = new ArrayList<>(VIEWS);
        private final ResidentVisibility.Batch batch = new ResidentVisibility.Batch();
        private final ResidentVisibility.Packed packed = new ResidentVisibility.Packed();
        private long revision;
        private int calls;
        private final ArrayList<SectionPos> result = new ArrayList<>();
        private final int size;

        Fixture(int size) {
            this.size = size;
            Random random = new Random(1749613L);
            while (resident.size() < size) {
                // Bounded section positions on both sides of the portal, including distances
                // the current render radius rejects before doing native work.
                var section = SectionPos.of(random.nextInt(-10, 11), random.nextInt(-2, 12), random.nextInt(-11, 12));
                resident.put(section, true);
            }
            for (int i = 0; i < VIEWS; i++) {
                float yaw = (i - VIEWS / 2) * 0.075f;
                var clip = new Matrix4f().perspective(0.85f + 0.01f * i, 1.68f, 160f, 0.1f, true)
                        .rotateYXZ(yaw, 0.15f - 0.018f * i, 0).translate(1.7f - i * 0.1f, 6, 3.3f);
                var bounds = new ApertureSectionCull.Bounds(-0.88f, -0.76f, 0.76f, 0.92f);
                var exit = i % 3 == 0 ? new Vector4f(0, 0, -1, 24) : new Vector4f(0, 0, 1, -1.2f);
                views.add(new View(0, 0, size == 2048 ? 16 : 8,
                        ApertureSectionCull.compile(clip, bounds, exit), referencePlanes(clip, bounds, exit)));
            }
        }

        void verify() {
            for (var view : views) {
                collect(view, Mode.JAVA_REFERENCE);
                var expected = List.copyOf(result);
                collect(view, Mode.RUST_SCALAR);
                if (!expected.equals(result)) throw new AssertionError("scalar clipping mismatch with " + size + " residents");
                long before = NativeScreenPlanes.batchCount();
                collect(view, Mode.RUST_BATCH);
                if (!expected.equals(result)) throw new AssertionError("batched clipping or order mismatch with " + size + " residents");
                if (size >= 12 && NativeScreenPlanes.batchCount() == before)
                    throw new AssertionError("no actual batch calls with " + size + " residents");
                collect(view, Mode.RUST_PACKED);
                if (!expected.equals(result)) throw new AssertionError("ordered packed reuse mismatch");
            }
            if (resident.size() > 1) {
                var removed = resident.keySet().iterator().next();
                resident.remove(removed);
                revision++;
                var view = views.getFirst();
                collect(view, Mode.JAVA_REFERENCE);
                var expected = List.copyOf(result);
                collect(view, Mode.RUST_PACKED);
                if (!expected.equals(result)) throw new AssertionError("revision left stale packed results");
                resident.put(removed, true);
                revision++;
            }
            var base = views.getFirst();
            for (int[] window : new int[][]{{1, 1, 4}, {-3, 2, 8}, {1, 1, 4}, {0, 0, 12}}) {
                var view = new View(window[0], window[1], window[2], base.rust, base.javaPlanes);
                collect(view, Mode.JAVA_REFERENCE);
                var expected = List.copyOf(result);
                collect(view, Mode.RUST_PACKED);
                if (!expected.equals(result)) throw new AssertionError("stale camera-chunk or distance selection");
            }
        }

        private void collect(View view, Mode mode) {
            result.clear();
            if (mode == Mode.RUST_BATCH) {
                batch.collect(resident.keySet(), result, ANCHOR, view.chunkX, view.chunkZ, view.distance, view.rust);
                return;
            }
            if (mode == Mode.RUST_PACKED || mode == Mode.RUST_REPACKED || mode == Mode.RUST_MIXED) {
                if (mode == Mode.RUST_REPACKED || mode == Mode.RUST_MIXED && (++calls & 7) == 0) revision++;
                packed.collect(resident.keySet(), result, ANCHOR, view.chunkX, view.chunkZ, view.distance,
                        view.rust, revision);
                return;
            }
            for (var section : resident.keySet()) {
                if (!ChunkTrackingView.isInViewDistance(view.chunkX, view.chunkZ, view.distance, section.x(), section.z())) continue;
                float x = (section.x() - ANCHOR.x()) * 16f;
                float y = (section.y() - ANCHOR.y()) * 16f;
                float z = (section.z() - ANCHOR.z()) * 16f;
                if (mode == Mode.RUST_SCALAR ? view.rust.intersects(x, y, z) : referenceAccepts(view.javaPlanes, x, y, z))
                    result.add(section);
            }
        }

        private double measure(Mode mode, int repeats) {
            long start = System.nanoTime();
            int accepted = 0;
            for (int n = 0; n < repeats; n++) {
                collect(views.get(n % VIEWS), mode);
                accepted += result.size();
            }
            observed = accepted;
            return (System.nanoTime() - start) / (double) (repeats * size);
        }

        void benchmark() {
            var modes = Mode.values();
            int repeats = Math.max(2000, 600_000 / size);
            for (int warmup = 0; warmup < 4; warmup++)
                for (var mode : modes) measure(mode, repeats);
            var samples = new double[modes.length][9];
            for (int i = 0; i < 9; i++)
                for (int j = 0; j < modes.length; j++) {
                    int k = (i + j) % modes.length;
                    samples[k][i] = measure(modes[k], repeats);
                }
            for (double[] mode : samples) Arrays.sort(mode);
            System.out.printf("%4d residents: ns/candidate median Java %.2f, Rust scalar %.2f, Rust batch %.2f, "
                            + "Rust cached %.2f, Rust rebuild %.2f, Rust mixed (1/8 rebuilds) %.2f%n",
                    size, samples[0][4], samples[1][4], samples[2][4], samples[3][4], samples[4][4], samples[5][4]);
        }
    }

    /** Prior Java broad phase, test-only and intentionally independent of the Rust bridge. */
    private record ReferencePlane(double x, double y, double z, double d) {
        ReferencePlane diff(double self, ReferencePlane other, double scale) {
            return new ReferencePlane(self * x - scale * other.x, self * y - scale * other.y, self * z - scale * other.z,
                    self * d - scale * other.d);
        }

        ReferencePlane withMargin() {
            return new ReferencePlane(x, y, z, d + 0.75 * (Math.abs(x) + Math.abs(y) + Math.abs(z)));
        }

        boolean outside(float x0, float y0, float z0) {
            double a = x * (x >= 0 ? x0 + 16.0 : x0);
            double b = y * (y >= 0 ? y0 + 16.0 : y0);
            double c = z * (z >= 0 ? z0 + 16.0 : z0);
            return a + b + c + d < -(1e-5 + (Math.abs(a) + Math.abs(b) + Math.abs(c) + Math.abs(d)) * 1e-6);
        }
    }

    private static ReferencePlane[] referencePlanes(Matrix4f m, ApertureSectionCull.Bounds b, Vector4f exit) {
        var w = new ReferencePlane(m.m03(), m.m13(), m.m23(), m.m33());
        var x = new ReferencePlane(m.m00(), m.m10(), m.m20(), m.m30());
        var y = new ReferencePlane(m.m01(), m.m11(), m.m21(), m.m31());
        return new ReferencePlane[]{new ReferencePlane(exit.x, exit.y, exit.z, exit.w).withMargin(),
                w.diff(1, new ReferencePlane(0, 0, 0, 1.0e-4f), 1).withMargin(),
                x.diff(1, w, b.left()).withMargin(), w.diff(b.right(), x, 1).withMargin(),
                y.diff(1, w, b.bottom()).withMargin(), w.diff(b.top(), y, 1).withMargin()};
    }

    private static boolean referenceAccepts(ReferencePlane[] planes, float x, float y, float z) {
        // Preserve the old unrolled support test to avoid handicapping the Java baseline.
        return !planes[0].outside(x, y, z) && !planes[1].outside(x, y, z) && !planes[2].outside(x, y, z)
                && !planes[3].outside(x, y, z) && !planes[4].outside(x, y, z) && !planes[5].outside(x, y, z);
    }
}
