package com.moulberry.flashback.screen.project_hub;

import com.moulberry.flashback.project.TikToks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.function.Consumer;

/** Picks the TikTok that projects or recordings become a new version of: one click, or a new TikTok. */
public class TikTokChooserScreen extends Screen {

    private final Screen returnTo;
    private final List<TikToks.TikTok> tiktoks;
    private final Consumer<TikToks.TikTok> onChosen;
    private final Runnable onNew;

    /** Both callbacks have to go to another screen themselves. */
    public TikTokChooserScreen(Screen returnTo, List<TikToks.TikTok> tiktoks, Consumer<TikToks.TikTok> onChosen, Runnable onNew) {
        super(Component.translatable("flashback.tiktok.choose"));
        this.returnTo = returnTo;
        this.tiktoks = List.copyOf(tiktoks);
        this.onChosen = onChosen;
        this.onNew = onNew;
    }

    @Override
    protected void init() {
        this.addRenderableWidget(new Choices(this.minecraft, this.width, this.height - 96, 40, 22));
        int x = this.width / 2 - 102;
        int y = this.height - 48;
        this.addRenderableWidget(Button.builder(Component.translatable("flashback.tiktok.new"), button -> this.onNew.run())
            .bounds(x, y, 100, 20).build());
        this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose())
            .bounds(x + 104, y, 100, 20).build());
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, this.width, this.height, HubStyle.BACKGROUND_TOP, HubStyle.BACKGROUND_BOTTOM);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        super.extractRenderState(graphics, mouseX, mouseY, a);
        graphics.centeredText(this.font, this.title, this.width / 2, 12, 0xFFFFFFFF);
        graphics.centeredText(this.font, Component.translatable("flashback.tiktok.choose.hint"), this.width / 2, 26, 0xFFA0A0A0);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.returnTo);
    }

    private class Choices extends ObjectSelectionList<Choices.Entry> {
        Choices(Minecraft minecraft, int width, int height, int y, int itemHeight) {
            super(minecraft, width, height, y, itemHeight);
            TikTokChooserScreen.this.tiktoks.forEach(tiktok -> this.addEntry(new Entry(tiktok)));
        }

        @Override
        public int getRowWidth() {
            return 260;
        }

        @Override
        public boolean keyPressed(KeyEvent keyEvent) {
            Entry selected = this.getSelected();
            if (keyEvent.isSelection() && selected != null) {
                TikTokChooserScreen.this.onChosen.accept(selected.tiktok);
                return true;
            }
            return super.keyPressed(keyEvent);
        }

        private class Entry extends ObjectSelectionList.Entry<Entry> {
            final TikToks.TikTok tiktok;

            Entry(TikToks.TikTok tiktok) {
                this.tiktok = tiktok;
            }

            @Override
            public Component getNarration() {
                return Component.translatable("narrator.select", this.tiktok.name());
            }

            @Override
            public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float partialTick) {
                var font = TikTokChooserScreen.this.font;
                int x = this.getContentX();
                int y = this.getContentY();
                int textY = y + (this.getContentHeight() - font.lineHeight) / 2 + 1;
                if (hovered) {
                    graphics.fill(x, y, x + this.getContentWidth(), y + this.getContentHeight(), 0x30FFFFFF);
                }
                graphics.fill(x, y + 1, x + 3, y + this.getContentHeight() - 1, HubStyle.ACCENT);
                Component right = Component.translatable("flashback.tiktok.version_count", this.tiktok.versions().size());
                int rightWidth = font.width(right);
                graphics.text(font, HubStyle.fit(font, this.tiktok.name(), this.getContentWidth() - rightWidth - 20), x + 8, textY, 0xFFFFFFFF, false);
                graphics.text(font, right, x + this.getContentWidth() - 4 - rightWidth, textY, 0xFF9A9A9A, false);
            }

            /** One click chooses: that is all this screen is for. */
            @Override
            public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
                TikTokChooserScreen.this.onChosen.accept(this.tiktok);
                return true;
            }
        }
    }
}
