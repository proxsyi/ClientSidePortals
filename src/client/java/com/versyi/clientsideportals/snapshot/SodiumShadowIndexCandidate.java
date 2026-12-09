package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.BlockPos;
import com.versyi.clientsideportals.mixin.GlShadowRenderPassAccess;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import java.nio.IntBuffer;
import org.lwjgl.PointerBuffer;
import net.minecraft.core.Direction;
import java.util.Collections;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Detached CPU-only alternate index image; no GPU API, no renderer writes. */
public final class SodiumShadowIndexCandidate {
    private static final boolean ENABLED = Boolean.getBoolean("clientSidePortals.measureSodiumShadowIndexCandidate")
            && SodiumQuadTrace.enabled();
    private static final Map<Object, Prepared> pending = Collections.synchronizedMap(new WeakHashMap<>());
    private static final boolean WITNESS = Boolean.getBoolean("clientSidePortals.measureSodiumShadowGlWitness");
    private static Publication active;
    private static long actualShadowCommands, actualRegularCommands, exactShadowFrames, matchingRegionBatches, sameRegionDuplicates;
    private static int largestBatch;
    private static long published, denied, offered, matched;
    private static int removed, retained, glassKept;

    private SodiumShadowIndexCandidate() {}
    public static boolean enabled() { return ENABLED; }
    public record Counts(long published, long denied, long offered, long matched, int removed, int retained, int glassKept) {}
    public static Counts counts() { return new Counts(published, denied, offered, matched, removed, retained, glassKept); }

    private record Prepared(Object section, Object data, Object sorter, int submitTime,
                            List<SodiumQuadTrace.Owner> owners, List<Integer> orderedSlots) {}
    private record Allocation(long pointer, long vertex, long element, long vertices, GpuBuffer index, GpuBuffer geometry) {}
    public record Witness(long shadowCommands, long regularCommands, long exactShadowFrames, long matchingRegionBatches,
                          long duplicates, int largestBatch) {}
    public static Witness witness() {
        return new Witness(actualShadowCommands, actualRegularCommands, exactShadowFrames, matchingRegionBatches,
                sameRegionDuplicates, largestBatch);
    }

    private static Candidate observedDraw;

    public static void auditActualBatch(RenderPass pass, PointerBuffer offsets, IntBuffer counts, IntBuffer bases, int draws) {
        if (!ENABLED || !WITNESS || active == null || !(pass instanceof GlShadowRenderPassAccess access)
                || !access.csp$passBackend().getClass().getName().equals("com.mojang.renderpearl.backend.opengl.GlRenderPass")
                || access.csp$originalVertices()[0] == null || offsets.remaining() < draws
                || counts.remaining() < draws || bases.remaining() < draws) return;
        var allocation = active.allocation;
        if (access.csp$originalIndex() != allocation.index
                || access.csp$originalVertices()[0].buffer() != allocation.geometry
                || access.csp$originalVertices()[0].offset() != 0) return;
        matchingRegionBatches++;
        int matches = 0;
        for (int i = 0; i < draws; i++) {
            if (offsets.get(offsets.position() + i) == allocation.element * 4L
                    && Integer.toUnsignedLong(bases.get(bases.position() + i)) == allocation.vertex
                    && Integer.toUnsignedLong(counts.get(counts.position() + i)) == allocation.vertices / 4L * 6L) matches++;
        }
        if (matches > 1) sameRegionDuplicates++;
        if (matches != 1) return;
        largestBatch = Math.max(largestBatch, draws);
        if (!IrisRenderBridge.realShadow()) {
            actualRegularCommands++;
            return;
        }
        actualShadowCommands++;
        if (offeredThisFrame != null && active == offeredThisFrame.publication && observedDraw == null)
            observedDraw = offeredThisFrame;
    }
    private record Publication(Prepared prepared, Allocation allocation) {}
    private record Candidate(Publication publication, PreviewSession.ShadowProof permit, int[] isolatedIndices) {}

    private static Candidate offeredThisFrame;

    static void prepared(Object output, Object sorter, List<SodiumQuadTrace.Owner> owners, List<Integer> orderedSlots) {
        if (!ENABLED || owners.size() != orderedSlots.size()
                || !sorter.getClass().getSimpleName().equals("DynamicBSPSorter")) return;
        try {
            var type = output.getClass();
            pending.put(output, new Prepared(type.getField("section").get(output), type.getField("translucentData").get(output),
                    sorter, type.getField("submitTime").getInt(output), owners, orderedSlots));
        } catch (ReflectiveOperationException | LinkageError ignored) { }
    }

    /** Observes an upload batch only after Sodium has accepted and installed it. */
    public static void seePublication(Collection<?> outputs) {
        if (!ENABLED) return;
        for (var output : outputs) {
            try {
                Object section = output.getClass().getField("section").get(output);
                var prepared = pending.remove(output);
                // Any new upload (including sort-only updates) invalidates the old candidate.
                if (active != null && active.prepared.section == section) active = null;
                if (prepared == null || prepared.section != section || !sameOutput(output, prepared)) continue;
                var allocation = stillInstalled(prepared);
                if (allocation == null) continue;
                active = new Publication(prepared, allocation);
                published++;
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                active = null;
            }
        }
    }

