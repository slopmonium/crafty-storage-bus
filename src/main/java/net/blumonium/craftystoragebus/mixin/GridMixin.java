package net.blumonium.craftystoragebus.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import net.minecraft.world.level.Level;

import appeng.api.networking.IGridServiceProvider;
import appeng.me.Grid;

import net.blumonium.craftystoragebus.profiler.NetworkOverhead;

/**
 * Times each AE2 grid service's tick work, per network (only while profiling).
 */
@Mixin(value = Grid.class, remap = false)
public abstract class GridMixin {
    @Redirect(method = "onServerStartTick", at = @At(value = "INVOKE",
            target = "Lappeng/api/networking/IGridServiceProvider;onServerStartTick()V"), require = 0)
    private void craftystoragebus$serverStart(IGridServiceProvider service) {
        if (!NetworkOverhead.enabled) {
            service.onServerStartTick();
            return;
        }
        long start = System.nanoTime();
        service.onServerStartTick();
        NetworkOverhead.addService((Grid) (Object) this, service, System.nanoTime() - start);
    }

    @Redirect(method = "onLevelStartTick", at = @At(value = "INVOKE",
            target = "Lappeng/api/networking/IGridServiceProvider;onLevelStartTick(Lnet/minecraft/world/level/Level;)V"),
            require = 0)
    private void craftystoragebus$levelStart(IGridServiceProvider service, Level level) {
        if (!NetworkOverhead.enabled) {
            service.onLevelStartTick(level);
            return;
        }
        long start = System.nanoTime();
        service.onLevelStartTick(level);
        NetworkOverhead.addService((Grid) (Object) this, service, System.nanoTime() - start);
    }

    @Redirect(method = "onLevelEndTick", at = @At(value = "INVOKE",
            target = "Lappeng/api/networking/IGridServiceProvider;onLevelEndTick(Lnet/minecraft/world/level/Level;)V"),
            require = 0)
    private void craftystoragebus$levelEnd(IGridServiceProvider service, Level level) {
        if (!NetworkOverhead.enabled) {
            service.onLevelEndTick(level);
            return;
        }
        long start = System.nanoTime();
        service.onLevelEndTick(level);
        NetworkOverhead.addService((Grid) (Object) this, service, System.nanoTime() - start);
    }

    @Redirect(method = "onServerEndTick", at = @At(value = "INVOKE",
            target = "Lappeng/api/networking/IGridServiceProvider;onServerEndTick()V"), require = 0)
    private void craftystoragebus$serverEnd(IGridServiceProvider service) {
        if (!NetworkOverhead.enabled) {
            service.onServerEndTick();
            return;
        }
        long start = System.nanoTime();
        service.onServerEndTick();
        NetworkOverhead.addService((Grid) (Object) this, service, System.nanoTime() - start);
    }
}
