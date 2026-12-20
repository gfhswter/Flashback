package com.moulberry.flashback.editor.ui.windows;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.configuration.FlashbackConfigV1;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.editor.ui.UiKit;
import com.moulberry.flashback.overdub.OverdubSession;
import com.moulberry.flashback.scene.LiveScene;
import imgui.moulberry90.ImGui;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.world.level.GameType;

/** The menu that starts a live scene from where the replay is now. */
public final class LiveSceneMenu {
    private static final GameType[] MODES = {GameType.SURVIVAL, GameType.ADVENTURE, GameType.CREATIVE};
    private static String error = "";

    private LiveSceneMenu() {}

    static void render() {
        if (!ImGui.beginMenu(I18n.get("flashback.scene.menu") + "##LiveScene")) return;
        FlashbackConfigV1 config = Flashback.getConfig();
        ImGui.pushTextWrapPos(ImGui.getCursorPosX() + 380 * ImGui.getFontSize() / 16);
        ImGui.textWrapped(I18n.get("flashback.scene.menu.description"));
        ImGui.popTextWrapPos();
        ImGui.spacing();
        if (ImGui.checkbox(I18n.get("flashback.scene.menu.cast"), config.internal.sceneTakesCast)) {
            config.internal.sceneTakesCast = !config.internal.sceneTakesCast;
            config.delayedSaveToDefaultFolder();
        }
        ImGuiHelper.tooltip(I18n.get("flashback.scene.menu.cast.tooltip"));
        for (GameType mode : MODES) {
            if (mode != MODES[0]) ImGui.sameLine();
            if (ImGui.radioButton(mode.getLongDisplayName().getString() + "##" + mode.getSerializedName(), config.internal.sceneGameMode == mode)) {
                config.internal.sceneGameMode = mode;
                config.delayedSaveToDefaultFolder();
            }
        }
        ImGui.spacing();
        boolean busy = OverdubSession.isBusy() || Flashback.isExporting();
        if (busy) ImGui.beginDisabled();
        if (UiKit.primaryButton("\u25CF " + I18n.get("flashback.scene.menu.start") + "##StartScene")) {
            error = "";
            GameType mode = config.internal.sceneGameMode == null ? GameType.SURVIVAL : config.internal.sceneGameMode;
            Minecraft.getInstance().schedule(() -> {
                try {
                    LiveScene.start(new LiveScene.Options(null, mode, config.internal.sceneTakesCast, null, null));
                } catch (Exception e) {
                    Flashback.LOGGER.warn("Unable to start a live scene", e);
                    error = e.getMessage() == null ? e.toString() : e.getMessage();
                }
            });
        }
        if (busy) ImGui.endDisabled();
        if (!error.isEmpty()) ImGui.textWrapped(error);
        ImGui.endMenu();
    }
}
