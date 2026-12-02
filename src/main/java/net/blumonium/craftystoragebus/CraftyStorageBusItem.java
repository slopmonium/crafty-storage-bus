package net.blumonium.craftystoragebus;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

import appeng.items.parts.PartItem;

public class CraftyStorageBusItem extends PartItem<CraftyStorageBusPart> {
    public CraftyStorageBusItem(Properties properties) {
        super(properties, CraftyStorageBusPart.class, CraftyStorageBusPart::new);
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> lines,
            TooltipFlag advancedTooltips) {
        super.appendHoverText(stack, level, lines, advancedTooltips);
        lines.add(Component.translatable("item.craftystoragebus.crafty_storage_bus.tooltip.1")
                .withStyle(ChatFormatting.GRAY));
        lines.add(Component.translatable("item.craftystoragebus.crafty_storage_bus.tooltip.2")
                .withStyle(ChatFormatting.GRAY));
    }
}
