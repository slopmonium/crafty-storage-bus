package net.blumonium.craftystoragebus.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.world.level.Level;

import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.crafting.ICraftingSimulationRequester;
import appeng.api.stacks.GenericStack;
import appeng.crafting.CraftingCalculation;

import net.blumonium.craftystoragebus.profiler.NetworkOverhead;

/**
 * Times crafting calculations (which AE2 runs in slices on the server thread) and attributes them to their network.
 */
@Mixin(value = CraftingCalculation.class, remap = false)
public abstract class CraftingCalculationMixin {
    @Unique
    private IGrid craftystoragebus$grid;
    @Unique
    private long craftystoragebus$start;

    @Inject(method = "<init>", at = @At("RETURN"), require = 0)
    private void craftystoragebus$init(Level level, IGrid grid, ICraftingSimulationRequester requester,
            GenericStack output, CalculationStrategy strategy, CallbackInfo ci) {
        this.craftystoragebus$grid = grid;
    }

    @Inject(method = "simulateFor", at = @At("HEAD"), require = 0)
    private void craftystoragebus$start(int micros, CallbackInfoReturnable<Boolean> cir) {
        craftystoragebus$start = NetworkOverhead.enabled ? System.nanoTime() : 0;
    }

    @Inject(method = "simulateFor", at = @At("RETURN"), require = 0)
    private void craftystoragebus$end(int micros, CallbackInfoReturnable<Boolean> cir) {
        if (craftystoragebus$start != 0) {
            NetworkOverhead.add(craftystoragebus$grid, NetworkOverhead.Phase.CRAFTING_PLANNING,
                    System.nanoTime() - craftystoragebus$start);
        }
    }
}
