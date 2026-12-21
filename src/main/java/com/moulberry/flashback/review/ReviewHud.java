package com.moulberry.flashback.review;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.review.ReviewMode.Tool;
import com.moulberry.flashback.review.ReviewNote.Kind;
import com.moulberry.flashback.review.ReviewNote.Status;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** The panels around the picture: the tools, the timeline with its shots and flags, and the list of notes. */
public final class ReviewHud {
    static final int TEXT = 0xFFF1EEE7;
    static final int MUTED = 0xFFA9AEB9;
    private static final int FAINT = 0xFF6D727D;
    private static final int PANEL = 0xD0101218;
    private static final int LINE = 0xFF2F333D;
    private static final int ACCENT = 0xFFEDA93F;
    private static final int ACCENT_DARK = 0xFF1B1408;
    private static final int GOOD = 0xFF5FD96A;

    /** How much room the timeline takes at the bottom. */
    static final int BOTTOM = 46;
    private static final int MARGIN = 8;
    private static final int BAR = 14;
    private static final int ROW = 34;

    record Zone(int x, int y, int width, int height, Runnable run) {
        boolean has(double px, double py) {
            return px >= this.x && px < this.x + this.width && py >= this.y && py < this.y + this.height;
        }
    }

    /** What can be clicked, as it was drawn last. */
    static final List<Zone> zones = new ArrayList<>();
    private static int timelineX;
    private static int timelineY;
    private static int timelineWidth = 1;
    @Nullable private static Zone list;
    private static final List<Zone> panels = new ArrayList<>();
    private static double listScroll;
    private static int mouseX;
    private static int mouseY;
    private static boolean pointer;

    private ReviewHud() {}

    /** From the game's own HUD, every frame. */
    public static void draw(GuiGraphicsExtractor graphics) {
        if (!ReviewMode.isOn() || Minecraft.getInstance().gui.screen() instanceof ReviewScreen || Flashback.EXPORT_JOB != null) return;
        draw(graphics, -1, -1, false);
    }

    static void draw(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean pointer) {
        ReviewHud.mouseX = mouseX;
        ReviewHud.mouseY = mouseY;
        ReviewHud.pointer = pointer;
        zones.clear();
        panels.clear();
        list = null;
        Font font = Minecraft.getInstance().font;
        if (!ReviewMode.watching()) {
            hint(graphics, font, I18n.get("flashback.review.building", Flashback.toggleEditModeKeyBind.getTranslatedKeyMessage().getString()), 8);
            return;
        }
        ReviewNote before = ReviewMode.showBefore ? ReviewMode.before() : null;
        if (before != null) {
            int width = graphics.guiWidth(), height = graphics.guiHeight();
            graphics.fill(0, 0, width, height, 0xFF000000);
            ReviewPictures.draw(graphics, before.picture, 0, 0, width, height);
            hint(graphics, font, I18n.get("flashback.review.before", before.version) + "   ·   " + I18n.get("flashback.review.before.close"), 8);
            zone(0, 0, width, height, ReviewMode::toggleBefore);
            return;
        }
        if (ReviewMode.followsFilm()) frame(graphics);
        tools(graphics, font);
        if (ReviewMode.showList) notes(graphics, font);
        else if (pointer) button(graphics, font, graphics.guiWidth() - MARGIN, MARGIN, I18n.get("flashback.review.list.show"), true, false, () -> ReviewMode.showList = true);
        timeline(graphics, font);
        if (!(Minecraft.getInstance().gui.screen() instanceof ReviewTextScreen)) card(graphics, font);
    }

    // ---- Small things ----

    static void panel(GuiGraphicsExtractor graphics, int x, int y, int width, int height) {
        graphics.fill(x, y, x + width, y + height, PANEL);
        graphics.outline(x, y, width, height, LINE);
        panels.add(new Zone(x, y, width, height, () -> {}));
    }

    static void zone(int x, int y, int width, int height, Runnable run) {
        zones.add(new Zone(x, y, width, height, run));
    }

    static boolean click(double x, double y) {
        // The last one is on top
        for (int i = zones.size() - 1; i >= 0; i--) {
            if (zones.get(i).has(x, y)) {
                zones.get(i).run.run();
                return true;
            }
        }
        return false;
    }

