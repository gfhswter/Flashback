package com.moulberry.flashback.review;

import com.moulberry.flashback.review.ReviewNote.Kind;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.UUID;

/** "What should change?" over the world, right after something was drawn. */
final class ReviewTextScreen extends Screen {
    private static final int LINES = 4;

    private final boolean toCursor;
    private final UUID id;
    /** Says what is still wrong with something that was done. */
    private final boolean again;
    private EditBox box;

    ReviewTextScreen(boolean toCursor, UUID id, boolean again) {
        super(Component.translatable(again ? "flashback.review.again.title" : "flashback.review.text.title"));
        this.toCursor = toCursor;
        this.id = id;
        this.again = again;
    }

    private int left() {
        return (this.width - this.boxWidth()) / 2;
    }

    private int boxWidth() {
        return Math.min(380, this.width - 20);
    }

    private int top() {
        return this.height - ReviewHud.BOTTOM - 100;
    }

    @Override
    protected void init() {
        ReviewNote note = ReviewMode.notes.get(this.id);
        String value = this.box != null ? this.box.getValue() : note == null || this.again ? "" : note.text;
        this.box = new EditBox(this.font, this.left() + 10, this.top() + 76, this.boxWidth() - 20, 12, this.title);
        this.box.setMaxLength(ReviewNote.MAX_TEXT_LENGTH);
        this.box.setBordered(false);
        this.box.setTextColor(ReviewHud.TEXT);
        this.box.setHint(Component.translatable(this.again ? "flashback.review.again.hint" : "flashback.review.text.hint"));
        this.box.setValue(value);
        this.addRenderableWidget(this.box);
        this.setInitialFocus(this.box);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER) {
            this.save();
            return true;
        }
        return super.keyPressed(event);
    }

    private void save() {
        ReviewNote note = ReviewMode.isOn() ? ReviewMode.notes.get(this.id) : null;
        String text = this.box.getValue().trim();
        if (note != null && this.again) {
            ReviewMode.sayAgain(note, text);
        } else if (note != null && !note.text.equals(text)) {
            ReviewMode.remember(note);
            note.text = text;
            ReviewMode.notes.save();
        }
        this.leave();
    }

    /** Escape: the drawing stays without a text. Something that isn't good yet isn't marked before it was said. */
    @Override
    public void onClose() {
        this.leave();
    }

    private void leave() {
        this.minecraft.gui.setScreen(this.toCursor && ReviewMode.isOn() ? new ReviewScreen() : null);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        return ReviewHud.click(event.x(), event.y()) || super.mouseClicked(event, doubleClick);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        // The world with the drawing stays in sight
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        ReviewNote note = ReviewMode.isOn() ? ReviewMode.notes.get(this.id) : null;
        if (note == null) return;
        ReviewHud.zones.clear();
        int x = this.left(), y = this.top(), width = this.boxWidth();
        ReviewHud.panel(graphics, x, y, width, 96);
        graphics.fill(x, y, x + 3, y + 96, note.kind.colour);
        graphics.text(this.font, this.title, x + 10, y + 7, ReviewHud.TEXT, false);
        String detail = ReviewHud.detail(note);
        graphics.text(this.font, detail, x + width - 8 - this.font.width(detail), y + 7, ReviewHud.MUTED, false);

        if (this.again) {
            String done = note.answer != null ? I18n.get("flashback.review.answer", note.answer) : note.text;
            List<FormattedCharSequence> lines = this.font.split(Component.literal(done), width - 20);
            for (int i = 0; i < Math.min(2, lines.size()); i++) graphics.text(this.font, lines.get(i), x + 10, y + 20 + i * 10, ReviewHud.MUTED, false);
        } else {
            // The colour can still be another one
            int at = x + 10;
            for (Kind kind : Kind.values()) {
                String name = I18n.get(kind.key());
                int w = this.font.width(name) + 18;
                boolean chosen = note.kind == kind;
                graphics.fill(at, y + 20, at + w, y + 33, chosen ? 0x50FFFFFF & 0xFF000000 | kind.colour & 0xFFFFFF : 0x30FFFFFF);
                graphics.fill(at + 4, y + 24, at + 9, y + 29, kind.colour);
                graphics.text(this.font, name, at + 13, y + 23, chosen ? ReviewHud.TEXT : ReviewHud.MUTED, false);
                ReviewHud.zone(at, y + 20, w, 13, () -> this.recolour(kind));
                at += w + 4;
            }
        }
        // A long text (spoken into the computer, say) is shown in full above the line it is typed in
        List<FormattedCharSequence> lines = this.font.split(Component.literal(this.box.getValue()), width - 20);
        if (lines.size() > 1) {
            int from = Math.max(0, lines.size() - LINES + 1);
            for (int i = from; i < lines.size(); i++) graphics.text(this.font, lines.get(i), x + 10, y + 41 + (i - from) * 10, ReviewHud.TEXT, false);
        }
        graphics.fill(x + 6, y + 71, x + width - 6, y + 90, 0xC0000000);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);

        String keys = I18n.get(this.again ? "flashback.review.again.keys" : "flashback.review.text.keys");
        graphics.text(this.font, keys, x + (width - this.font.width(keys)) / 2, y + 100, ReviewHud.TEXT, true);
    }

    private void recolour(Kind kind) {
        ReviewNote note = ReviewMode.notes.get(this.id);
        if (note == null || note.kind == kind) return;
        ReviewMode.remember(note);
        for (ReviewNote.Shape shape : note.shapes) if (shape.kind == note.kind) shape.kind = kind;
        note.kind = kind;
        ReviewMode.colour = kind;
        ReviewMode.notes.save();
        ReviewPictures.take(note);
    }
}
