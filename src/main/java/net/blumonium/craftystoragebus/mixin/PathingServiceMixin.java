package net.blumonium.craftystoragebus.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import appeng.me.Grid;
import appeng.me.service.PathingService;

import net.blumonium.craftystoragebus.profiler.NetworkOverhead;

/**
 * AE2 repaths exactly when a network's layout changes (node added/removed, connection made/broken). While profiling,
 * that bumps the network's layout counter, so the profiler only rebuilds its cable lines when needed.
 */
@Mixin(value = PathingService.class, remap = false)
public abstract class PathingServiceMixin {
    @Shadow
    @Final
    private Grid grid;

    @Inject(method = "repath", at = @At("HEAD"), require = 0)
    private void craftystoragebus$layoutChanged(CallbackInfo ci) {
        if (NetworkOverhead.enabled) {
            NetworkOverhead.layoutChanged(grid);
        }
    }
}
