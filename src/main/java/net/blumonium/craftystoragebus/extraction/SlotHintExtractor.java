package net.blumonium.craftystoragebus.extraction;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.IItemHandler;

import appeng.api.stacks.AEItemKey;

/**
 * Remembers the slot each item was last found in (or inserted into) and tries that slot first. Falls back to a full scan (which then
 * records the new slot), so it is always correct; it is only faster when items stay where they are, as they do in
 * drawers and storage controllers.
 * <p>
 * Extraction and insertion semantics mirror AE2's own item-handler wrapper (ExternalStorageFacade), including its
 * handling of slots holding more than a stack; only the order in which slots are tried differs.
 */
public final class SlotHintExtractor implements FastExtractor {
    private final BlockEntity owner;
    private final IItemHandler handler;
    private final Map<AEItemKey, Integer> lastSlot = new HashMap<>();

    public SlotHintExtractor(BlockEntity owner, IItemHandler handler) {
        this.owner = owner;
        this.handler = handler;
    }

    @Override
    public boolean isValid() {
        return !owner.isRemoved();
    }

    @Override
    public long extract(AEItemKey what, long amount, boolean simulate) {
        int wanted = (int) Math.min(amount, Integer.MAX_VALUE);
        int slots = handler.getSlots();
        long total = 0;

        Integer hint = lastSlot.get(what);
        if (hint != null && hint < slots) {
            total += extractFromSlot(hint, what, wanted, simulate);
            if (total >= wanted) {
                return total;
            }
        }

        for (int slot = 0; slot < slots && total < wanted; slot++) {
            if (hint != null && slot == hint) {
                continue;
            }
            int got = extractFromSlot(slot, what, (int) (wanted - total), simulate);
            if (got > 0) {
                total += got;
                lastSlot.put(what, slot);
            }
        }
        return total;
    }

    @Override
    public long insert(AEItemKey what, long amount, boolean simulate) {
        int wanted = (int) Math.min(amount, Integer.MAX_VALUE);
        if (wanted <= 0) {
            return 0;
        }
        ItemStack remaining = what.toStack(wanted);
        int slots = handler.getSlots();

        Integer hint = lastSlot.get(what);
        if (hint != null && hint < slots) {
            remaining = handler.insertItem(hint, remaining, simulate);
            if (remaining.isEmpty()) {
                return wanted;
            }
        }

        // Like AE2: try every slot in order until it all fits; remember the first slot that took some.
        for (int slot = 0; slot < slots && !remaining.isEmpty(); slot++) {
            if (hint != null && slot == hint) {
                continue;
            }
            int before = remaining.getCount();
            remaining = handler.insertItem(slot, remaining, simulate);
            if (remaining.getCount() < before && !simulate) {
                lastSlot.put(what, slot);
                hint = slot;
            }
        }
        return wanted - remaining.getCount();
    }

    private int extractFromSlot(int slot, AEItemKey what, int maxExtract, boolean simulate) {
        ItemStack inSlot = handler.getStackInSlot(slot);
        if (!what.matches(inSlot)) {
            return 0;
        }
        if (simulate) {
            int amountInSlot = inSlot.getCount();
            int extracted = guardedExtract(slot, maxExtract, true);
            // Same heuristic as AE2: a simulated extraction can't loop, so trust the slot's count for oversized slots.
            if (extracted == what.getMaxStackSize() && maxExtract > what.getMaxStackSize()
                    && amountInSlot > what.getMaxStackSize()) {
                return Math.min(amountInSlot, maxExtract);
            }
            return extracted;
        }
        // Item handlers usually hand out at most one stack per call, so loop.
        int total = 0;
        while (total < maxExtract) {
            int extracted = guardedExtract(slot, maxExtract - total, false);
            if (extracted <= 0) {
                break;
            }
            total += extracted;
        }
        return total;
    }

    private int guardedExtract(int slot, int maxExtract, boolean simulate) {
        return Math.min(handler.extractItem(slot, maxExtract, simulate).getCount(), maxExtract);
    }
}
