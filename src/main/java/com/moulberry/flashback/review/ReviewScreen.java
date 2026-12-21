package com.moulberry.flashback.review;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** The same panels as while walking around, with a mouse pointer to click on them. */
final class ReviewScreen extends Screen {
    private boolean scrubbing;

    ReviewScreen() {
        super(Component.translatable("flashback.review"));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {}

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        if (ReviewMode.isOn()) ReviewHud.draw(graphics, mouseX, mouseY, true);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_TAB) {
            this.onClose();
            return true;
        }
        if (event.key() == GLFW.GLFW_KEY_LEFT || event.key() == GLFW.GLFW_KEY_RIGHT) {
            ReviewMode.stepShot(event.key() == GLFW.GLFW_KEY_LEFT ? -1 : 1);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            ReviewMode.togglePlaying();
            return true;
        }
        if (event.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT || ReviewHud.click(event.x(), event.y())) return true;
        if (ReviewHud.onTimeline(event.x(), event.y())) {
            this.scrubbing = true;
            ReviewMode.seek(ReviewHud.tickAt(event.x()));
        } else if (!ReviewHud.onPanel(event.x(), event.y())) {
            // Into the world again, to go on drawing
            this.onClose();
        }
        return true;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (this.scrubbing) {
            int tick = ReviewHud.tickAt(event.x());
            if (tick != ReviewMode.currentTick()) ReviewMode.seek(tick);
        }
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        this.scrubbing = false;
        return true;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        if (!ReviewHud.scrollList(x, y, scrollY) && scrollY != 0) ReviewMode.scrub(scrollY);
        return true;
    }
}
