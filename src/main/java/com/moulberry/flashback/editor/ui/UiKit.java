package com.moulberry.flashback.editor.ui;

import imgui.moulberry90.ImGui;
import imgui.moulberry90.type.ImInt;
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

    /** A length in seconds up to hours: a slider that is fine at the short end, then minutes and seconds to type. */
    public static boolean length(String label, int[] seconds, int min, int max, @org.jetbrains.annotations.Nullable String zero) {
        int before = seconds[0];
        String shown = before == 0 && zero != null ? zero : String.format(java.util.Locale.ROOT, "%d:%02d", before / 60, before % 60);
        ImGui.pushID(label);
        ImGui.setNextItemWidth(s(160));
        ImGui.sliderInt("##Slider", seconds, min, max, shown, imgui.moulberry90.flag.ImGuiSliderFlags.Logarithmic);
        ImInt part = new ImInt(seconds[0] / 60);
        ImGui.sameLine();
        ImGui.setNextItemWidth(s(34));
        if (ImGui.inputInt("min##Minutes", part, 0, 0)) seconds[0] = Math.clamp(part.get(), 0, max / 60) * 60 + seconds[0] % 60;
        part.set(seconds[0] % 60);
        ImGui.sameLine();
        ImGui.setNextItemWidth(s(34));
        if (ImGui.inputInt("s##Seconds", part, 0, 0)) seconds[0] = seconds[0] / 60 * 60 + Math.clamp(part.get(), 0, 59);
        ImGui.sameLine();
        ImGui.text(label);
        ImGui.popID();
        seconds[0] = Math.clamp(seconds[0], min, max);
        return seconds[0] != before;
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
