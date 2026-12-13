package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.SplashPotionImpactWitness;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe native potion-impact options in the isolated client game-test mod only. */
@Mixin(ClientLevel.class)
abstract class SplashPotionImpactParticle {
    @Inject(method = "addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V", at = @At("HEAD"))
    private void cspObserveNativeSplashOption(ParticleOptions options, double x, double y, double z,
            double dx, double dy, double dz, CallbackInfo ci) {
        SplashPotionImpactWitness.observe((ClientLevel) (Object) this, options, x, y, z);
    }
}
