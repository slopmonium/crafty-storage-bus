package net.blumonium.craftystoragebus.client;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

import appeng.client.gui.AEBaseScreen;
import appeng.client.gui.Icon;
import appeng.client.gui.implementations.AESubScreen;
import appeng.client.gui.style.ScreenStyle;
import appeng.client.gui.widgets.IconButton;
import appeng.menu.SlotSemantics;

import net.blumonium.craftystoragebus.menu.CraftableListMenu;

/**
 * Edits the craftable list. Laid out like the storage bus filter: drop items (or drag them from JEI/REI/EMI) into the
 * grid; the left toolbar has "add everything from the attached inventory" and "clear".
 */
public class CraftableListScreen extends AEBaseScreen<CraftableListMenu> {
    public CraftableListScreen(CraftableListMenu menu, Inventory playerInventory, Component title,
            ScreenStyle style) {
        super(menu, playerInventory, title, style);
        AESubScreen.addBackButton(menu, "back", widgets);

        addToLeftToolbar(new SimpleIconButton(Icon.WRENCH,
                Component.translatable("gui.craftystoragebus.add_from_inventory"),
                Component.translatable("gui.craftystoragebus.add_from_inventory.hint"),
                menu::addFromInventory));
        addToLeftToolbar(new SimpleIconButton(Icon.CLEAR,
                Component.translatable("gui.craftystoragebus.clear_craftables"),
                Component.translatable("gui.craftystoragebus.clear_craftables.hint"),
                menu::clear));
    }

    @Override
    protected void updateBeforeRender() {
        super.updateBeforeRender();
        long used = menu.getSlots(SlotSemantics.CONFIG).stream().filter(s -> s.hasItem()).count();
        setTextContent("craftable_count", Component.translatable("gui.craftystoragebus.craftable_count", used,
                menu.getSlotsInUse()));
    }

    private static final class SimpleIconButton extends IconButton {
        private final Icon icon;

        SimpleIconButton(Icon icon, Component title, Component hint, Runnable onPress) {
            super(btn -> onPress.run());
            this.icon = icon;
            setMessage(Component.empty().append(title).append("\n").append(hint));
        }

        @Override
        protected Icon getIcon() {
            return icon;
        }
    }
}
