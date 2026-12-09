package com.versyi.clientsideportals.snapshot;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Direction;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.block.NetherPortalBlock;
import java.util.HashSet;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.Collection;
import java.util.Map;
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
    private static volatile Scope watched;
    private static final ThreadLocal<Scope> building = new ThreadLocal<>();
    private record Scope(ClientLevel level, PortalOpening portal, Set<SectionPos> sections, long serial) {}
    public record Membership(int selectedQuads, int otherPortalQuads, int unrelatedQuads,
                             int targetTiles, int allTiles, boolean completeOpening, boolean known,
                             SectionPos liveSection, int generation, long scopeSerial) {}
    private record Pending(Scope scope, Object nativeSection, Membership sample) {}
    private static final Map<Object, Pending> pending = Collections.synchronizedMap(new WeakHashMap<>());
    private static final ConcurrentHashMap<SectionPos, Membership> memberships = new ConcurrentHashMap<>();

    public static void watch(ClientLevel level, PortalOpening aperture) {
        var sections = new HashSet<SectionPos>();
        for (int y = 0; y < aperture.height(); y++) {
            for (int x = 0; x < aperture.width(); x++) {
                sections.add(SectionPos.of(aperture.corner().relative(aperture.axis(), x).above(y)));
            }
        }
        memberships.clear();
        pending.clear();
        watched = new Scope(level, aperture, Set.copyOf(sections), sequence.incrementAndGet());
    }

    public static Membership membership(SectionPos requested) { return memberships.get(requested); }
    public static void stopWatching() { watched = null; memberships.clear(); pending.clear(); }
    public static void beginBuild() { if (ENABLED) building.set(watched); }
    public static void endBuild() { if (ENABLED) building.remove(); }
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
        var scope = building.get();
        if (scope == null || !scope.sections.contains(SectionPos.of(pos))) return;
        Kind kind = state.is(Blocks.NETHER_PORTAL) ? Kind.PORTAL : Kind.OTHER;
        owner.set(new Owner(kind, pos.asLong(),
                kind == Kind.PORTAL ? state.getValue(NetherPortalBlock.AXIS) : null));
    }

    public static void endBlock() { if (ENABLED) owner.remove(); }
    public static Owner owner() { return ENABLED ? owner.get() : null; }

    public static void startCopy(boolean translucent) {
        if (ENABLED && translucent && building.get() != null) merge.set(new Merge(phase, false));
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
            if (target.splitWrites > 0)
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
        mesh.traceOwners(Collections.unmodifiableList(new ArrayList<>(target.tags)), 0);
        var sample = new Sample(sequence.incrementAndGet(), target.tags.size(), portal, glass, unknown, mixed,
                List.copyOf(runs));
        if (phase == target.phase) samples.put(target.phase, sample);
    }

    public static Sample sample(Phase phase) { return samples.get(phase); }

    public static void startModified() {
        if (ENABLED && building.get() != null) {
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
        var scope = building.get();
        if (!ENABLED || scope == null || scope != watched || output == null || scope.level != Minecraft.getInstance().level)
            return;
        try {
            Class<?> result = output.getClass();
            Object nativeSection = result.getField("section").get(output);
            var section = (SectionPos) nativeSection.getClass().getMethod("getPosition").invoke(nativeSection);
            if (!scope.sections.contains(section)) return;
            var passClass = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses");
            Object translucent = passClass.getField("TRANSLUCENT").get(null);
            var meshes = (Map<?, ?>) result.getField("meshes").get(output);
            if (!(meshes.get(translucent) instanceof Parts mesh) || mesh.traceOwners() == null) return;
            var owners = mesh.traceOwners();
            int selected = 0, other = 0, unrelated = 0;
            var unique = new HashSet<BlockPos>();
            boolean known = true;
            for (var owner : owners) {
                if (owner == null) { known = false; continue; }
                var pos = BlockPos.of(owner.block());
                if (!SectionPos.of(pos).equals(section)) { known = false; continue; }
                if (owner.kind == Kind.PORTAL) {
                    if (scope.portal.axis() == owner.axis && scope.portal.contains(pos)) {
                        selected++;
                        unique.add(pos);
                    } else other++;
                } else unrelated++;
            }
            // A section can report partial evidence, never an opening-wide
            // ready ticket. Unknown owners always leave stock geometry intact.
            int area = scope.portal.width() * scope.portal.height();
            int buildGeneration = result.getField("submitTime").getInt(output);
            if (scope == watched && scope.level == Minecraft.getInstance().level)
                pending.put(output, new Pending(scope, nativeSection, new Membership(selected, other, unrelated, unique.size(), area,
                        known && unique.size() == area, known, section, buildGeneration, scope.serial)));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            // No publication for untrusted or unexpected backend.
        }
    }

    public static void seePublication(Collection<?> outputs) {
        var scope = watched;
        if (!ENABLED || scope == null || scope.level != Minecraft.getInstance().level) return;
        for (Object output : outputs) {
            try {
                var cls = output.getClass();
                Object nativeSection = cls.getField("section").get(output);
                var pos = (SectionPos) nativeSection.getClass().getMethod("getPosition").invoke(nativeSection);
                if (!scope.sections.contains(pos)) continue;
                memberships.remove(pos);
                var proof = pending.remove(output);
                if (proof == null || proof.scope != scope || proof.nativeSection != nativeSection
                        || proof.sample.generation != cls.getField("submitTime").getInt(output)
                        || Boolean.TRUE.equals(nativeSection.getClass().getMethod("isDisposed").invoke(nativeSection))) continue;
                var passType = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass");
                var passClass = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses");
                Object translucent = passClass.getField("TRANSLUCENT").get(null);
                var region = nativeSection.getClass().getMethod("getRegion").invoke(nativeSection);
                if (region.getClass().getMethod("getStorage", passType).invoke(region, translucent) == null) continue;
                memberships.put(pos, proof.sample);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) { }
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
