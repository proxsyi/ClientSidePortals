package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.SodiumQuadTrace;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionMeshParts", remap = false)
abstract class SodiumProvenancePartsMixin implements SodiumQuadTrace.Parts {
    @Shadow @Final private int[] vertexSegments;
    @Override public int[] traceVertexSegments() { return vertexSegments; }
}
