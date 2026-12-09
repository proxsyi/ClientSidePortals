package com.versyi.clientsideportals.snapshot;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.IndexType;
import org.lwjgl.system.MemoryStack;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import com.versyi.clientsideportals.mixin.GlShadowRenderPassAccess;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import java.nio.IntBuffer;
import org.lwjgl.PointerBuffer;
import net.minecraft.core.Direction;
import java.util.Collections;
import java.util.ArrayList;
import java.util.HashSet;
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
    private static final boolean LIVE_FIXTURE = Boolean.getBoolean("clientSidePortals.trySodiumShadowGlFixture")
            && System.getProperty("clientSidePortals.expectedIrisPack", "").equals("Sildur's Enhanced Default v1.20 Fast.zip");
    private static boolean substitute;
    private static LiveBuffer isolatedBuffer;
    private static long alternateDraws, fencedRetirements, fencedCompletions;
    private static Publication active;

    public static boolean liveFixture() { return ENABLED && WITNESS && LIVE_FIXTURE; }
    public static void setFixtureSubstitution(boolean enabled) {
        if (!liveFixture()) return;
        RenderSystem.assertOnRenderThread();
        substitute = enabled;
        if (!enabled) retire();
    }

    public record LiveCounts(long alternateDraws, long fencedRetirements, long fencedCompletions) {}
    public static LiveCounts liveCounts() { return new LiveCounts(alternateDraws, fencedRetirements, fencedCompletions); }
    private record LiveBuffer(Publication publication, PortalOpening opening, int[] indices, GpuBuffer buffer) {}

    private static void retire() {
        var old = isolatedBuffer;
        isolatedBuffer = null;
        if (old != null) {
            // The GL encoder inserts an OpenGL completion fence; destruction
            // is polled on the render thread after earlier submitted draws.
            RenderSystem.queueFencedTask(() -> {
                old.buffer.close();
                fencedCompletions++;
            });
            fencedRetirements++;
        }
    }

    private static void prepareSeparateBuffer(Candidate candidate) {
        if (!liveFixture() || !substitute || candidate != observedDraw) return;
        var opening = candidate.permit.sourceOpening();
        if (isolatedBuffer != null && isolatedBuffer.publication == candidate.publication
                && isolatedBuffer.opening.equals(opening)
                && Arrays.equals(isolatedBuffer.indices, candidate.isolatedIndices)) return;
        retire();
        // Here the host composite already submitted and closed its render
        // pass. Never allocate or upload the alternate resource in a draw hook.
        try (var stack = MemoryStack.stackPush()) {
            var bytes = stack.malloc(candidate.isolatedIndices.length * Integer.BYTES).order(ByteOrder.nativeOrder());
            bytes.asIntBuffer().put(candidate.isolatedIndices);
            var buffer = RenderSystem.getDevice().createBuffer(() -> "CSP fixture portal-shadow indices",
                    GpuBuffer.USAGE_INDEX, bytes);
            isolatedBuffer = new LiveBuffer(candidate.publication, opening, candidate.isolatedIndices, buffer);
        } catch (RuntimeException ignored) {
            // Allocation failure keeps the bound original index buffer.
        }
    }
    private static long actualShadowCommands, actualRegularCommands, exactShadowFrames, matchingRegionBatches, sameRegionDuplicates;
    private static int largestBatch;
    private static long published, denied, offered, matched, invalidatedBySort, invalidatedByBuild;
    private static int removed, retained, glassKept;

    private SodiumShadowIndexCandidate() {}
    public static boolean enabled() { return ENABLED; }
    public record Counts(long published, long denied, long offered, long matched, long sortInvalidations, long buildInvalidations, int removed, int retained, int glassKept) {}
    public static Counts counts() { return new Counts(published, denied, offered, matched, invalidatedBySort, invalidatedByBuild, removed, retained, glassKept); }

    private record Prepared(SodiumQuadTrace.Scope scope, Object section, Object data, Object sorter, int submitTime,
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
        latestMatchedCommand = null;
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
        if (offeredThisFrame != null && active == offeredThisFrame.publication && observedDraw == null) {
            observedDraw = offeredThisFrame;
            latestMatchedCommand = offeredThisFrame;
        }
    }
    private record Publication(Prepared prepared, Allocation allocation, ClientLevel level) {}
    private record Candidate(Publication publication, PreviewSession.ShadowProof permit, int[] isolatedIndices) {}

    private static Candidate offeredThisFrame;

    static void prepared(SodiumQuadTrace.Scope scope, Object output, Object sorter, List<SodiumQuadTrace.Owner> owners, List<Integer> orderedSlots) {
        if (!ENABLED || owners.size() != orderedSlots.size()
                || !sorter.getClass().getSimpleName().equals("DynamicBSPSorter")) return;
        try {
            var type = output.getClass();
            pending.put(output, new Prepared(scope, type.getField("section").get(output), type.getField("translucentData").get(output),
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
                if (active != null && active.prepared.section == section) {
                    if (output.getClass().getSimpleName().equals("ChunkBuildOutput")) invalidatedByBuild++;
                    else invalidatedBySort++;
                    active = null;
                    if (LIVE_FIXTURE) retire();
                }
                if (prepared == null || prepared.section != section || prepared.scope != SodiumQuadTrace.currentScope()
                        || prepared.scope.level() != Minecraft.getInstance().level || !sameOutput(output, prepared)) continue;
                var allocation = stillInstalled(prepared);
                if (allocation == null) continue;
                active = new Publication(prepared, allocation, Minecraft.getInstance().level);
                published++;
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                active = null;
                if (LIVE_FIXTURE) retire();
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
        if (publication.level != Minecraft.getInstance().level) {
            active = null;
            if (LIVE_FIXTURE) retire();
            return;
        }
        if (permit == null || publication.prepared.scope != SodiumQuadTrace.currentScope()) { denied++; return; }
        try {
            if (!publication.allocation.equals(stillInstalled(publication.prepared))) { denied++; return; }
            var opening = permit.sourceOpening();
            if (!opening.equals(publication.prepared.scope.opening())) { denied++; return; }
            var selectedTiles = new HashSet<BlockPos>();
            var kept = new ArrayList<Integer>();
            int drop = 0, glass = 0;
            for (int slot : publication.prepared.orderedSlots) {
                var owner = publication.prepared.owners.get(slot);
                if (owner == null) { denied++; return; }
                if (owner.kind() == SodiumQuadTrace.Kind.PORTAL && owner.axis() == opening.axis()
                        && opening.contains(BlockPos.of(owner.block()))) {
                    selectedTiles.add(BlockPos.of(owner.block()));
                    drop++;
                    continue;
                }
                if (owner.kind() == SodiumQuadTrace.Kind.GLASS) glass++;
                kept.add(slot);
            }
            if (drop == 0 || selectedTiles.size() != opening.width() * opening.height()) { denied++; return; }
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
                    if (candidate == observedDraw) {
                        exactShadowFrames++;
                        prepareSeparateBuffer(candidate);
                    }
                }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) { }
        }
    }

    /** One complete native GL draw, no prefix/suffix, no region batch edit. */
    public static boolean tryFixtureSingletonDraw(RenderPass pass, int originalDraws) {
        if (!liveFixture() || !substitute || originalDraws != 1 || !IrisRenderBridge.realShadow()
                || offeredThisFrame == null || offeredThisFrame != latestMatchedCommand) return false;
        var candidate = offeredThisFrame;
        var isolated = isolatedBuffer;
        if (isolated == null || isolated.publication != candidate.publication || isolated.buffer.isClosed()
                || !isolated.opening.equals(candidate.permit.sourceOpening())
                || !Arrays.equals(isolated.indices, candidate.isolatedIndices)
                || !(pass instanceof GlShadowRenderPassAccess access)
                || access.csp$originalIndex() != candidate.publication.allocation.index
                || alternateForFrame == candidate) return false;
        if (!access.csp$passBackend().getClass().getName().equals("com.mojang.renderpearl.backend.opengl.GlRenderPass"))
            return false;
        try {
            if (candidate.publication.level != Minecraft.getInstance().level
                    || candidate.publication.prepared.scope != SodiumQuadTrace.currentScope()
                    || !candidate.publication.allocation.equals(stillInstalled(candidate.publication.prepared)))
                return false;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) { return false; }

        // Use a new one-element command with the original base vertex and
        // the independently owned buffer's byte offset zero. Keep pipeline,
        // vertex buffer and all pass/region uniforms exactly as the host set.
        try (var stack = MemoryStack.stackPush()) {
            var offsets = stack.mallocPointer(1).put(0, 0L);
            var counts = stack.mallocInt(1).put(0, isolated.indices.length);
            var bases = stack.mallocInt(1).put(0, (int) candidate.publication.allocation.vertex);
            var stock = candidate.publication.allocation.index;
            pass.setIndexBuffer(isolated.buffer, IndexType.INT);
            try {
                pass.multiDrawIndexed(offsets, counts, bases, 1);
            } finally {
                pass.setIndexBuffer(stock, IndexType.INT);
            }
        }
        alternateForFrame = candidate;
        alternateDraws++;
        return true;
    }

    private static Candidate alternateForFrame, latestMatchedCommand;

}
