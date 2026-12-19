package com.moulberry.flashback.editor.ui;

import imgui.moulberry90.ImGui;
import imgui.moulberry90.flag.ImGuiCol;

/** Small widgets shared by the overdub windows and the settings of an overdub clip, on top of plain ImGui. */
public final class UiKit {

    private UiKit() {}

    public static float s(float value) {
        return value * ReplayUI.getUiScale();
    }

    /** @return true when clicked: the caller flips the value */
    public static boolean checkbox(String label, boolean value) {
        return ImGui.checkbox(label, value);
    }

    public static boolean slider(String label, float[] value, float min, float max, String format) {
        ImGui.setNextItemWidth(s(160));
        return ImGui.sliderFloat(label, value, min, max, format);
    }

    public static boolean sliderInt(String label, int[] value, int min, int max, String format) {
        ImGui.setNextItemWidth(s(160));
        return ImGui.sliderInt(label, value, min, max, format);
    }

    public static boolean primaryButton(String label) {
        ImGui.pushStyleColor(ImGuiCol.Button, 0xFF4040B8);
        ImGui.pushStyleColor(ImGuiCol.ButtonHovered, 0xFF5252D6);
        ImGui.pushStyleColor(ImGuiCol.ButtonActive, 0xFF343498);
        boolean clicked = ImGui.button(label);
        ImGui.popStyleColor(3);
        return clicked;
    }

    public static void section(String text) {
        ImGui.spacing();
        ImGuiHelper.separatorWithText(text);
    }

    public static void hint(String text) {
        ImGui.pushStyleColor(ImGuiCol.Text, 0xFF9A9A9A);
        ImGui.textWrapped(text);
        ImGui.popStyleColor();
    }

    /** {@code m:ss.t} of the timeline. */
    public static String formatTime(int ticks) {
        int tenths = Math.max(0, ticks) / 2;
        return String.format(java.util.Locale.ROOT, "%d:%02d.%d", tenths / 600, tenths / 10 % 60, tenths % 10);
    }

}