    private static boolean over(int x, int y, int width, int height) {
        return pointer && mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
    }

    /** {@code x}: the right edge when {@code fromRight}. Returns the width. */
    private static int button(GuiGraphicsExtractor graphics, Font font, int x, int y, String label, boolean fromRight, boolean main, Runnable run) {
        int width = font.width(label) + 12;
        int left = fromRight ? x - width : x;
        boolean lit = over(left, y, width, 16);
        graphics.fill(left, y, left + width, y + 16, main ? lit ? 0xFFFFC463 : ACCENT : lit ? 0xF0383C48 : 0xE0232630);
        if (!main) graphics.outline(left, y, width, 16, lit ? ACCENT : LINE);
        graphics.text(font, label, left + 6, y + 4, main ? ACCENT_DARK : TEXT, false);
        zone(left, y, width, 16, run);
        return width;
    }

    private static void hint(GuiGraphicsExtractor graphics, Font font, String text, int y) {
        int width = font.width(text) + 16;
        int x = (graphics.guiWidth() - width) / 2;
        graphics.fill(x, y, x + width, y + 17, PANEL);
        graphics.text(font, text, x + 8, y + 5, TEXT, false);
    }

    private static String fit(Font font, String text, int width) {
        if (font.width(text) <= width) return text;
        return font.plainSubstrByWidth(text, Math.max(0, width - font.width("…"))).stripTrailing() + "…";
    }

    /** "Shot 7 · 7.3 s · Alex". */
    static String detail(ReviewNote note) {
        String detail = I18n.get("flashback.review.shot", ReviewMode.shots.at(note.tick) + 1) + " · " + ReviewMode.time(note.tick);
        return note.about.isEmpty() ? detail : detail + " · " + String.join(", ", note.about.subList(0, Math.min(2, note.about.size())));
    }

    /** What the video shows of the screen: it is tall, the window is wide. */
    private static void frame(GuiGraphicsExtractor graphics) {
        var editor = com.moulberry.flashback.state.EditorStateManager.getCurrent();
        if (editor == null || editor.replayVisuals.changeAspectRatio == null
                || editor.replayVisuals.sizing != com.moulberry.flashback.combo_options.Sizing.CHANGE_ASPECT_RATIO) return;
        int width = graphics.guiWidth(), height = graphics.guiHeight();
        int inside = Math.round(height * editor.replayVisuals.changeAspectRatio.aspectRatio());
        if (inside >= width) return;
        int left = (width - inside) / 2;
        graphics.fill(0, 0, left, height, 0x58000000);
        graphics.fill(left + inside, 0, width, height, 0x58000000);
        graphics.fill(left - 1, 0, left, height, 0x90FFFFFF);
        graphics.fill(left + inside, 0, left + inside + 1, height, 0x90FFFFFF);
    }

    // ---- Tools ----

