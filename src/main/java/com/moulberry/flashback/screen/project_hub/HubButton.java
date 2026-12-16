package com.moulberry.flashback.screen.project_hub;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.network.chat.Component;

/** The hub's flat buttons: a filled main action, an outlined secondary one, and a tab with an underline. */
final class HubButton extends AbstractButton {
    enum Style { PRIMARY, SECONDARY, TAB }

    private final Style style;
    private final Runnable action;
    private boolean selected;

    HubButton(Style style, Component label, Runnable action) {
        super(0, 0, 60, 20, label);
        this.style = style;
        this.action = action;
    }

    void setSelected(boolean selected) {
        this.selected = selected;
    }

    void place(int x, int y, int width, int height) {
        this.setPosition(x, y);
        this.setSize(width, height);
    }

    @Override
    public void onPress(InputWithModifiers input) {
        this.action.run();
    }

    @Override
    protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        Font font = Minecraft.getInstance().font;
        int x = this.getX();
        int y = this.getY();
        int width = this.getWidth();
        int height = this.getHeight();
        boolean lit = this.active && this.isHoveredOrFocused();
        int textColour;

        switch (this.style) {
            case PRIMARY -> {
                int fill = !this.active ? 0xFF2B2D34 : lit ? HubStyle.ACCENT_HOVER : HubStyle.ACCENT;
                graphics.fill(x, y, x + width, y + height, fill);
                textColour = this.active ? HubStyle.ACCENT_DARK : HubStyle.FAINT;
            }
            case SECONDARY -> {
                graphics.fill(x, y, x + width, y + height, lit ? HubStyle.CARD_HOVER : HubStyle.CARD);
                HubStyle.border(graphics, x, y, width, height, lit ? HubStyle.ACCENT : HubStyle.LINE);
                textColour = !this.active ? HubStyle.FAINT : lit ? HubStyle.TEXT : 0xFFD6D5D2;
            }
            default -> {
                if (lit && !this.selected) {
                    graphics.fill(x, y, x + width, y + height, 0x18FFFFFF);
                }
                if (this.selected) {
                    graphics.fill(x, y + height - 2, x + width, y + height, HubStyle.ACCENT);
                }
                textColour = this.selected ? HubStyle.TEXT : lit ? 0xFFD6D5D2 : HubStyle.MUTED;
            }
        }

        String label = HubStyle.fit(font, this.getMessage().getString(), width - 6);
        int textY = y + (height - font.lineHeight) / 2 + (this.style == Style.TAB ? 0 : 1);
        graphics.text(font, label, x + (width - font.width(label)) / 2, textY, textColour, false);
    }

    /** A clicked tab leaves focus on the search box, so typing keeps filtering the list. */
    @Override
    public boolean shouldTakeFocusAfterInteraction() {
        return this.style != Style.TAB;
    }

    @Override
    protected void updateWidgetNarration(NarrationElementOutput output) {
        this.defaultButtonNarrationText(output);
    }
}
