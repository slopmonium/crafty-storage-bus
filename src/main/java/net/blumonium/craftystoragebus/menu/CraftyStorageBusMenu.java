package net.blumonium.craftystoragebus.menu;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.MenuType;

import appeng.menu.implementations.MenuTypeBuilder;
import appeng.menu.implementations.StorageBusMenu;

import net.blumonium.craftystoragebus.CraftyStorageBusPart;

/**
 * The main menu of the Crafty Storage Bus: identical to AE2's storage bus menu (filter, upgrades, settings). It only
 * exists as a separate menu type so it can get its own screen, which adds the "Craftable Items" tab.
 */
public class CraftyStorageBusMenu extends StorageBusMenu {
    // MenuTypeBuilder queues the type for AE2's own menu registration, which runs after all mods are constructed
    // (CraftyStorageBusMod initializes this class in its constructor). The id ends up as
    // ae2:craftystoragebus_storage_bus.
    public static final MenuType<CraftyStorageBusMenu> TYPE = MenuTypeBuilder
            .create(CraftyStorageBusMenu::new, CraftyStorageBusPart.class)
            .build("craftystoragebus_storage_bus");

    @SuppressWarnings({ "unchecked", "rawtypes" })
    public CraftyStorageBusMenu(MenuType<CraftyStorageBusMenu> menuType, int id, Inventory ip,
            CraftyStorageBusPart host) {
        super((MenuType) menuType, id, ip, host);
    }
}
