package com.versyi.clientsideportals.compat;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import java.util.List;
import java.util.Set;

/** Prevent version-specific private fields from even applying without the explicit developer fixture. */
public final class IrisArrivalMixinGate implements IMixinConfigPlugin {
    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (mixinClassName.startsWith("com.versyi.clientsideportals.mixin.IrisStage"))
            return IrisScopedStageTrial.enabled() && pinnedDevelopment();
        if (mixinClassName.endsWith("ShaderCompileArrivalReloadTraceMixin"))
            return IrisCompileDuplicateTrace.enabled() && pinnedDevelopment();
        if (mixinClassName.endsWith("ArrivalReloadTraceMixin"))
            return Boolean.getBoolean("clientSidePortals.traceArrivalReload") && pinnedDevelopment();
        return arrivalEnabled();
    }

    public static boolean arrivalEnabled() {
        return Boolean.getBoolean("clientSidePortals.probeIrisArrivalRawPipeline") && pinnedDevelopment();
    }

    private static boolean pinnedDevelopment() {
        var loader = FabricLoader.getInstance();
        return loader.isDevelopmentEnvironment()
                && pinned(loader, "iris", "1.11.7+mc26.3")
                && pinned(loader, "sodium", "0.9.2+mc26.3");
    }
    private static boolean pinned(FabricLoader loader, String id, String version) {
        return loader.getModContainer(id).filter(c -> c.getMetadata().getVersion().getFriendlyString().equals(version))
                .isPresent();
    }
    @Override public void onLoad(String mixinPackage) { }
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) { }
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) { }
    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) { }
}
