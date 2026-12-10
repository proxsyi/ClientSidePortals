package com.versyi.clientsideportals.mixin;

import com.versyi.clientsideportals.transition.LocalPortalCommit;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PortalProcessor;
import net.minecraft.world.level.block.Portal;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.TeleportTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PortalProcessor.class)
abstract class LocalPortalCommitMixin {
    @Unique private int clientSidePortals$delay;

    @Redirect(method = "processPortalTeleportation", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/Portal;getPortalTransitionTime(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Entity;)I"))
    private int clientSidePortals$observeVanillaDelay(Portal portal, ServerLevel level, Entity entity) {
        return clientSidePortals$delay = portal.getPortalTransitionTime(level, entity);
    }

    @Inject(method = "getPortalDestination", at = @At("RETURN"))
    private void clientSidePortals$recordResolvedCrossing(ServerLevel level, Entity entity,
                                                          CallbackInfoReturnable<TeleportTransition> ci) {
        TeleportTransition destination = ci.getReturnValue();
        if (destination == null || !(entity instanceof ServerPlayer player)) return;
        var processor = (PortalProcessor) (Object) this;
        if (processor.isSamePortal((Portal) Blocks.NETHER_PORTAL)) {
            LocalPortalCommit.publish(level, player, destination, clientSidePortals$delay,
                    LocalPortalCommit.Kind.NETHER, processor.getEntryPosition());
        } else if (processor.isSamePortal((Portal) Blocks.END_PORTAL)) {
            LocalPortalCommit.publish(level, player, destination, clientSidePortals$delay,
                    LocalPortalCommit.Kind.END, processor.getEntryPosition());
        }
    }
}
