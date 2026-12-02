package net.blumonium.craftystoragebus.client;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

import appeng.client.gui.implementations.StorageBusScreen;
import appeng.client.gui.style.ScreenStyle;
import appeng.client.gui.widgets.TabButton;
import appeng.core.definitions.AEItems;
import appeng.core.sync.network.NetworkHandler;
import appeng.core.sync.packets.SwitchGuisPacket;
import appeng.menu.implementations.StorageBusMenu;

import net.blumonium.craftystoragebus.menu.CraftableListMenu;

/**
 * AE2's storage bus screen, plus a tab button (next to "Priority") that opens the craftable list.
 */
public class CraftyStorageBusScreen extends StorageBusScreen {
    public CraftyStorageBusScreen(StorageBusMenu menu, Inventory playerInventory, Component title,
            ScreenStyle style) {
        super(menu, playerInventory, title, style);

        widgets.add("openCraftables", new TabButton(AEItems.CRAFTING_CARD.stack(),
                Component.translatable("gui.craftystoragebus.craftable_items"),
                btn -> NetworkHandler.instance().sendToServer(SwitchGuisPacket.openSubMenu(CraftableListMenu.TYPE))));
    }
}