    private static void tools(GuiGraphicsExtractor graphics, Font font) {
        Tool[] tools = Tool.values();
        String title = ReviewMode.videoAndVersion();
        List<String[]> keys = ReviewMode.showHelp ? List.of(
            new String[]{"flashback.review.key.wheel", "flashback.review.help.scrub"},
            new String[]{"flashback.review.key.right", "flashback.review.help.play"},
            new String[]{"← →", "flashback.review.help.shot"},
            new String[]{"Enter", "flashback.review.help.write"},
            new String[]{"Z", "flashback.review.help.undo"},
            new String[]{"F", "flashback.review.help.next"},
            new String[]{"C", ReviewMode.followsFilm() ? "flashback.review.help.free" : "flashback.review.help.film"},
            new String[]{"Tab", "flashback.review.help.pointer"},
            new String[]{Flashback.toggleEditModeKeyBind.getTranslatedKeyMessage().getString(), "flashback.review.help.build"},
            new String[]{"E", "flashback.review.help.editor"},
            new String[]{"H", "flashback.review.help.hide"}
        ) : List.of(new String[][]{{"H", "flashback.review.help.show"}});
        int keyWidth = 0, width = font.width(title) + 16;
        for (String[] key : keys) keyWidth = Math.max(keyWidth, font.width(keyName(key[0])));
        for (String[] key : keys) width = Math.max(width, keyWidth + font.width(I18n.get(key[1])) + 24);
        for (Tool tool : tools) width = Math.max(width, font.width(toolName(tool)) + 40);
        int colours = 0;
        for (Kind kind : Kind.values()) colours += font.width(I18n.get(kind.key())) + 14;
        width = Math.max(width, colours + font.width("Q") + 20);

        int height = 20 + tools.length * 13 + 22 + keys.size() * 11 + 6;
        int x = MARGIN, y = MARGIN;
        panel(graphics, x, y, width, height);
        graphics.text(font, Component.literal(fit(font, title, width - 16)).withStyle(ChatFormatting.BOLD), x + 8, y + 7, TEXT, false);
        y += 20;
        for (Tool tool : tools) {
            boolean chosen = tool == ReviewMode.tool;
            if (chosen) graphics.fill(x + 1, y, x + width - 1, y + 13, 0x38FFFFFF);
            else if (over(x, y, width, 13)) graphics.fill(x + 1, y, x + width - 1, y + 13, 0x18FFFFFF);
            if (chosen) graphics.fill(x + 1, y, x + 4, y + 13, tool == Tool.ERASER ? TEXT : ReviewMode.colour.colour);
            graphics.text(font, String.valueOf(tool.ordinal() + 1), x + 9, y + 3, chosen ? ACCENT : MUTED, false);
            graphics.text(font, toolName(tool), x + 21, y + 3, chosen ? TEXT : MUTED, false);
            zone(x, y, width, 13, () -> ReviewMode.choose(tool));
            y += 13;
        }
        y += 5;
        graphics.text(font, "Q", x + 9, y + 1, FAINT, false);
        int at = x + 21;
        for (Kind kind : Kind.values()) {
            String name = I18n.get(kind.key());
            boolean chosen = kind == ReviewMode.colour;
            graphics.fill(at, y + 1, at + 7, y + 8, chosen ? kind.colour : kind.colour & 0xFFFFFF | 0x70000000);
            graphics.text(font, name, at + 10, y + 1, chosen ? TEXT : MUTED, false);
            int w = font.width(name) + 10;
            if (chosen) graphics.fill(at, y + 10, at + w, y + 11, kind.colour);
            zone(at, y - 1, w, 12, () -> ReviewMode.colour = kind);
            at += w + 6;
        }
        y += 17;
        graphics.fill(x + 6, y - 2, x + width - 6, y - 1, LINE);
        for (String[] key : keys) {
            graphics.text(font, keyName(key[0]), x + 9, y + 2, ACCENT, false);
            graphics.text(font, I18n.get(key[1]), x + 15 + keyWidth, y + 2, MUTED, false);
            y += 11;
        }
        if (pointer) {
            int below = MARGIN + height + 6;
            String leave = I18n.get("flashback.review.leave.editor");
            button(graphics, font, x, below, leave, false, false, ReviewMode::stop);
            if (ReviewMode.version != 0) {
                // Next to it, below is the picture of how it was
                button(graphics, font, x + font.width(leave) + 18, below, I18n.get("flashback.review.leave.tiktok", ReviewMode.videoName), false, false, ReviewHud::leaveReplay);
            }
        }
    }

    private static void leaveReplay() {
        ReviewMode.stop();
        com.moulberry.flashback.editor.ui.windows.MainMenuBar.exitToProjects();
    }

    private static String keyName(String key) {
        return key.startsWith("flashback.") ? I18n.get(key) : key;
    }

    private static String toolName(Tool tool) {
        String name = I18n.get(tool.key());
        return ReviewMode.wideBrush && (tool == Tool.BRUSH || tool == Tool.ERASER) ? name + " 3x3" : name;
    }

    // ---- Timeline ----

    private static int xOf(int tick) {
        return timelineX + Math.round(timelineWidth * (Math.min(tick, ReviewMode.shots.end) / (float) ReviewMode.shots.end));
    }

    static boolean onTimeline(double x, double y) {
        return x >= timelineX - 4 && x < timelineX + timelineWidth + 4 && y >= timelineY - 4 && y < timelineY + BAR + 6;
    }

