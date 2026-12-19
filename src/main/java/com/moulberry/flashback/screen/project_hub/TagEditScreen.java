package com.moulberry.flashback.screen.project_hub;

import com.moulberry.flashback.project.ItemTags;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Gives tags to one or more items of {@link ItemTags}: type a new tag, or click one that is already in use.
 * Nothing is stored until "Done"; the caller saves the file.
 */
public class TagEditScreen extends Screen {
    private static final int CHIP_HEIGHT = 14;
    private static final int GAP = 4;

    private final Screen returnTo;
    private final ItemTags tags;
    private final List<String> keys;
    private final Runnable onDone;
    /** The tags of each item as they will be stored. */
    private final Map<String, LinkedHashSet<String>> working = new LinkedHashMap<>();
    /** Every tag that can be clicked: those in use anywhere, then those typed here. */
    private final List<String> known = new ArrayList<>();

    private EditBox box;
    private int panelX;
    private int panelWidth;
    private int chipsY;
    private int chipsHeight;
    private double scroll;
    private int contentHeight;
    private final List<Chip> chips = new ArrayList<>();

    /** {@code y} inside the scrolled content. */
    private record Chip(String tag, String label, int x, int y, int width, int holders) {}

    /** {@code keys}: the items, as {@code tags} names them. {@code onDone} runs after the tags were changed. */
    public TagEditScreen(Screen returnTo, Component title, ItemTags tags, List<String> keys, Runnable onDone) {
        super(title);
        this.returnTo = returnTo;
        this.tags = tags;
        this.keys = List.copyOf(keys);
        this.onDone = onDone;
        for (String key : this.keys) {
            this.working.put(key, new LinkedHashSet<>(tags.of(key)));
        }
        this.known.addAll(tags.counts().keySet());
    }

    @Override
    protected void init() {
        this.panelWidth = Math.min(380, this.width - 24);
        this.panelX = (this.width - this.panelWidth) / 2;
        int top = Math.max(12, this.height / 2 - 120);

        this.box = new EditBox(this.font, this.panelX + 6, top + 33, this.panelWidth - 12, 10, this.box, Component.translatable("flashback.tags.new_hint"));
        this.box.setBordered(false);
        this.box.setTextColor(HubStyle.TEXT);
        this.box.setMaxLength(ItemTags.MAX_TAG_LENGTH + 1);
        this.box.setResponder(text -> this.layoutChips());
        this.addRenderableWidget(this.box);

        int buttonY = Math.min(this.height - 32, top + 216);
        this.chipsY = top + 56;
        this.chipsHeight = Math.max(CHIP_HEIGHT, buttonY - 8 - this.chipsY);

        HubButton done = this.addRenderableWidget(new HubButton(HubButton.Style.PRIMARY, CommonComponents.GUI_DONE, this::done));
        HubButton cancel = this.addRenderableWidget(new HubButton(HubButton.Style.SECONDARY, CommonComponents.GUI_CANCEL, this::onClose));
        int doneWidth = this.font.width(done.getMessage()) + 26;
        int cancelWidth = this.font.width(cancel.getMessage()) + 14;
        done.place(this.panelX + this.panelWidth - doneWidth, buttonY, doneWidth, 20);
        cancel.place(this.panelX + this.panelWidth - doneWidth - 6 - cancelWidth, buttonY, cancelWidth, 20);
        this.layoutChips();
    }

    @Override
    protected void setInitialFocus() {
        this.setInitialFocus(this.box);
    }

    private int holders(String tag) {
        int count = 0;
        for (LinkedHashSet<String> set : this.working.values()) {
            if (set.contains(tag)) count++;
        }
        return count;
    }

    /** The tags in rows, those the items already have first. While typing only the tags with those letters. */
    private void layoutChips() {
        this.chips.clear();
        String typed = this.box == null ? null : ItemTags.clean(this.box.getValue());
        List<String> order = new ArrayList<>();
        for (String tag : this.known) {
            if (this.holders(tag) > 0) order.add(tag);
        }
        for (String tag : this.known) {
            if (this.holders(tag) == 0) order.add(tag);
        }
        int x = 0;
        int y = 0;
        for (String tag : order) {
            if (typed != null && !tag.contains(typed)) {
                continue;
            }
            int holders = this.holders(tag);
            String label = "#" + tag;
            if (holders > 0 && holders < this.keys.size()) {
                label += "  " + holders + "/" + this.keys.size();
            }
            int width = this.font.width(label) + 10;
            if (x > 0 && x + width > this.panelWidth) {
                x = 0;
                y += CHIP_HEIGHT + GAP;
            }
            this.chips.add(new Chip(tag, label, this.panelX + x, y, width, holders));
            x += width + GAP;
        }
        this.contentHeight = this.chips.isEmpty() ? 0 : y + CHIP_HEIGHT;
        this.scroll = Mth.clamp(this.scroll, 0, Math.max(0, this.contentHeight - this.chipsHeight));
    }

