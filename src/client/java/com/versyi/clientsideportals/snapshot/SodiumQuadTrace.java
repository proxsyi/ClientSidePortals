package com.versyi.clientsideportals.snapshot;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Direction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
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
    public record Scope(ClientLevel level, PortalOpening opening, SectionPos section, long generation) {}
    private static volatile Scope scopedOpening;
    private static final ThreadLocal<Scope> build = new ThreadLocal<>();

    static void watch(ClientLevel level, PortalOpening opening) {
        if (!ENABLED || level == null || opening == null) return;
        var previous = scopedOpening;
        if (previous != null && previous.level == level && previous.opening.equals(opening)) return;
        var first = SectionPos.of(opening.corner());
        var far = SectionPos.of(opening.corner().relative(opening.axis(), opening.width() - 1)
                .above(opening.height() - 1));
        // The experimentally validated adapter only owns one native section.
        scopedOpening = first.equals(far) ? new Scope(level, opening, first, sequence.incrementAndGet()) : null;
    }

    public static void beginBuild() { if (ENABLED) build.set(scopedOpening); }
    public static void endBuild() { if (ENABLED) build.remove(); }
    static Scope currentScope() { return scopedOpening; }
    private static final ConcurrentHashMap<Phase, Sample> samples = new ConcurrentHashMap<>();

    private SodiumQuadTrace() {}

    public static boolean enabled() { return ENABLED; }

    public enum Kind { PORTAL, GLASS, OTHER }
    public enum Phase { NO_GLASS, SAME_SECTION, STOCK_ONLY, SPLIT, OFF }
    private static volatile IndexSample indexSample;
    private static final AtomicLong copies = new AtomicLong(), rewrites = new AtomicLong(),
            modifiedMeshes = new AtomicLong(), readouts = new AtomicLong();
    public static String splitCounters() {
        return "copies=" + copies.get() + ", rewrites=" + rewrites.get() + ", modifiedMeshes=" + modifiedMeshes.get()
                + ", indexReadouts=" + readouts.get();
    }
    public static void copied() { if (phase == Phase.SPLIT) copies.incrementAndGet(); }
    private static volatile Phase phase = Phase.OFF;

    public static void phase(Phase value) { phase = value; }

    public record Owner(Kind kind, long block, Direction.Axis axis) {}
    public record Lineage(Owner owner, int copies) {}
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
        List<Owner> traceOwners();
        int traceSplitWrites();
        void traceOwners(List<Owner> owners, int splitWrites);
    }

    public interface Quad {
        void traceLineage(Lineage owner);
        Lineage traceLineage();
    }

    public record IndexSample(String sorter, int staging, int indexed, int portal, int glass, int unknown,
                              int splitWrites, int reordered, int unindexed) {}
    public static IndexSample indexedSample() { return indexSample; }

    public static void startBlock(BlockPos pos, BlockState state) {
        if (!ENABLED) return;
        owner.remove();
        if (phase == Phase.OFF) return;
        var scope = build.get();
        if (scope == null || !scope.section.equals(SectionPos.of(pos))) return;
        Kind kind = state.is(Blocks.NETHER_PORTAL) ? Kind.PORTAL
                : state.getBlock() instanceof StainedGlassBlock ? Kind.GLASS : Kind.OTHER;
        owner.set(new Owner(kind, pos.asLong(), kind == Kind.PORTAL ? state.getValue(NetherPortalBlock.AXIS) : null));
    }

    public static void endBlock() { if (ENABLED) owner.remove(); }
    public static Owner owner() { return ENABLED ? owner.get() : null; }

    public static void startCopy(boolean translucent) {
        if (ENABLED && translucent && phase != Phase.OFF) merge.set(new Merge(phase, false));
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
        if (target.modified) {
            if (segments.length % 2 != 0) return;
            int vertices = 0;
            for (int i = 0; i < segments.length; i += 2) vertices += segments[i];
            if (vertices < 0 || vertices % 4 != 0 || target.tags.size() > vertices / 4) return;
            while (target.tags.size() < vertices / 4) target.tags.add(null);
            for (var replacement : target.replacements.entrySet()) {
                int slot = replacement.getKey();
                if (slot < 0 || slot >= target.tags.size()) return;
                Lineage lineage = replacement.getValue();
                target.tags.set(slot, lineage == null ? null : lineage.owner());
                if (lineage != null && lineage.copies() > 0) target.splitWrites++;
            }
            if (target.phase == Phase.SPLIT && target.splitWrites > 0)
                mesh.traceOwners(Collections.unmodifiableList(new ArrayList<>(target.tags)), target.splitWrites);
            return;
        }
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

    public static void startModified() {
        if (ENABLED && phase == Phase.SPLIT) {
            modifiedMeshes.incrementAndGet();
            merge.set(new Merge(phase, true));
        }
    }

    public static void markRewrite(int slot, Lineage lineage) {
        if (!ENABLED || slot < 0) return;
        var current = merge.get();
        if (current == null || !current.modified) return;
        rewrites.incrementAndGet();
        if (current.replacements.containsKey(slot)) current.replacements.put(slot, null);
        else current.replacements.put(slot, lineage);
    }

    public static void inspectBuildOutput(Object output) {
        var scope = build.get();
        if (!ENABLED || phase != Phase.SPLIT || output == null || scope == null || scope != scopedOpening
                || scope.level != Minecraft.getInstance().level) return;
        try {
            Class<?> result = output.getClass();
            var actualSection = result.getField("section").get(output);
            if (!scope.section.equals(actualSection.getClass().getMethod("getPosition").invoke(actualSection))) return;
            var meshes = (java.util.Map<?, ?>) result.getField("meshes").get(output);
            if (!Boolean.TRUE.equals(result.getMethod("containsNewIndexData").invoke(output))) return;
            var sorter = result.getMethod("getSorter").invoke(output);
            if (sorter == null) return;
            Class<?> sorterType = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.data.Sorter");
            var indexBuffer = sorterType.getMethod("getIndexBuffer").invoke(sorter);
            if (indexBuffer == null) return;
            var view = (ByteBuffer) indexBuffer.getClass().getMethod("getDirectBuffer").invoke(indexBuffer);
            for (var candidate : meshes.values()) {
                if (!(candidate instanceof Parts mesh) || mesh.traceSplitWrites() <= 0 || mesh.traceOwners() == null)
                    continue;
                inspectLocalIndices(scope, output, sorter, mesh, view);
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            // Unvalidated index stream: no attribution.
        }
    }

    private static void inspectLocalIndices(Scope scope, Object output, Object sorter, Parts mesh, ByteBuffer view) {
        readouts.incrementAndGet();
        var read = view.asReadOnlyBuffer().order(ByteOrder.nativeOrder()).asIntBuffer();
        if (read.remaining() == 0 || read.remaining() % 6 != 0) return;
        var owners = mesh.traceOwners();
        int ordinal = 0, portal = 0, glass = 0, unknown = 0, reordered = 0;
        var seen = new BitSet(owners.size());
        var orderedSlots = new ArrayList<Integer>();
        while (read.hasRemaining()) {
            int base = read.get(), b = read.get(), c = read.get(), d = read.get(), e = read.get(), f = read.get();
            if (base < 0 || base % 4 != 0 || base / 4 >= owners.size() || b != base + 1
                    || c != base + 2 || d != c || e != base + 3 || f != base || seen.get(base / 4)) return;
            int slot = base / 4;
            seen.set(slot);
            orderedSlots.add(slot);
            if (slot != ordinal++) reordered++;
            Owner owner = owners.get(slot);
            if (owner == null) unknown++;
            else if (owner.kind == Kind.PORTAL) portal++;
            else if (owner.kind == Kind.GLASS) glass++;
        }
        if (unknown == 0 && portal > 0 && glass > 0 && reordered > 0) {
            indexSample = new IndexSample(sorter.getClass().getSimpleName(), owners.size(), ordinal, portal, glass, unknown,
                    mesh.traceSplitWrites(), reordered, owners.size() - seen.cardinality());
            SodiumShadowIndexCandidate.prepared(scope, output, sorter, owners, List.copyOf(orderedSlots));
        }
    }

    private static final class Merge {
        private final Phase phase;
        private final ArrayList<Owner> tags = new ArrayList<>();
        private final java.util.Map<Integer, Lineage> replacements = new java.util.HashMap<>();
        private final boolean modified;
        private int splitWrites;
        private boolean invalid;
        private Merge(Phase phase, boolean modified) { this.phase = phase; this.modified = modified; }
    }
}
