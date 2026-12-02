package net.blumonium.craftystoragebus.client;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Interactive mode for the profiler windows: shows the cursor, but doesn't pause or darken the game, so the heatmap
 * stays visible and live behind the windows. Opened/closed with the interact key (default F8); Esc also closes.
 */
public class ProfilerScreen extends Screen {
    public ProfilerScreen() {
        super(Component.translatable("gui.craftystoragebus.profiler.title"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void renderBackground(GuiGraphics graphics) {
        // No darkening: the game stays visible.
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        ProfilerUi.render(graphics, width, height, mouseX, mouseY, true);
    }

    @Override
    public void tick() {
        if (!ProfilerClient.isActive()) {
            onClose();
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        return ProfilerUi.mouseClicked(mouseX, mouseY, button) || super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        ProfilerUi.mouseDragged(mouseX, mouseY);
        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        ProfilerUi.mouseReleased();
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        return ProfilerUi.mouseScrolled(mouseX, mouseY, delta);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (ProfilerUi.filterFocused) {
            switch (keyCode) {
                case GLFW.GLFW_KEY_BACKSPACE -> ProfilerUi.backspace();
                case GLFW.GLFW_KEY_ESCAPE, GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> ProfilerUi.filterFocused = false;
                default -> {
                }
            }
            return true;
        }
        if (ProfilerClient.INTERACT.matches(keyCode, scanCode)) {
            onClose();
            return true;
        }
        if (ProfilerClient.TOGGLE.matches(keyCode, scanCode)) {
            ProfilerClient.toggle();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char c, int modifiers) {
        ProfilerUi.typed(c);
        return true;
    }

    @Override
    public void removed() {
        ProfilerUi.filterFocused = false;
        ProfilerUi.save();
    }
}
