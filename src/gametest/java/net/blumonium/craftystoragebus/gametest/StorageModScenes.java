package net.blumonium.craftystoragebus.gametest;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.registries.ForgeRegistries;

import com.buuz135.functionalstorage.block.tile.StorageControllerTile;
import com.buuz135.functionalstorage.item.LinkingToolItem;
import net.p3pp3rf1y.sophisticatedcore.controller.ControllerBlockEntityBase;

/**
 * Builds Sophisticated Storage / Functional Storage setups for tests. Touches those mods' classes, so it must only be
 * called after checking that the mod is loaded (the JVM loads this class lazily, on first call).
 */
final class StorageModScenes {
    private StorageModScenes() {
    }

    static Block block(String id) {
        var block = ForgeRegistries.BLOCKS.getValue(new ResourceLocation(id));
        if (block == null || block == net.minecraft.world.level.block.Blocks.AIR) {
            throw new IllegalStateException("missing block " + id);
        }
        return block;
    }

    /**
     * Sophisticated Storage: a controller plus storages at the given positions (they must touch the controller or
     * each other). Returns the storages' item handlers in the given order.
     */
    static List<IItemHandler> buildSophisticated(GameTestHelper helper, BlockPos controllerPos, List<BlockPos> storages,
            List<String> storageBlocks) {
        helper.setBlock(controllerPos, block("sophisticatedstorage:controller"));
        for (int i = 0; i < storages.size(); i++) {
            helper.setBlock(storages.get(i), block(storageBlocks.get(i % storageBlocks.size())));
        }
        var controller = (ControllerBlockEntityBase) helper.getBlockEntity(controllerPos);
        controller.searchAndAddBoundables();
        return handlers(helper, storages);
    }

    /**
     * Functional Storage: a storage controller with drawers linked in the given order (as the Linking Tool does).
     */
    static List<IItemHandler> buildFunctional(GameTestHelper helper, BlockPos controllerPos, List<BlockPos> drawers,
            String drawerBlock) {
        helper.setBlock(controllerPos, block("functionalstorage:storage_controller"));
        for (var pos : drawers) {
            helper.setBlock(pos, block(drawerBlock));
        }
        var controller = (StorageControllerTile<?>) helper.getBlockEntity(controllerPos);
        var absolute = drawers.stream().map(helper::absolutePos).toArray(BlockPos[]::new);
        controller.addConnectedDrawers(LinkingToolItem.ActionMode.ADD, absolute);
        return handlers(helper, drawers);
    }

    /**
     * Index (into {@code positions}) of the storage whose slots a Sophisticated controller lists last.
     */
    static int sophisticatedLastStorageIndex(GameTestHelper helper, BlockPos controllerPos, List<BlockPos> positions) {
        var controller = (ControllerBlockEntityBase) helper.getBlockEntity(controllerPos);
        var order = controller.getStoragePositions();
        var lastAbsolute = order.get(order.size() - 1);
        for (int i = 0; i < positions.size(); i++) {
            if (helper.absolutePos(positions.get(i)).equals(lastAbsolute)) {
                return i;
            }
        }
        throw new IllegalStateException("last storage not found");
    }

    static int firstSlotOf(GameTestHelper helper, BlockPos controllerPos, net.minecraft.world.item.Item item) {
        var handler = itemHandler(helper.getBlockEntity(controllerPos));
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            if (handler.getStackInSlot(slot).is(item)) {
                return slot;
            }
        }
        return -1;
    }

    static int controllerSlots(GameTestHelper helper, BlockPos controllerPos) {
        return itemHandler(helper.getBlockEntity(controllerPos)).getSlots();
    }

    static int count(List<IItemHandler> handlers, net.minecraft.world.item.Item item) {
        int total = 0;
        for (var handler : handlers) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                var stack = handler.getStackInSlot(slot);
                if (stack.is(item)) {
                    total += stack.getCount();
                }
            }
        }
        return total;
    }

    static int insert(IItemHandler handler, ItemStack stack) {
        var remaining = stack.copy();
        for (int slot = 0; slot < handler.getSlots() && !remaining.isEmpty(); slot++) {
            remaining = handler.insertItem(slot, remaining, false);
        }
        return stack.getCount() - remaining.getCount();
    }

    static int extractAll(IItemHandler handler, net.minecraft.world.item.Item item) {
        int total = 0;
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            while (handler.getStackInSlot(slot).is(item)) {
                int got = handler.extractItem(slot, 64, false).getCount();
                if (got <= 0) {
                    break;
                }
                total += got;
            }
        }
        return total;
    }

    private static List<IItemHandler> handlers(GameTestHelper helper, List<BlockPos> positions) {
        var result = new ArrayList<IItemHandler>();
        for (var pos : positions) {
            result.add(itemHandler(helper.getBlockEntity(pos)));
        }
        return result;
    }

    private static IItemHandler itemHandler(BlockEntity be) {
        return be.getCapability(ForgeCapabilities.ITEM_HANDLER, null)
                .orElseThrow(() -> new IllegalStateException("no item handler on " + be));
    }
}