    private static boolean sameOutput(Object output, Prepared prepared) throws ReflectiveOperationException {
        var cls = output.getClass();
        return cls.getField("submitTime").getInt(output) == prepared.submitTime
                && cls.getField("translucentData").get(output) == prepared.data
                && cls.getMethod("getSorter").invoke(output) == prepared.sorter
                && Boolean.TRUE.equals(cls.getMethod("containsNewIndexData").invoke(output));
    }

    private static Allocation stillInstalled(Prepared prepared) throws ReflectiveOperationException {
        var section = prepared.section;
        var cls = section.getClass();
        if (Boolean.TRUE.equals(cls.getMethod("isDisposed").invoke(section))
                || cls.getMethod("getTranslucentData").invoke(section) != prepared.data) return null;
        int local = (int) cls.getMethod("getSectionIndex").invoke(section);
        Object region = cls.getMethod("getRegion").invoke(section);
        var passType = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass");
        var passes = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses");
        Object storage = region.getClass().getMethod("getStorage", passType).invoke(region, passes.getField("TRANSLUCENT").get(null));
        if (storage == null) return null;
        long pointer = (long) storage.getClass().getMethod("getDataPointer", int.class).invoke(storage, local);
        if (pointer == 0) return null;
        var data = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataUnsafe");
        if (!Boolean.TRUE.equals(data.getMethod("isLocalIndex", long.class).invoke(null, pointer))) return null;
        long vertex = (long) data.getMethod("getBaseVertex", long.class).invoke(null, pointer);
        long element = (long) data.getMethod("getBaseElement", long.class).invoke(null, pointer);
        long vertices = 0;
        int nonempty = 0;
        for (int face = 0; face < 7; face++) {
            long count = (long) data.getMethod("getVertexCount", long.class, int.class).invoke(null, pointer, face);
            vertices += count;
            if (count > 0) nonempty++;
        }
        // Pinned modified meshes use one merged segment. No base-vertex
        // rebasing or shared-index interpretation is proven here.
        if (nonempty != 1 || vertices != prepared.owners.size() * 4L) return null;
        Object resources = region.getClass().getMethod("getResources").invoke(region);
        if (resources == null) return null;
        var indexBuffer = (GpuBuffer) resources.getClass().getMethod("getIndexBuffer").invoke(resources);
        var geometry = (GpuBuffer) resources.getClass().getMethod("getGeometryBuffer").invoke(resources);
        if (indexBuffer == null || geometry == null || indexBuffer.isClosed() || geometry.isClosed()) return null;
        return new Allocation(pointer, vertex, element, vertices, indexBuffer, geometry);
    }

    static void observeShadowEntry(PreviewSession.ShadowProof permit) {
        if (!ENABLED) return;
        offeredThisFrame = null;
        observedDraw = null;
        var publication = active;
        if (publication == null) return;
        if (permit == null) { denied++; return; }
        try {
            if (!publication.allocation.equals(stillInstalled(publication.prepared))) { denied++; return; }
            var opening = permit.sourceOpening();
            var kept = new ArrayList<Integer>();
            int drop = 0, glass = 0;
            for (int slot : publication.prepared.orderedSlots) {
                var owner = publication.prepared.owners.get(slot);
                if (owner == null) { denied++; return; }
                if (owner.kind() == SodiumQuadTrace.Kind.PORTAL && inside(opening, BlockPos.of(owner.block()))) {
                    drop++;
                    continue;
                }
                if (owner.kind() == SodiumQuadTrace.Kind.GLASS) glass++;
                kept.add(slot);
            }
            if (drop == 0 || glass == 0) { denied++; return; }
            int[] image = new int[kept.size() * 6];
            for (int i = 0; i < kept.size(); i++) {
                int base = kept.get(i) * 4;
                int dst = i * 6;
                image[dst] = base; image[dst+1] = base+1; image[dst+2] = base+2;
                image[dst+3] = base+2; image[dst+4] = base+3; image[dst+5] = base;
            }
            offeredThisFrame = new Candidate(publication, permit, image);
            removed = drop; retained = kept.size(); glassKept = glass;
            offered++;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) { denied++; }
    }

    static void finishFrame(PreviewSession.ShadowProof proof) {
        if (!ENABLED) return;
        var candidate = offeredThisFrame;
        offeredThisFrame = null;
        if (candidate != null && active == candidate.publication && candidate.permit.equals(proof)) {
            try {
                if (candidate.publication.allocation.equals(stillInstalled(candidate.publication.prepared))) {
                    matched++;
                    if (candidate == observedDraw) exactShadowFrames++;
                }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) { }
        }
    }

    private static boolean inside(PortalOpening portal, BlockPos pos) {
        var start = portal.corner();
        int offset = portal.axis() == Direction.Axis.X ? pos.getX() - start.getX() : pos.getZ() - start.getZ();
        int vertical = pos.getY() - start.getY();
        boolean plane = portal.axis() == Direction.Axis.X ? pos.getZ() == start.getZ() : pos.getX() == start.getX();
        return plane && offset >= 0 && offset < portal.width() && vertical >= 0 && vertical < portal.height();
    }
}
