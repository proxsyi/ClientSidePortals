package com.versyi.clientsideportals.snapshot;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Fixture-only owner sidecar. It never requests or changes any renderer operation. */
public final class SodiumQuadTrace {
    private static final boolean ENABLED = FabricLoader.getInstance().isDevelopmentEnvironment()
            && Boolean.getBoolean("clientSidePortals.measureSodiumQuadProvenance")
            && FabricLoader.getInstance().getModContainer("sodium").filter(
                    mod -> mod.getMetadata().getVersion().getFriendlyString().equals("0.9.2+mc26.3")).isPresent();
    private static final ThreadLocal<Owner> owner = new ThreadLocal<>();
    private static final ThreadLocal<Merge> merge = new ThreadLocal<>();
    private static final AtomicLong sequence = new AtomicLong();
    private static final ConcurrentHashMap<Phase, Sample> samples = new ConcurrentHashMap<>();

    private SodiumQuadTrace() {}

    public static boolean enabled() { return ENABLED; }

    public enum Kind { PORTAL, GLASS, OTHER }
    public enum Phase { NO_GLASS, SAME_SECTION, STOCK_ONLY, OFF }
    private static volatile Phase phase = Phase.OFF;

    public static void phase(Phase value) { phase = value; }

    public record Owner(Kind kind, long block) {}
    public record Tag(int vertex, Owner owner) {}
    public record Run(int firstQuad, int quadCount, Kind kind) {}
    public record Sample(long generation, int quads, int portal, int glass, int unknown, int mixedSegments,
                         List<Run> runs) {}

    public interface Slice {
        int traceVertexCount();
        int traceStride();
        List<Tag> traceTags();
    }

    public interface Parts {
        int[] traceVertexSegments();
    }

    public static void startBlock(BlockPos pos, BlockState state) {
        if (!ENABLED) return;
        owner.remove();
        if (phase == Phase.OFF) return;
        // Restrict work to the exact isolated Overworld fixture section. The
        // renderer classifies by actual source state, not geometry/color/UV.
        if (pos.getX() < 0 || pos.getX() >= 16 || pos.getY() < 80 || pos.getY() >= 96
                || pos.getZ() < 0 || pos.getZ() >= 16) return;
        Kind kind = state.is(Blocks.NETHER_PORTAL) ? Kind.PORTAL
                : state.is(Blocks.STAINED_GLASS.cyan()) ? Kind.GLASS : Kind.OTHER;
        owner.set(new Owner(kind, pos.asLong()));
    }

    public static void endBlock() { if (ENABLED) owner.remove(); }
    public static Owner owner() { return ENABLED ? owner.get() : null; }

    public static void startCopy(boolean translucent) {
        if (ENABLED && translucent && phase != Phase.OFF) merge.set(new Merge(phase));
    }

    public static void addSlice(Object object, int bytes) {
        if (!ENABLED) return;
        var target = merge.get();
        if (target == null) return;
        if (!(object instanceof Slice slice) || slice.traceVertexCount() % 4 != 0
                || slice.traceVertexCount() * slice.traceStride() != bytes) {
            target.invalid = true;
            return;
        }
        int quads = slice.traceVertexCount() / 4;
        int cursor = 0;
        for (Tag tag : slice.traceTags()) {
            if (tag.vertex < 0 || tag.vertex % 4 != 0 || tag.vertex / 4 < cursor || tag.vertex / 4 >= quads) {
                target.invalid = true;
                return;
            }
            int next = tag.vertex / 4;
            while (cursor < next) { target.tags.add(null); cursor++; }
            target.tags.add(tag.owner);
            cursor++;
        }
        while (cursor++ < quads) target.tags.add(null);
    }

    public static void finish(Object object) {
        if (!ENABLED) return;
        var target = merge.get();
        merge.remove();
        if (target == null || target.invalid || !(object instanceof Parts mesh) || target.tags.isEmpty()) return;
        int offset = 0, mixed = 0;
        int[] segments = mesh.traceVertexSegments();
        for (int index = 0; index < segments.length; index += 2) {
            int count = segments[index];
            if (count % 4 != 0 || count < 0 || offset + count / 4 > target.tags.size()) return;
            boolean portal = false, glass = false;
            for (int i = 0; i < count / 4; i++) {
                Owner tag = target.tags.get(offset++);
                if (tag == null) continue;
                portal |= tag.kind == Kind.PORTAL;
                glass |= tag.kind == Kind.GLASS;
            }
            if (portal && glass) mixed++;
        }
        if (offset != target.tags.size()) return;
        int portal = 0, glass = 0, unknown = 0;
        var runs = new ArrayList<Run>();
        Kind current = null;
        int runStart = 0;
        for (int i = 0; i < target.tags.size(); i++) {
            Owner tag = target.tags.get(i);
            if (tag == null) unknown++;
            else if (tag.kind == Kind.PORTAL) portal++;
            else if (tag.kind == Kind.GLASS) glass++;
            Kind next = tag == null ? null : tag.kind;
            if (current != next) {
                if (current != null) runs.add(new Run(runStart, i - runStart, current));
                runStart = i;
                current = next;
            }
        }
        if (current != null) runs.add(new Run(runStart, target.tags.size() - runStart, current));
        if (portal == 0) return;
        var sample = new Sample(sequence.incrementAndGet(), target.tags.size(), portal, glass, unknown, mixed,
                List.copyOf(runs));
        if (phase == target.phase) samples.put(target.phase, sample);
    }

    public static Sample sample(Phase phase) { return samples.get(phase); }

    public static void unsupportedModified() {
        // No correspondence is asserted for geometry rewritten by UpdatedQuadsList.
        if (ENABLED) merge.remove();
    }

    private static final class Merge {
        private final Phase phase;
        private final ArrayList<Owner> tags = new ArrayList<>();
        private boolean invalid;
        private Merge(Phase phase) { this.phase = phase; }
    }
}
