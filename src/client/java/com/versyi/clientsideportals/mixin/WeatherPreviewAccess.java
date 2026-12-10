package com.versyi.clientsideportals.mixin;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.WeatherEffectRenderer.ColumnInstance;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.List;

/** Native weather has reusable geometry but its normal draw path assumes the live world targets. */
@Mixin(WeatherEffectRenderer.class)
public interface WeatherPreviewAccess {
    @Invoker("createRainColumnInstance")
    ColumnInstance csp$makeRain(RandomSource random, long tick, int x, int bottom, int top, int z, int light, float partial);

    @Invoker("createSnowColumnInstance")
    ColumnInstance csp$makeSnow(RandomSource random, long tick, int x, int bottom, int top, int z, int light, float partial);

    @Invoker("prepareInstances")
    void csp$writeWeather(VertexConsumer out, List<ColumnInstance> columns, Vec3 eye, float opacity,
                          int radius, float strength);
}
