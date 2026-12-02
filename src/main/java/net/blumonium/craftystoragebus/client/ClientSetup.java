package net.blumonium.craftystoragebus.client;

import net.minecraft.world.inventory.MenuType;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

import appeng.init.client.InitScreens;
import appeng.menu.implementations.StorageBusMenu;

import net.blumonium.craftystoragebus.CraftyStorageBusMod;
import net.blumonium.craftystoragebus.menu.CraftableListMenu;
import net.blumonium.craftystoragebus.menu.CraftyStorageBusMenu;

@Mod.EventBusSubscriber(modid = CraftyStorageBusMod.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class ClientSetup {
    private ClientSetup() {
    }

    @SubscribeEvent
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            // Style files live in assets/ae2/screens/ because AE2 resolves screen styles in its own namespace.
            InitScreens.register((MenuType<StorageBusMenu>) (MenuType) CraftyStorageBusMenu.TYPE,
                    CraftyStorageBusScreen::new, "/screens/craftystoragebus_storage_bus.json");
            InitScreens.register(CraftableListMenu.TYPE, CraftableListScreen::new,
                    "/screens/craftystoragebus_craftable_list.json");
        });
    }
}
