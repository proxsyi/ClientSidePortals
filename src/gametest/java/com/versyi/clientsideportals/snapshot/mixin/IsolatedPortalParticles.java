package com.versyi.clientsideportals.snapshot.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.versyi.clientsideportals.snapshot.NetherAperturePropsTest;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.NetherPortalBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Keep stochastic host portal particles out of the color-only paired prop probes. */
@Mixin(NetherPortalBlock.class)
abstract class IsolatedPortalParticles {
    @WrapWithCondition(method = "animateTick",
            at = @At(value = "INVOKE", target =
                    "Lnet/minecraft/world/level/Level;addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"))
    private boolean cspAllowAmbientPortalParticle(Level level, ParticleOptions particle,
            double x, double y, double z, double dx, double dy, double dz) {
        return particle != ParticleTypes.PORTAL || !(NetherAperturePropsTest.suppressHostPortalParticles()
                || "nether".equals(System.getProperty("clientSidePortals.irisDiagnostic"))
                || Boolean.getBoolean("clientSidePortals.probeIrisNetherPostResolve"));
    }
}