    /** On all of the items, or off all of them when every one already has it. */
    private void toggle(String tag) {
        boolean all = this.holders(tag) == this.keys.size();
        for (LinkedHashSet<String> set : this.working.values()) {
            if (all) {
                set.remove(tag);
            } else if (set.size() < ItemTags.MAX_TAGS_PER_ITEM) {
                set.add(tag);
            }
        }
        this.layoutChips();
    }

    /** False when nothing usable was typed. */
    private boolean addTyped() {
        String tag = ItemTags.clean(this.box.getValue());
        if (tag == null) {
            return false;
        }
        if (!this.known.contains(tag)) {
            this.known.add(tag);
        }
        if (this.holders(tag) < this.keys.size()) {
            this.toggle(tag);
        }
        this.box.setValue("");
        return true;
    }

    private void done() {
        // A tag still in the field counts too: nobody expects it to be lost
        this.addTyped();
        this.working.forEach(this.tags::set);
        this.onDone.run();
        this.minecraft.gui.setScreen(this.returnTo);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.returnTo);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        boolean enter = event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER;
        if (enter && this.box.isFocused()) {
            // Enter adds what was typed, and on an empty field finishes
            if (!this.addTyped()) {
                this.done();
            }
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(net.minecraft.client.input.CharacterEvent event) {
        // A space or comma ends a tag, like Enter
        if (this.box.isFocused() && (event.codepoint() == ' ' || event.codepoint() == ',')) {
            this.addTyped();
            return true;
        }
        return super.charTyped(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            Chip chip = this.chipAt(event.x(), event.y());
            if (chip != null) {
                this.toggle(chip.tag());
                this.setFocused(this.box);
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        this.scroll = Mth.clamp(this.scroll - scrollY * (CHIP_HEIGHT + GAP), 0, Math.max(0, this.contentHeight - this.chipsHeight));
        return true;
    }

    private Chip chipAt(double x, double y) {
        if (y < this.chipsY || y >= this.chipsY + this.chipsHeight) {
            return null;
        }
        double contentY = y - this.chipsY + this.scroll;
        for (Chip chip : this.chips) {
            if (x >= chip.x() && x < chip.x() + chip.width() && contentY >= chip.y() && contentY < chip.y() + CHIP_HEIGHT) {
                return chip;
            }
        }
        return null;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, this.width, this.height, HubStyle.BACKGROUND_TOP, HubStyle.BACKGROUND_BOTTOM);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        int fieldY = this.box.getY() - 5;
        graphics.text(this.font, HubStyle.fit(this.font, this.title.getString(), this.panelWidth), this.panelX, fieldY - 26, HubStyle.TEXT, false);
        graphics.text(this.font, HubStyle.fit(this.font, Component.translatable("flashback.tags.explanation").getString(), this.panelWidth),
            this.panelX, fieldY - 13, HubStyle.MUTED, false);
        HubStyle.searchField(graphics, this.font, this.box, "flashback.tags.new_hint", this.panelX, fieldY, this.panelWidth);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);

        if (this.chips.isEmpty()) {
            String key = this.known.isEmpty() ? "flashback.tags.none_yet" : "flashback.tags.none_found";
            graphics.text(this.font, HubStyle.fit(this.font, Component.translatable(key).getString(), this.panelWidth),
                this.panelX, this.chipsY + 3, HubStyle.FAINT, false);
            return;
        }
        Chip hovered = this.chipAt(mouseX, mouseY);
        int offset = (int) Math.round(this.scroll);
        graphics.enableScissor(this.panelX, this.chipsY, this.panelX + this.panelWidth, this.chipsY + this.chipsHeight);
        for (Chip chip : this.chips) {
            int state = chip.holders() == 0 ? 0 : chip.holders() == this.keys.size() ? 2 : 1;
            HubStyle.chip(graphics, this.font, chip.label(), chip.x(), this.chipsY + chip.y() - offset, chip.width(), CHIP_HEIGHT,
                state, chip == hovered);
        }
        graphics.disableScissor();
    }
}
