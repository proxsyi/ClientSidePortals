package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.snapshot.SodiumShadowIndexCandidate;
import java.util.Collection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager", remap = false)
abstract class SodiumIndexPublicationMixin {
    @Inject(method = "uploadResults(Ljava/util/Collection;Lnet/caffeinemc/mods/sodium/client/render/chunk/UniformBufferManager;)V",
            at = @At("RETURN"), require = 0)
    private void csp$observePublication(Collection<?> outputs, @Coerce Object uniforms, CallbackInfo ci) {
        SodiumShadowIndexCandidate.seePublication(outputs);
    }
}
