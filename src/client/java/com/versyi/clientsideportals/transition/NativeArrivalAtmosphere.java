package com.versyi.clientsideportals.transition;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;

/** Scope native atmosphere to the qualified local stock Overworld arrival. */
public final class NativeArrivalAtmosphere {
    public static final String DISABLE_PROPERTY = "clientSidePortals.devDisableNativeArrivalAtmosphere";

    private NativeArrivalAtmosphere() {}

    public static boolean matches(Minecraft client) {
        var loader = FabricLoader.getInstance();
        var level = client.level;
        var server = client.getSingleplayerServer();
        return eligible(loader.isDevelopmentEnvironment(), loader.isModLoaded("iris"),
                Boolean.getBoolean(DISABLE_PROPERTY), server != null && !server.isPublished(),
                level == null ? null : level.dimension(),
                level != null && level.dimensionTypeRegistration().is(BuiltinDimensionTypes.OVERWORLD));
    }

    static boolean eligible(boolean development, boolean iris, boolean disabled, boolean privateIntegrated,
                            net.minecraft.resources.ResourceKey<Level> dimension, boolean builtInType) {
        return development && !iris && !disabled && privateIntegrated
                && Level.OVERWORLD.equals(dimension) && builtInType;
    }
}