    static int tickAt(double x) {
        return Math.clamp(Math.round((float) (x - timelineX) / timelineWidth * ReviewMode.shots.end), 0, ReviewMode.lastTick());
    }

    static boolean onPanel(double x, double y) {
        for (Zone panel : panels) if (panel.has(x, y)) return true;
        return false;
    }

    private static void timeline(GuiGraphicsExtractor graphics, Font font) {
        int width = graphics.guiWidth(), height = graphics.guiHeight();
        panel(graphics, MARGIN, height - BOTTOM, width - MARGIN * 2, BOTTOM - 6);
        timelineX = MARGIN + 8;
        timelineWidth = width - MARGIN * 2 - 16;
        timelineY = height - 6 - BAR - 6;
        ReviewShots shots = ReviewMode.shots;
        int tick = ReviewMode.currentTick(), now = shots.at(tick);
        for (int i = 0; i < shots.count(); i++) {
            int from = xOf(shots.start(i)), to = Math.max(from + 1, xOf(shots.end(i)) - 1);
            boolean hovered = over(from, timelineY, to - from, BAR);
            graphics.fill(from, timelineY, to, timelineY + BAR, i == now ? 0xFF5A6072 : hovered ? 0xFF434858 : 0xFF2C303B);
            String number = String.valueOf(i + 1);
            if (font.width(number) + 2 < to - from) {
                graphics.text(font, number, from + (to - from - font.width(number)) / 2 + 1, timelineY + 3, i == now ? TEXT : MUTED, false);
            }
        }
        int flagY = timelineY - 12;
        ReviewNote selected = ReviewMode.selected();
        for (ReviewNote note : ReviewMode.notes.shown()) {
            int x = xOf(note.tick);
            boolean chosen = note == selected;
            String number = String.valueOf(note.number);
            int w = font.width(number) + 4;
            int colour = note.status == Status.OK ? 0xFF4B505C : note.kind.colour;
            graphics.fill(x, flagY, x + 1, timelineY + BAR, colour);
            if (chosen) graphics.fill(x - 1, flagY - 2, x + w + 1, flagY + 11, 0xFFFFFFFF);
            graphics.fill(x, flagY - 1, x + w, flagY + 10, colour);
            graphics.text(font, number, x + 2, flagY + 1, note.status == Status.OK ? MUTED : 0xFF14161C, false);
            zone(x, flagY - 1, w, 11, () -> ReviewMode.goTo(note));
        }
        int head = xOf(tick);
        graphics.fill(head - 1, timelineY - 3, head + 2, timelineY + BAR + 3, 0xFF000000);
        graphics.fill(head, timelineY - 3, head + 1, timelineY + BAR + 3, 0xFFFFFFFF);

        // Above it on the right, away from most flags: where we are
        String state = (ReviewMode.isPlaying() ? "▶ " : "") + I18n.get("flashback.review.shot", now + 1) + "   " + ReviewMode.time(tick) + " / " + ReviewMode.time(ReviewMode.lastTick())
            + "   " + I18n.get(ReviewMode.followsFilm() ? "flashback.review.camera.film" : "flashback.review.camera.free");
        int w = font.width(state) + 12;
        graphics.fill(width - MARGIN - w, height - BOTTOM - 14, width - MARGIN, height - BOTTOM, PANEL);
        graphics.text(font, state, width - MARGIN - w + 6, height - BOTTOM - 10, TEXT, false);
    }

    // ---- List of notes ----

