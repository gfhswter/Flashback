package com.moulberry.flashback.editor.ui.windows;

import com.moulberry.flashback.editor.ui.UiKit;
import com.moulberry.flashback.overdub.OverdubSession;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.ImGuiViewport;
import imgui.moulberry90.flag.ImGuiCond;
import imgui.moulberry90.flag.ImGuiWindowFlags;
import net.minecraft.client.resources.language.I18n;

/**
 * Back in the editor after a take (roadmap 31): a small bar at the top says the take was saved and offers
 * "● Jeszcze raz", which records the same take again from the same tick with one click (after a lost fight, say).
 * It goes away by itself after a minute, with ×, or once something else is recorded.
 */
public final class OverdubAgainBanner {
    private static final long SHOWN_FOR = 60_000;

    private OverdubAgainBanner() {}

    public static void render() {
        if (!OverdubSession.canAgain() || OverdubSession.againDismissed()
            || System.currentTimeMillis() - OverdubSession.lastTakeSavedAt() > SHOWN_FOR) return;
        String name = OverdubSession.lastTakeName();
        ImGuiViewport viewport = ImGui.getMainViewport();
        ImGui.setNextWindowPos(viewport.getWorkPosX() + viewport.getWorkSizeX() / 2, viewport.getWorkPosY() + UiKit.s(36), ImGuiCond.Always, 0.5f, 0);
        ImGui.setNextWindowBgAlpha(0.95f);
        int flags = ImGuiWindowFlags.NoDecoration | ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoFocusOnAppearing
            | ImGuiWindowFlags.NoSavedSettings | ImGuiWindowFlags.NoDocking | ImGuiWindowFlags.NoMove;
        if (ImGui.begin("###OverdubAgain", flags)) {
            ImGui.alignTextToFramePadding();
            ImGui.textUnformatted(I18n.get("flashback.overdub.again.saved", name == null ? "" : name));
            ImGui.sameLine();
            if (UiKit.primaryButton("● " + I18n.get("flashback.overdub.again") + "##OverdubAgain")) {
                OverdubSession.again();
            }
            ImGui.setItemTooltip(I18n.get("flashback.overdub.again.tooltip"));
            ImGui.sameLine();
            if (ImGui.button("x##OverdubAgainClose")) {
                OverdubSession.dismissAgain();
            }
        }
        ImGui.end();
    }
}
