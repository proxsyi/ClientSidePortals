package com.versyi.clientsideportals.snapshot.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.versyi.clientsideportals.snapshot.SodiumQuadTrace;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.nio.ByteBuffer;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildBuffers", remap = false)
abstract class SodiumProvenanceCopyMixin {
    @Inject(method = "createMesh", at = @At("HEAD"), require = 0)
    private void csp$start(@Coerce Object pass, int visibleFaces, boolean mix, boolean reorder,
                           CallbackInfoReturnable<?> cir) {
        if (!SodiumQuadTrace.enabled()) return;
        try {
            var passes = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses");
            SodiumQuadTrace.startCopy(pass == passes.getField("TRANSLUCENT").get(null));
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // Unrecognized pinned ABI: no attribution is published.
        }
    }

    @WrapOperation(method = {"createMesh", "createModifiedTranslucentMesh"}, at = @At(value = "INVOKE", remap = false, target =
            "Lnet/caffeinemc/mods/sodium/client/render/chunk/vertex/builder/ChunkMeshBufferBuilder;slice()Ljava/nio/ByteBuffer;"),
            require = 0)
    private ByteBuffer csp$observe(@Coerce Object slice, Operation<ByteBuffer> original) {
        ByteBuffer bytes = original.call(slice);
        SodiumQuadTrace.addSlice(slice, bytes.remaining());
        return bytes;
    }

    @Inject(method = "createMesh", at = @At("RETURN"), require = 0)
    private void csp$finish(CallbackInfoReturnable<?> cir) { SodiumQuadTrace.finish(cir.getReturnValue()); }

    @Inject(method = "createModifiedTranslucentMesh", at = @At("HEAD"), require = 0)
    private void csp$modified(CallbackInfoReturnable<?> cir) { SodiumQuadTrace.startModified(); }

    @Inject(method = "createModifiedTranslucentMesh", at = @At("RETURN"), require = 0)
    private void csp$finishModified(CallbackInfoReturnable<?> cir) { SodiumQuadTrace.finish(cir.getReturnValue()); }
}