    private static void notes(GuiGraphicsExtractor graphics, Font font) {
        List<ReviewNote> notes = ReviewMode.notes.shown();
        int width = Math.clamp(graphics.guiWidth() / 4, 120, 190);
        int x = graphics.guiWidth() - MARGIN - width, y = MARGIN;
        int room = graphics.guiHeight() - BOTTOM - 24 - y;
        int content = notes.isEmpty() ? 44 : notes.size() * ROW;
        int height = Math.min(room, 22 + content + 4);
        panel(graphics, x, y, width, height);
        String title = I18n.get("flashback.review.list", ReviewMode.videoName);
        graphics.text(font, Component.literal(fit(font, title, width - 40)).withStyle(ChatFormatting.BOLD), x + 8, y + 7, TEXT, false);
        if (pointer) {
            String hide = "×";
            graphics.text(font, hide, x + width - 13, y + 7, over(x + width - 18, y, 18, 18) ? ACCENT : MUTED, false);
            zone(x + width - 18, y, 18, 18, () -> ReviewMode.showList = false);
        } else {
            long open = notes.stream().filter(note -> note.status != Status.OK).count();
            String count = String.valueOf(open);
            graphics.text(font, count, x + width - 8 - font.width(count), y + 7, open == 0 ? FAINT : ACCENT, false);
        }
        int top = y + 20;
        if (notes.isEmpty()) {
            int line = top + 2;
            for (FormattedCharSequence text : font.split(Component.translatable("flashback.review.list.empty"), width - 16)) {
                if (line + 10 > y + height) break;
                graphics.text(font, text, x + 8, line, MUTED, false);
                line += 10;
            }
            return;
        }
        int visible = height - 22;
        ReviewNote selected = ReviewMode.selected();
        int most = Math.max(0, content - visible);
        if (!pointer && selected != null) {
            // Without a pointer the list goes to what is selected by itself
            int at = notes.indexOf(selected) * ROW;
            if (at < listScroll) listScroll = at;
            else if (at + ROW > listScroll + visible) listScroll = at + ROW - visible;
        }
        listScroll = Math.clamp(listScroll, 0, most);
        list = new Zone(x, top, width, visible, () -> {});
        graphics.enableScissor(x + 1, top, x + width - 1, top + visible);
        for (int i = 0; i < notes.size(); i++) {
            ReviewNote note = notes.get(i);
            int rowY = top + i * ROW - (int) listScroll;
            if (rowY + ROW <= top || rowY >= top + visible) continue;
            boolean hovered = over(x, Math.max(top, rowY), width, ROW) && mouseY < top + visible;
            if (note == selected || hovered) graphics.fill(x + 1, rowY, x + width - 1, rowY + ROW - 1, note == selected ? 0x40FFFFFF : 0x20FFFFFF);
            boolean ok = note.status == Status.OK;
            graphics.fill(x + 1, rowY, x + 4, rowY + ROW - 1, ok ? 0xFF4B505C : note.kind.colour);
            String number = String.valueOf(note.number);
            graphics.text(font, number, x + 8, rowY + 3, ok ? FAINT : note.kind.colour, false);
            int textX = x + 12 + font.width(number);
            String text = note.latest().isBlank() ? I18n.get(note.kind.key()) : note.latest();
            List<FormattedCharSequence> lines = font.split(Component.literal(text), x + width - 6 - textX);
            for (int line = 0; line < Math.min(2, lines.size()); line++) {
                graphics.text(font, lines.get(line), textX, rowY + 3 + line * 9, ok ? FAINT : TEXT, false);
            }
            int state = switch (note.status) {
                case DONE -> ACCENT;
                case OK -> GOOD;
                case AGAIN -> 0xFFFF8A5C;
                default -> MUTED;
            };
            String status = I18n.get("flashback.review.status." + note.status.name().toLowerCase(java.util.Locale.ROOT));
            graphics.text(font, status, x + width - 6 - font.width(status), rowY + 23, state, false);
            graphics.text(font, fit(font, ReviewMode.time(note.tick), width - 30 - font.width(status)), textX, rowY + 23, MUTED, false);
            int from = Math.max(top, rowY), to = Math.min(top + visible, rowY + ROW);
            zone(x, from, width, to - from, () -> ReviewMode.goTo(note));
        }
        graphics.disableScissor();
        if (most > 0) {
            int handle = Math.max(10, visible * visible / content);
            int at = top + (int) ((visible - handle) * (listScroll / most));
            graphics.fill(x + width - 3, at, x + width - 1, at + handle, 0xFF62666F);
        }
    }

    static boolean scrollList(double x, double y, double amount) {
        if (list == null || !list.has(x, y)) return false;
        listScroll -= amount * ROW / 2.0;
        return true;
    }

    // ---- The note in hand ----

