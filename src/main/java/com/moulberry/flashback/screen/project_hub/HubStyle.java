package com.moulberry.flashback.screen.project_hub;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.resources.language.I18n;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/** The colours and small drawing helpers of the project hub. */
final class HubStyle {
    static final int BACKGROUND_TOP = 0xFF0E0F14;
    static final int BACKGROUND_BOTTOM = 0xFF08090C;
    static final int BAR = 0xFF12141A;
    static final int LINE = 0xFF2A2D36;
    static final int CARD = 0xFF171920;
    static final int CARD_HOVER = 0xFF20232C;
    static final int CARD_SELECTED = 0xFF262219;
    static final int THUMB_EMPTY_TOP = 0xFF23262F;
    static final int THUMB_EMPTY_BOTTOM = 0xFF14161C;
    static final int TEXT = 0xFFF1EEE7;
    static final int MUTED = 0xFF979CA8;
    static final int FAINT = 0xFF5D616C;
    static final int ACCENT = 0xFFEDA93F;
    static final int ACCENT_HOVER = 0xFFFFC463;
    static final int ACCENT_DARK = 0xFF1B1408;
    static final int WARNING = 0xFFFFB45A;
    static final int ERROR = 0xFFFF6F61;
    static final int BADGE = 0xD80B0C10;
    static final int TAG = 0xFF8FC7FF;

    private static final int[] GROUP_COLOURS = {0xFF55AAFF, 0xFFFFAA33, 0xFF66DD66, 0xFFEE6688, 0xFFAA88FF, 0xFF33CCCC, 0xFFFFDD44, 0xFFFF7755};

    private HubStyle() {}

    /** Always the same for a name; grey for "no group". */
    static int groupColour(@Nullable String group) {
        return group == null ? FAINT : GROUP_COLOURS[Math.floorMod(group.toLowerCase(Locale.ROOT).hashCode(), GROUP_COLOURS.length)];
    }

    /** The frame and hint of a text field without its own border, 18 high. The field itself is drawn as a widget. */
    static void searchField(GuiGraphicsExtractor graphics, Font font, EditBox box, String hintKey, int x, int y, int width) {
        boolean filled = !box.getValue().isEmpty();
        graphics.fill(x, y, x + width, y + 18, 0xFF0B0C10);
        border(graphics, x, y, width, 18, filled && box.isFocused() ? ACCENT : box.isFocused() ? 0xFF4A4D57 : LINE);
        if (!filled) {
            graphics.text(font, fit(font, I18n.get(hintKey), width - 12), x + 6, y + 5, FAINT, false);
        }
    }

    /** The text cut to fit the width, with an ellipsis when something was removed. */
    static String fit(Font font, String text, int maxWidth) {
        if (maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        return font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width(ellipsis))).stripTrailing() + ellipsis;
    }

    static void border(GuiGraphicsExtractor graphics, int x, int y, int width, int height, int colour) {
        graphics.fill(x, y, x + width, y + 1, colour);
        graphics.fill(x, y + height - 1, x + width, y + height, colour);
        graphics.fill(x, y + 1, x + 1, y + height - 1, colour);
        graphics.fill(x + width - 1, y + 1, x + width, y + height - 1, colour);
    }

    /** A small label on a thumbnail, anchored to its right edge when {@code alignRight}. */
    static void badge(GuiGraphicsExtractor graphics, Font font, String text, int x, int y, boolean alignRight, int colour) {
        int width = font.width(text) + 6;
        int left = alignRight ? x - width : x;
        graphics.fill(left, y, left + width, y + font.lineHeight + 2, BADGE);
        graphics.text(font, text, left + 3, y + 1, colour, false);
    }

    /**
     * A small label that can be clicked. {@code state} 0: off, 1: on for some of what it applies to, 2: on.
     */
    static void chip(GuiGraphicsExtractor graphics, Font font, String text, int x, int y, int width, int height, int state, boolean hovered) {
        int textColour;
        if (state == 2) {
            graphics.fill(x, y, x + width, y + height, hovered ? ACCENT_HOVER : ACCENT);
            textColour = ACCENT_DARK;
        } else {
            graphics.fill(x, y, x + width, y + height, hovered ? CARD_HOVER : CARD);
            border(graphics, x, y, width, height, state == 1 ? ACCENT : hovered ? 0xFF565A65 : LINE);
            textColour = state == 1 ? ACCENT : hovered ? TEXT : MUTED;
        }
        graphics.text(font, fit(font, text, width - 6), x + 5, y + (height - font.lineHeight) / 2 + 1, textColour, false);
    }

    /** The holes of a film strip along a band, the one decoration of the screen. */
    static void filmStrip(GuiGraphicsExtractor graphics, int y, int width, int height) {
        graphics.fill(0, y, width, y + height, 0xFF050608);
        int holeWidth = 4;
        int holeHeight = Math.max(1, height - 3);
        for (int x = 3; x < width; x += 10) {
            graphics.fill(x, y + (height - holeHeight) / 2, x + holeWidth, y + (height - holeHeight) / 2 + holeHeight, 0xFF20222A);
        }
    }
}
