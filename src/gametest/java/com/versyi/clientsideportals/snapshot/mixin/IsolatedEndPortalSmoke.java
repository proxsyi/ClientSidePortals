package com.versyi.clientsideportals.snapshot.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.versyi.clientsideportals.snapshot.EndRouteTest;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.EndPortalBlock;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Fixture-only: isolate actual End aperture geometry from opaque native portal smoke. */
@Mixin(EndPortalBlock.class)
abstract class IsolatedEndPortalSmoke {
    @WrapWithCondition(method = "animateTick", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/Level;addParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)V"))
    private boolean cspFixtureEndSmoke(Level level, ParticleOptions particle, double x, double y, double z,
                                       double dx, double dy, double dz) {
        return particle != ParticleTypes.SMOKE || EndRouteTest.recordEndSmoke(level);
    }
}
