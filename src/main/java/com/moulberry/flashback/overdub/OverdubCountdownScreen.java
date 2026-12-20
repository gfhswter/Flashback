package com.moulberry.flashback.overdub;

import com.moulberry.flashback.Flashback;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * "3, 2, 1" over the frozen overdub world. The session unfreezes the world and closes this screen when the
 * countdown ends; while it is open the player cannot move, so the take starts where frame zero was captured.
 */
public class OverdubCountdownScreen extends Screen {

    private final java.util.function.LongSupplier remaining;
    private final Component hint;

    public OverdubCountdownScreen() {
        this(Component.translatable("flashback.overdub.countdown_title"), Component.translatable("flashback.overdub.countdown_hint",
            Flashback.retakeOverdubKeyBind.getTranslatedKeyMessage()), OverdubSession::countdownRemainingMillis);
    }

    /** @param remaining milliseconds until it ends */
    public OverdubCountdownScreen(Component title, Component hint, java.util.function.LongSupplier remaining) {
        super(title);
        this.hint = hint;
        this.remaining = remaining;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        long remaining = this.remaining.getAsLong();
        int seconds = (int) Math.max(1, Math.ceil(remaining / 1000.0));
        float withinSecond = (remaining % 1000) / 1000f;

        // Each number starts large and settles, so the beat is readable at a glance
        float scale = 6.0f + 2.0f * withinSecond;
        graphics.pose().pushMatrix();
        graphics.pose().translate(this.width / 2f, this.height / 2f - 16);
        graphics.pose().scale(scale, scale);
        graphics.centeredText(this.font, Component.literal(String.valueOf(seconds)), 0, -this.font.lineHeight / 2, 0xFFFF5555);
        graphics.pose().popMatrix();

        graphics.centeredText(this.font, this.title, this.width / 2, this.height / 2 + 34, 0xFFFFFFFF);
        graphics.centeredText(this.font, this.hint, this.width / 2, this.height / 2 + 48, 0xFFAAAAAA);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        // Keep the world visible: only a light dim, no blur
        graphics.fill(0, 0, this.width, this.height, 0x40000000);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }
}
