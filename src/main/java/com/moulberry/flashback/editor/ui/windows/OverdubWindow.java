package com.moulberry.flashback.editor.ui.windows;

import com.moulberry.flashback.editor.ui.UiKit;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.overdub.OverdubSession;
import com.moulberry.flashback.overdub.OverdubTake;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.flag.ImGuiCond;
import imgui.moulberry90.type.ImBoolean;
import imgui.moulberry90.type.ImString;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.UUID;

/** Start an overdub at the playhead and choose which of the saved takes are active. */
public final class OverdubWindow {
    private static final ImBoolean open = new ImBoolean(false);
    private static final ImString name = ImGuiHelper.createResizableImString("");
    private static GameType gameType = GameType.CREATIVE;
    private static UUID sourcePlayer;
    private static OverdubTake.Reference preparedRetake;
    private static UUID replayId;
    private static String error = "";
    // 0: the take runs until the player ends it
    private static final int[] lengthSeconds = {0};

    public static void open() { open.set(true); }

    public static void render() {
        if (!open.get()) return;
        ReplayServer replay = Flashback.getReplayServer();
        EditorState editor = EditorStateManager.getCurrent();
        if (replay == null || editor == null) return;
        if (!replay.getMetadata().replayIdentifier.equals(replayId)) {
            replayId = replay.getMetadata().replayIdentifier;
            sourcePlayer = null;
            preparedRetake = null;
            name.set("");
            error = "";
        }
        ImGui.setNextWindowSize(ReplayUI.scaleUi(490), ReplayUI.scaleUi(420), ImGuiCond.FirstUseEver);
        if (ImGui.begin(I18n.get("flashback.overdub") + "###Overdub", open)) {
            ImGui.textWrapped(I18n.get("flashback.overdub.description"));
            ImGui.separator();
            ImGui.text(I18n.get("flashback.overdub.tick", replay.getReplayTick()));
            ImGui.inputText(I18n.get("flashback.overdub.take_name"), name);

            var players = new ArrayList<Player>();
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null) {
                for (Player player : minecraft.level.players()) {
                    if (player != minecraft.player && player.getId() >= 0) players.add(player);
                }
            }
            players.sort(Comparator.comparing(player -> player.getGameProfile().name()));
            String selected = I18n.get("flashback.overdub.new_actor");
            for (Player player : players) if (player.getUUID().equals(sourcePlayer)) selected = player.getGameProfile().name();
            if (ImGui.beginCombo(I18n.get("flashback.overdub.actor"), selected)) {
                if (ImGui.selectable(I18n.get("flashback.overdub.new_actor"), sourcePlayer == null)) sourcePlayer = null;
                for (Player player : players) {
                    if (ImGui.selectable(player.getGameProfile().name() + "##" + player.getUUID(), player.getUUID().equals(sourcePlayer))) sourcePlayer = player.getUUID();
                }
                ImGui.endCombo();
            }
            ImGui.text(I18n.get("flashback.export_world.game_mode"));
            for (GameType type : new GameType[]{GameType.CREATIVE, GameType.SURVIVAL, GameType.ADVENTURE}) {
                ImGui.sameLine();
                if (ImGui.radioButton(type.getShortDisplayName().getString(), gameType == type)) gameType = type;
            }
            com.moulberry.flashback.overdub.OverdubClips.renderRecordingOptions();
            UiKit.sliderInt(I18n.get("flashback.overdub.clip.length_limit"), lengthSeconds, 0, 120,
                lengthSeconds[0] == 0 ? I18n.get("flashback.overdub.clip.length_free") : "%d s");
            ImGui.textWrapped(I18n.get("flashback.overdub.finish_hint", Flashback.retakeOverdubKeyBind.getTranslatedKeyMessage().getString()));
            if (OverdubSession.isBusy()) ImGui.beginDisabled();
            if (ImGui.button(I18n.get("flashback.overdub.start"))) {
                String takeName = ImGuiHelper.getString(name);
                UUID target = sourcePlayer;
                UUID slot = preparedRetake != null && preparedRetake.startTick == replay.getReplayTick()
                    && java.util.Objects.equals(preparedRetake.replacedPlayer, target) ? preparedRetake.slot : null;
                GameType mode = gameType;
                Minecraft.getInstance().schedule(() -> {
                    try {
                        OverdubSession.start(takeName, mode, target, slot, lengthSeconds[0] * 20);
                        preparedRetake = null;
                        error = "";
                    } catch (Exception e) {
                        error = e.getMessage() == null ? e.toString() : e.getMessage();
                    }
                });
            }
            if (OverdubSession.isBusy()) ImGui.endDisabled();
            if (!error.isEmpty()) ImGui.textWrapped(error);
            if (OverdubSession.isBusy()) ImGui.text(OverdubSession.stage().name());

            ImGui.separator();
            ImGui.text(I18n.get("flashback.overdub.takes"));
            if (editor.overdubTakes.isEmpty()) ImGui.textDisabled(I18n.get("flashback.overdub.no_takes"));
            for (OverdubTake.Reference take : editor.overdubTakes) {
                ImGui.pushID(take.id.toString());
                String takeName = take.name == null || take.name.isBlank() ? take.id.toString().substring(0, 8) : take.name;
                if (take.onTimeline) {
                    // Its clip on the timeline decides where and whether it plays
                    ImGui.textUnformatted(takeName);
                    ImGui.sameLine();
                    ImGui.textDisabled(I18n.get(take.enabled ? "flashback.overdub.on_timeline" : "flashback.overdub.on_timeline_off"));
                } else if (UiKit.checkbox(takeName, take.enabled)) {
                    long stamp = editor.acquireWrite();
                    try {
                        boolean enable = !take.enabled;
                        // Parts of a scene start together on purpose, they aren't retakes of each other
                        if (enable && take.sceneId == null) {
                            for (OverdubTake.Reference other : editor.overdubTakes) {
                                if (other != take && other.isPreviousAttempt(take.slot, take.startTick, take.replacedPlayer)) other.enabled = false;
                            }
                        }
                        take.enabled = enable;
                        editor.markDirty();
                        replay.forceApplyKeyframes.set(true);
                    } finally {
                        editor.release(stamp);
                    }
                }
                ImGui.sameLine();
                ImGui.textDisabled(I18n.get("flashback.overdub.take_range", take.startTick, take.durationTicks));
                if (ImGui.smallButton(I18n.get("flashback.overdub.go_to_start"))) {
                    replay.replayPaused = true;
                    replay.goToReplayTick(take.startTick);
                }
                ImGui.sameLine();
                if (ImGui.smallButton(I18n.get("flashback.overdub.retake"))) {
                    replay.replayPaused = true;
                    replay.goToReplayTick(take.startTick);
                    sourcePlayer = take.replacedPlayer;
                    preparedRetake = take;
                    name.set(com.moulberry.flashback.overdub.OverdubClips.nextAttemptName(editor, take.slot, takeName));
                }
                ImGui.popID();
            }
        }
        ImGui.end();
    }
}
