package com.versyi.clientsideportals.snapshot.mixin;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/** Keep pinned-Sodium measurement hooks out of normal regression runs. */
public final class MeasurementMixins implements IMixinConfigPlugin {
    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (!mixinClassName.endsWith(".SodiumHostOpaqueCommands")
                && !mixinClassName.endsWith(".SodiumHostBatchDraw")) return true;
        if (!Boolean.getBoolean("clientSidePortals.hostDrawMeasurement")) return false;
        var loader = FabricLoader.getInstance();
        return !loader.isModLoaded("iris") && loader.getModContainer("sodium")
                .filter(mod -> mod.getMetadata().getVersion().getFriendlyString().equals("0.9.4+mc26.3"))
                .isPresent();
    }

    @Override public void onLoad(String mixinPackage) {}
    @Override public String getRefMapperConfig() { return null; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
    @Override public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {}
}
