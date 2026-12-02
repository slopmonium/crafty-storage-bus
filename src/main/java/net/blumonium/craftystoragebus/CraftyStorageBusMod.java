package net.blumonium.craftystoragebus;

import java.util.Objects;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraftforge.event.BuildCreativeModeTabContentsEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

import appeng.api.ids.AECreativeTabIds;
import appeng.api.parts.PartModels;
import appeng.api.upgrades.Upgrades;
import appeng.core.definitions.AEParts;
import appeng.items.parts.PartModelsHelper;

import net.blumonium.craftystoragebus.menu.CraftableListMenu;
import net.blumonium.craftystoragebus.menu.CraftyStorageBusMenu;

@Mod(CraftyStorageBusMod.MOD_ID)
public final class CraftyStorageBusMod {
    public static final String MOD_ID = "craftystoragebus";
    public static final Logger LOG = LogUtils.getLogger();

    private static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, MOD_ID);

    public static final RegistryObject<CraftyStorageBusItem> CRAFTY_STORAGE_BUS = ITEMS.register(
            "crafty_storage_bus",
            () -> new CraftyStorageBusItem(new Item.Properties()));

    public CraftyStorageBusMod() {
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();

        // AE2 bakes part models from a static list that is frozen before model loading,
        // so the models of our part have to be announced during mod construction.
        PartModels.registerModels(PartModelsHelper.createModels(CraftyStorageBusPart.class));

        // MenuTypeBuilder hands our menu types to AE2's menu registration, which runs after all mods are
        // constructed, so make sure the classes holding them are initialized now.
        Objects.requireNonNull(CraftyStorageBusMenu.TYPE);
        Objects.requireNonNull(CraftableListMenu.TYPE);

        net.blumonium.craftystoragebus.profiler.ProfilerNetwork.register();

        ITEMS.register(modBus);
        modBus.addListener(CraftyStorageBusMod::addToCreativeTab);
        modBus.addListener(CraftyStorageBusMod::onLoadComplete);
    }

    private static void addToCreativeTab(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == AECreativeTabIds.MAIN) {
            event.accept(CRAFTY_STORAGE_BUS);
        }
    }

    /**
     * AE2 decides which upgrade cards fit a machine per item. Give the Crafty Storage Bus exactly the cards (and
     * maximum counts) AE2's storage bus accepts, including any another addon registered for it. Runs after every mod's
     * common setup, where AE2 registers its own.
     */
    private static void onLoadComplete(FMLLoadCompleteEvent event) {
        event.enqueueWork(() -> {
            var storageBus = AEParts.STORAGE_BUS.asItem();
            var craftyBus = CRAFTY_STORAGE_BUS.get();
            for (var item : ForgeRegistries.ITEMS) {
                if (Upgrades.isUpgradeCardItem(item)) {
                    int max = Upgrades.getMaxInstallable(item, storageBus);
                    if (max > 0 && Upgrades.getMaxInstallable(item, craftyBus) == 0) {
                        Upgrades.add(item, craftyBus, max);
                    }
                }
            }
        });
    }

    public static ResourceLocation id(String path) {
        return new ResourceLocation(MOD_ID, path);
    }
}
