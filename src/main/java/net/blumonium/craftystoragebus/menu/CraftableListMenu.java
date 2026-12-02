package net.blumonium.craftystoragebus.menu;

import java.util.HashSet;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.MenuType;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.storage.ISubMenuHost;
import appeng.menu.AEBaseMenu;
import appeng.menu.ISubMenu;
import appeng.menu.SlotSemantics;
import appeng.menu.implementations.MenuTypeBuilder;
import appeng.core.definitions.AEItems;
import appeng.menu.guisync.GuiSync;
import appeng.menu.slot.FakeSlot;
import appeng.menu.slot.IOptionalSlotHost;
import appeng.menu.slot.OptionalFakeSlot;

import net.blumonium.craftystoragebus.CraftyStorageBusPart;

/**
 * Sub-menu of the Crafty Storage Bus that edits its craftable list: a grid of "ghost" slots that works just like
 * the storage bus filter, plus actions to fill it from the attached inventory or clear it.
 */
public class CraftableListMenu extends AEBaseMenu implements ISubMenu, IOptionalSlotHost {
    public static final String ACTION_CLEAR = "clearCraftables";
    public static final String ACTION_ADD_FROM_INVENTORY = "addCraftablesFromInventory";

    public static final MenuType<CraftableListMenu> TYPE = MenuTypeBuilder
            .create(CraftableListMenu::new, CraftyStorageBusPart.class)
            .build("craftystoragebus_craftable_list");

    private final CraftyStorageBusPart host;

    /**
     * Installed capacity cards (the client can't see the part's upgrade inventory from this sub-menu).
     */
    @GuiSync(20)
    public int capacityCards;

    public CraftableListMenu(int id, Inventory playerInventory, CraftyStorageBusPart host) {
        super(TYPE, id, playerInventory, host);
        this.host = host;

        // Same layout as the storage bus filter: 2 rows always, 5 more rows unlocked by capacity cards.
        var inv = host.getCraftableConfig().createMenuWrapper();
        for (int i = 0; i < inv.size(); i++) {
            int row = i / 9;
            if (row < 2) {
                addSlot(new FakeSlot(inv, i), SlotSemantics.CONFIG);
            } else {
                addSlot(new OptionalFakeSlot(inv, this, i, row - 2), SlotSemantics.CONFIG);
            }
        }
        if (isServerSide()) {
            capacityCards = host.getInstalledUpgrades(AEItems.CAPACITY_CARD);
        }
        createPlayerInventorySlots(playerInventory);

        registerClientAction(ACTION_CLEAR, this::clear);
        registerClientAction(ACTION_ADD_FROM_INVENTORY, this::addFromInventory);
    }

    @Override
    public ISubMenuHost getHost() {
        return host;
    }

    @Override
    public boolean isSlotEnabled(int group) {
        return capacityCards > group;
    }

    @Override
    public void broadcastChanges() {
        if (isServerSide()) {
            capacityCards = host.getInstalledUpgrades(AEItems.CAPACITY_CARD);
            // Like AE2's storage bus menu: rows that are no longer unlocked lose their entries.
            for (var slot : slots) {
                if (slot instanceof OptionalFakeSlot optional && !optional.isSlotEnabled()
                        && !optional.getDisplayStack().isEmpty()) {
                    optional.clearStack();
                }
            }
        }
        super.broadcastChanges();
    }

    /**
     * Number of craftable slots currently unlocked.
     */
    public int getSlotsInUse() {
        return Math.min(CraftyStorageBusPart.CRAFTABLE_SLOTS, 18 + capacityCards * 9);
    }

    public void clear() {
        if (isClientSide()) {
            sendClientAction(ACTION_CLEAR);
            return;
        }
        host.getCraftableConfig().clear();
        broadcastChanges();
    }

    /**
     * Adds every key currently in the attached inventory to the craftable list (keeping what is already there), as
     * long as there are free unlocked slots.
     */
    public void addFromInventory() {
        if (isClientSide()) {
            sendClientAction(ACTION_ADD_FROM_INVENTORY);
            return;
        }

        var config = host.getCraftableConfig();
        var present = new HashSet<AEKey>();
        for (int i = 0; i < config.size(); i++) {
            var key = config.getKey(i);
            if (key != null) {
                present.add(key);
            }
        }

        var slot = 0;
        int inUse = host.getCraftableSlotsInUse(); // only unlocked rows
        config.beginBatch();
        try {
            for (var entry : host.getInternalHandler().getAvailableStacks()) {
                var key = entry.getKey();
                if (!present.add(key)) {
                    continue;
                }
                while (slot < inUse && config.getKey(slot) != null) {
                    slot++;
                }
                if (slot >= inUse) {
                    break; // List is full.
                }
                config.setStack(slot, new GenericStack(key, 1));
            }
        } finally {
            config.endBatch();
        }
        broadcastChanges();
    }
}
