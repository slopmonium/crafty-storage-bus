package net.blumonium.craftystoragebus.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.server.level.ServerLevel;

import appeng.hooks.ticking.TickHandler;

import net.blumonium.craftystoragebus.profiler.NetworkOverhead;

/**
 * Times AE2's server-wide setup of newly placed/loaded blocks (not attributable to one network).
 */
@Mixin(value = TickHandler.class, remap = false)
public abstract class TickHandlerMixin {
    @Unique
    private long craftystoragebus$start;

    @Inject(method = "readyBlockEntities", at = @At("HEAD"), require = 0)
    private void craftystoragebus$start(ServerLevel level, CallbackInfo ci) {
        craftystoragebus$start = NetworkOverhead.enabled ? System.nanoTime() : 0;
    }

    @Inject(method = "readyBlockEntities", at = @At("RETURN"), require = 0)
    private void craftystoragebus$end(ServerLevel level, CallbackInfo ci) {
        if (craftystoragebus$start != 0) {
            NetworkOverhead.addGlobalSetup(System.nanoTime() - craftystoragebus$start);
        }
    }
}