    private static void card(GuiGraphicsExtractor graphics, Font font) {
        ReviewNote note = ReviewMode.selected();
        if (note == null) return;
        boolean check = ReviewMode.toCheck(note);
        ReviewNote before = ReviewMode.before();
        int width = Math.min(check ? 330 : 300, graphics.guiWidth() - 16);
        String title = note.title().isBlank() ? I18n.get("flashback.review.untitled") : note.title();
        List<FormattedCharSequence> lines = new ArrayList<>(font.split(Component.literal(title), width - 20));
        int asked = Math.min(2, lines.size());
        List<FormattedCharSequence> more = new ArrayList<>();
        if (!note.replies.isEmpty()) more.addAll(font.split(Component.literal(I18n.get("flashback.review.again.said", note.replies.getLast().text)), width - 20));
        if (note.answer != null) more.addAll(font.split(Component.literal(I18n.get("flashback.review.answer", note.answer)), width - 20));
        int answered = Math.min(4, more.size());

        int height = 19 + (asked + answered) * 10 + (pointer ? 24 : 15);
        int x = (graphics.guiWidth() - width) / 2, y = graphics.guiHeight() - BOTTOM - 20 - height;
        panel(graphics, x, y, width, height);
        graphics.fill(x, y, x + 3, y + height, note.kind.colour);
        Component heading = Component.literal(I18n.get("flashback.review.note", note.number)).withStyle(ChatFormatting.BOLD);
        graphics.text(font, heading, x + 10, y + 6, note.kind.colour, false);
        graphics.text(font, fit(font, detail(note), width - 24 - font.width(heading)), x + 16 + font.width(heading), y + 6, MUTED, false);
        int line = y + 18;
        for (int i = 0; i < asked; i++, line += 10) graphics.text(font, lines.get(i), x + 10, line, TEXT, false);
        for (int i = 0; i < answered; i++, line += 10) graphics.text(font, more.get(i), x + 10, line, ACCENT, false);
        line += 2;

        if (pointer) {
            int at = x + 8;
            if (check) {
                at += button(graphics, font, at, line, I18n.get("flashback.review.good"), false, true, () -> ReviewMode.good(note)) + 4;
                at += button(graphics, font, at, line, I18n.get("flashback.review.not_yet"), false, false, () -> ReviewMode.notYet(note)) + 4;
            } else {
                at += button(graphics, font, at, line, I18n.get("flashback.review.write"), false, false, () -> ReviewMode.write(note, false)) + 4;
            }
            if (before != null) button(graphics, font, at, line, I18n.get("flashback.review.show_before"), false, false, ReviewMode::toggleBefore);
            button(graphics, font, x + width - 8, line, I18n.get("flashback.review.remove"), true, false, () -> ReviewMode.remove(note));
        } else {
            String keys = check ? I18n.get("flashback.review.keys.check") + (before != null ? "   " + I18n.get("flashback.review.keys.before") : "")
                : I18n.get(ReviewMode.current() == note ? "flashback.review.keys.drawing" : "flashback.review.keys.note");
            graphics.text(font, fit(font, keys, width - 20), x + 10, line + 1, check ? TEXT : MUTED, false);
        }

        // Next to the world as it is now, what it was like before
        if (before != null) {
            int pictureHeight = Math.min(120, graphics.guiHeight() / 4);
            int pictureWidth = pictureHeight * graphics.guiWidth() / graphics.guiHeight();
            int px = MARGIN, py = graphics.guiHeight() - BOTTOM - 8 - pictureHeight;
            if (px + pictureWidth + 4 > x) {
                px = x;
                py = y - pictureHeight - 18;
                if (py < 0) return;
            }
            graphics.fill(px - 1, py - 13, px + pictureWidth + 1, py + pictureHeight + 1, 0xF0000000);
            graphics.outline(px - 1, py - 13, pictureWidth + 2, pictureHeight + 14, over(px, py, pictureWidth, pictureHeight) ? ACCENT : LINE);
            graphics.text(font, I18n.get("flashback.review.before", before.version), px + 4, py - 10, TEXT, false);
            ReviewPictures.draw(graphics, before.picture, px, py, pictureWidth, pictureHeight);
            zone(px, py, pictureWidth, pictureHeight, ReviewMode::toggleBefore);
        }
    }
}
