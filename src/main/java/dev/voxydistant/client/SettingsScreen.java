package dev.voxydistant.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

abstract class SettingsScreen extends Screen {
    SettingsScreen(Component title) { super(title); }

    //? if >=1.21.1 {
    // Screen.render calls this again before the widgets; we draw the background before labels.
    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {}
    //?}

    final void renderSettingsBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (minecraft.level == null) {
            //? if >=1.21.1 {
            super.renderBackground(graphics, mouseX, mouseY, partialTick);
            //?} else {
            /*super.renderBackground(graphics);
            *///?}
            return;
        }
        // Keep terrain visible through the settings overlay.
        graphics.fillGradient(0, 0, width, height, 0x80101010, 0x90101010);
        ClientEvents.backgroundRendered(this, graphics);
    }
}
