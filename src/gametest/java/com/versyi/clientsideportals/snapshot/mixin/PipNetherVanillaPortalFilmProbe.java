package com.versyi.clientsideportals.snapshot.mixin;

import com.versyi.clientsideportals.snapshot.PipTimedNetherTrace;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Observe the actual stock sprite tint without suppressing or modifying it. */
@Mixin(Hud.class)
abstract class PipNetherVanillaPortalFilmProbe {
    @ModifyArg(method = "extractPortalOverlay", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blitSprite(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/client/renderer/texture/TextureAtlasSprite;IIIII)V"),
            index = 6)
    private int cspFixtureObserveNativePortalTint(int argb) {
        PipTimedNetherTrace.noteVanilla(argb >>> 24);
        return argb;
    }
}
