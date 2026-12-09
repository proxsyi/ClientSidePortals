package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.SodiumQuadTrace;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionMeshParts", remap = false)
abstract class SodiumProvenancePartsMixin implements SodiumQuadTrace.Parts {
    @Shadow @Final private int[] vertexSegments;
    @org.spongepowered.asm.mixin.Unique private java.util.List<SodiumQuadTrace.Owner> csp$owners;
    @org.spongepowered.asm.mixin.Unique private int csp$splitWrites;
    @Override public java.util.List<SodiumQuadTrace.Owner> traceOwners() { return csp$owners; }
    @Override public int traceSplitWrites() { return csp$splitWrites; }
    @Override public void traceOwners(java.util.List<SodiumQuadTrace.Owner> owners, int writes) {
        csp$owners = owners;
        csp$splitWrites = writes;
    }
    @Override public int[] traceVertexSegments() { return vertexSegments; }
}
