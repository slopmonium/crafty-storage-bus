package net.blumonium.craftystoragebus.gametest;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.fluids.capability.templates.FluidTank;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.RegisterEvent;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;

/**
 * Dev/test-only fluid tank (vanilla has no block exposing a fluid handler). Lives in the gametest source set, so it is
 * never part of the mod jar.
 */
@Mod.EventBusSubscriber(modid = CraftyStorageBusMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class TestTank {
    public static final int CAPACITY = 64_000;

    public static Block BLOCK;
    public static BlockEntityType<TankBlockEntity> BLOCK_ENTITY;

    private TestTank() {
    }

    @SubscribeEvent
    public static void register(RegisterEvent event) {
        event.register(Registries.BLOCK, helper -> {
            BLOCK = new TankBlock(BlockBehaviour.Properties.of().strength(0.5f).sound(SoundType.GLASS).noOcclusion());
            helper.register(CraftyStorageBusMod.id("test_tank"), BLOCK);
        });
        event.register(Registries.BLOCK_ENTITY_TYPE, helper -> {
            BLOCK_ENTITY = BlockEntityType.Builder.of(TankBlockEntity::new, BLOCK).build(null);
            helper.register(CraftyStorageBusMod.id("test_tank"), BLOCK_ENTITY);
        });
    }

    public static final class TankBlock extends Block implements EntityBlock {
        TankBlock(Properties properties) {
            super(properties);
        }

        @Nullable
        @Override
        public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
            return new TankBlockEntity(pos, state);
        }
    }

    public static final class TankBlockEntity extends BlockEntity {
        public final FluidTank tank = new FluidTank(CAPACITY) {
            @Override
            protected void onContentsChanged() {
                setChanged();
            }
        };
        private final LazyOptional<IFluidHandler> handler = LazyOptional.of(() -> tank);

        public TankBlockEntity(BlockPos pos, BlockState state) {
            super(BLOCK_ENTITY, pos, state);
        }

        @Override
        public @NotNull <T> LazyOptional<T> getCapability(@NotNull Capability<T> cap, @Nullable Direction side) {
            if (cap == ForgeCapabilities.FLUID_HANDLER) {
                return handler.cast();
            }
            return super.getCapability(cap, side);
        }

        @Override
        public void invalidateCaps() {
            super.invalidateCaps();
            handler.invalidate();
        }

        @Override
        protected void saveAdditional(CompoundTag tag) {
            super.saveAdditional(tag);
            tank.writeToNBT(tag);
        }

        @Override
        public void load(CompoundTag tag) {
            super.load(tag);
            tank.readFromNBT(tag);
        }
    }
}
