package net.blumonium.craftystoragebus.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import appeng.api.networking.IGridNode;
import appeng.menu.me.common.MEStorageMenu;

import net.blumonium.craftystoragebus.profiler.NetworkOverhead;

/**
 * Times terminals syncing the item list to their player, attributed to the terminal's network.
 */
@Mixin(value = MEStorageMenu.class, remap = false)
public abstract class MEStorageMenuMixin {
    @Shadow
    private IGridNode networkNode;

    @Unique
    private long craftystoragebus$start;

    @Inject(method = "broadcastChanges", at = @At("HEAD"), require = 0)
    private void craftystoragebus$start(CallbackInfo ci) {
        craftystoragebus$start = NetworkOverhead.enabled && networkNode != null ? System.nanoTime() : 0;
    }

    @Inject(method = "broadcastChanges", at = @At("RETURN"), require = 0)
    private void craftystoragebus$end(CallbackInfo ci) {
        if (craftystoragebus$start != 0 && networkNode != null) {
            NetworkOverhead.add(networkNode.getGrid(), NetworkOverhead.Phase.TERMINALS,
                    System.nanoTime() - craftystoragebus$start);
        }
    }
}
