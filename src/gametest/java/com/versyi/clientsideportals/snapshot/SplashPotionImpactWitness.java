package com.versyi.clientsideportals.snapshot;

import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.SpellParticleOption;
import net.minecraft.client.multiplayer.ClientLevel;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Game-test-only witness for the native potion impact particle calls. */
public final class SplashPotionImpactWitness {
    private static final AtomicInteger effectOptions = new AtomicInteger();
    private static final AtomicInteger orangeEffectOptions = new AtomicInteger();
    private static final AtomicReference<NativeEvent> firstEffectEvent = new AtomicReference<>();

    public record NativeEvent(String dimension, double x, double y, double z) {
        public net.minecraft.world.phys.Vec3 position() { return new net.minecraft.world.phys.Vec3(x, y, z); }
        @Override public String toString() { return dimension + "@(" + x + "," + y + "," + z + ")"; }
    }

    private SplashPotionImpactWitness() {}

    public static void reset() {
        effectOptions.set(0);
        orangeEffectOptions.set(0);
        firstEffectEvent.set(null);
    }

    public static void observe(ClientLevel level, ParticleOptions options, double x, double y, double z) {
        if (!(options instanceof SpellParticleOption spell) || spell.getType() != ParticleTypes.EFFECT) return;
        effectOptions.incrementAndGet();
        firstEffectEvent.compareAndSet(null,
                new NativeEvent(level.dimension().identifier().toString(), x, y, z));
        if (spell.getRed() > 0.7f && spell.getGreen() > 0.3f && spell.getGreen() < 0.6f
                && spell.getBlue() < 0.05f)
            orangeEffectOptions.incrementAndGet();
    }

    public static int effectOptionCount() { return effectOptions.get(); }
    public static int orangeEffectOptionCount() { return orangeEffectOptions.get(); }
    public static NativeEvent firstEffectEvent() { return firstEffectEvent.get(); }
}
