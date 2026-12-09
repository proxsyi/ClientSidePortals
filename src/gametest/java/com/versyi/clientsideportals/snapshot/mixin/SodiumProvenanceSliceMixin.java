package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.SodiumQuadTrace;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.ArrayList;
import java.util.List;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.vertex.builder.ChunkMeshBufferBuilder", remap = false)
abstract class SodiumProvenanceSliceMixin implements SodiumQuadTrace.Slice {
    @Shadow private int vertexCount;
    @Shadow @Final private int stride;
    @Unique private ArrayList<SodiumQuadTrace.Tag> csp$tags;

    @Inject(method = "start", at = @At("HEAD"), require = 0)
    private void csp$reset(CallbackInfo ci) {
        if (csp$tags != null) csp$tags.clear();
    }

    @Inject(method = "push([Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/format/ChunkVertexEncoder$Vertex;I)V",
            at = @At("HEAD"), require = 0)
    private void csp$tag(CallbackInfo ci) {
        var owner = SodiumQuadTrace.owner();
        if (owner == null) return;
        if (csp$tags == null) csp$tags = new ArrayList<>();
        csp$tags.add(new SodiumQuadTrace.Tag(vertexCount, owner));
    }

    @Override public int traceVertexCount() { return vertexCount; }
    @Override public int traceStride() { return stride; }
    @Override public List<SodiumQuadTrace.Tag> traceTags() { return csp$tags == null ? List.of() : csp$tags; }
}
