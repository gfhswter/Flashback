package com.moulberry.flashback.editor.ui.windows;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.SelectedKeyframes;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.state.KeyframeTrack;
import com.moulberry.flashback.keyframe.impl.CameraKeyframe;
import com.moulberry.flashback.keyframe.impl.FOVKeyframe;
import com.moulberry.flashback.keyframe.types.FOVKeyframeType;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorSceneHistoryAction;
import com.moulberry.flashback.state.EditorSceneHistoryEntry;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.flag.ImGuiDir;
import imgui.moulberry90.flag.ImGuiInputTextFlags;
import imgui.moulberry90.type.ImInt;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Flashback 3.0: the Inspector. A column between the viewport and the Visuals panel that shows the settings of the
 * selected keyframe (picked on the timeline or by clicking a camera frame in the world): time, position, rotation
 * and FOV, so they can be tuned without opening popups.
 */
public class InspectorWindow {

    public static final String WINDOW_ID = "###FlashbackInspector";

    /** Set by ReplayUI when imgui.ini has never seen this window, so it gets docked into place once. */
    public static boolean needsDockSetup = false;

    private static EditorState state;
    private static long stamp;
    private static boolean stampIsWrite;

    /**
     * Splits the central node and docks the inspector as a column on its right, next to the Visuals panel.
     */
    public static void setupDock(int mainDock) {
        if (!needsDockSetup) {
            return;
        }
        needsDockSetup = false;

        var centralNode = imgui.moulberry90.internal.ImGui.dockBuilderGetCentralNode(mainDock);
        if (centralNode == null) {
            return;
        }

        ImInt rightId = new ImInt();
        ImInt leftId = new ImInt();
        imgui.moulberry90.internal.ImGui.dockBuilderSplitNode(centralNode.getID(), ImGuiDir.Right, 0.24f, rightId, leftId);
        imgui.moulberry90.internal.ImGui.dockBuilderDockWindow(WINDOW_ID, rightId.get());
        imgui.moulberry90.internal.ImGui.dockBuilderFinish(mainDock);
    }

    public static void render() {
        String title = I18n.get("flashback.inspector") + WINDOW_ID;
        if (ImGui.begin(title)) {
            ReplayServer replayServer = Flashback.getReplayServer();
            if (replayServer != null) {
                state = EditorStateManager.get(replayServer.getMetadata().replayIdentifier);
                stamp = state.acquireRead();
                stampIsWrite = false;
                try {
                    renderContents(replayServer, state.getCurrentScene(stamp));
                } finally {
                    state.release(stamp);
                    stamp = 0L;
                    stampIsWrite = false;
                    state = null;
                }
            }
        }
        ImGui.end();
    }

    private static void upgradeToWrite() {
        if (!stampIsWrite) {
            state.release(stamp);
            stamp = state.acquireWrite();
            stampIsWrite = true;
        }
    }

    private static void renderContents(ReplayServer replayServer, EditorScene scene) {
        List<SelectedKeyframes> selected = TimelineWindow.getSelectedKeyframesList();
        selected.removeIf(k -> !k.checkValid(scene));

        if (selected.isEmpty()) {
            ImGui.textWrapped(I18n.get("flashback.inspector.nothing_selected"));
            return;
        }

        SelectedKeyframes first = selected.getFirst();
        int tick = first.keyframeTicks().iterator().nextInt();
        KeyframeTrack track = scene.keyframeTracks.get(first.trackIndex());
        Keyframe keyframe = track.keyframesByTick.get(tick);
        if (keyframe == null) {
            return;
        }

        int count = 0;
        for (SelectedKeyframes selectedKeyframes : selected) {
            count += selectedKeyframes.keyframeTicks().size();
        }

        String icon = keyframe.keyframeType().icon();
        String name = track.customName != null ? track.customName : keyframe.keyframeType().name();
        ImGui.textUnformatted((icon != null ? icon + " " : "") + name);
        if (count > 1) {
            ImGui.textDisabled(I18n.get("flashback.inspector.n_selected", count));
        }
        ImGui.separator();

        ImGui.pushItemWidth(-Float.MIN_VALUE);

        // Time
        ImGui.textUnformatted(I18n.get("flashback.inspector.time"));
        if (count == 1) {
            ImInt tickInput = new ImInt(tick);
            if (ImGui.inputInt("##InspectorTick", tickInput, 1, 20, ImGuiInputTextFlags.EnterReturnsTrue)) {
                moveKeyframe(replayServer, scene, first, tick, Math.max(0, tickInput.get()));
            }
            ImGui.textDisabled(I18n.get("flashback.inspector.time_seconds", tick / 20f));
        } else {
            ImGui.textDisabled(I18n.get("flashback.inspector.time_multiple"));
        }
        if (ImGui.button(I18n.get("flashback.inspector.go_to") + "##InspectorGoTo")) {
            replayServer.goToReplayTick(tick);
            replayServer.forceApplyKeyframes.set(true);
        }

        ImGui.popItemWidth();
        ImGui.separator();

        // The keyframe's own settings (position + rotation for cameras, FOV for FOV keyframes, ...)
        ImGui.pushID("InspectorEdit");
        if (keyframe instanceof com.moulberry.flashback.keyframe.impl.OverdubKeyframe clip) clip.editTick = tick;
        keyframe.renderEditKeyframe(updateFunction -> applyEditToSelected(scene, keyframe, updateFunction));
        ImGui.popID();

        if (keyframe instanceof CameraKeyframe || keyframe instanceof com.moulberry.flashback.keyframe.impl.TrackEntityKeyframe) {
            ImGui.separator();
            renderCameraFov(replayServer, scene, tick);
        }
    }

    /**
     * Camera keyframes don't store FOV themselves: FOV lives on the FOV track. This slider edits (or creates) the
     * FOV keyframe at the same tick as each selected camera keyframe.
     */
    private static void renderCameraFov(ReplayServer replayServer, EditorScene scene, int tick) {
        int fovTrackIndex = findFovTrack(scene);
        Float existing = null;
        if (fovTrackIndex >= 0 && scene.keyframeTracks.get(fovTrackIndex).keyframesByTick.get(tick) instanceof FOVKeyframe fovKeyframe) {
            existing = fovKeyframe.fov;
        }

        float current;
        if (existing != null) {
            current = existing;
        } else if (state.replayVisuals.overrideFov) {
            current = state.replayVisuals.overrideFovAmount;
        } else {
            current = Minecraft.getInstance().options.fov().get();
        }

        float[] input = new float[]{current};
        if (ImGui.sliderFloat(I18n.get("flashback.fov") + "##InspectorCameraFov", input, 1.0f, 110.0f, "%.1f")) {
            setFovAtSelectedCameraTicks(scene, input[0]);
            replayServer.forceApplyKeyframes.set(true);
        }
        ImGui.textDisabled(I18n.get(existing != null ? "flashback.inspector.fov_keyframe" : "flashback.inspector.fov_none"));
    }

    private static int findFovTrack(EditorScene scene) {
        int disabled = -1;
        for (int i = 0; i < scene.keyframeTracks.size(); i++) {
            KeyframeTrack track = scene.keyframeTracks.get(i);
            if (track.keyframeType == FOVKeyframeType.INSTANCE) {
                if (track.enabled) {
                    return i;
                } else if (disabled < 0) {
                    disabled = i;
                }
            }
        }
        return disabled;
    }

    private static void setFovAtSelectedCameraTicks(EditorScene scene, float fov) {
        upgradeToWrite();

        IntSet ticks = new IntOpenHashSet();
        for (SelectedKeyframes selectedKeyframes : TimelineWindow.getSelectedKeyframesList()) {
            KeyframeTrack track = scene.keyframeTracks.get(selectedKeyframes.trackIndex());
            for (int tick : selectedKeyframes.keyframeTicks()) {
                Keyframe selectedKeyframe = track.keyframesByTick.get(tick);
                if (selectedKeyframe instanceof CameraKeyframe || selectedKeyframe instanceof com.moulberry.flashback.keyframe.impl.TrackEntityKeyframe) {
                    ticks.add(tick);
                }
            }
        }
        if (ticks.isEmpty()) {
            return;
        }

        int fovTrackIndex = findFovTrack(scene);
        if (fovTrackIndex < 0) {
            fovTrackIndex = scene.keyframeTracks.size();
            scene.push(new EditorSceneHistoryEntry(
                List.of(new EditorSceneHistoryAction.RemoveTrack(FOVKeyframeType.INSTANCE, fovTrackIndex)),
                List.of(new EditorSceneHistoryAction.AddTrack(FOVKeyframeType.INSTANCE, fovTrackIndex)),
                I18n.get("flashback.create_named_track", FOVKeyframeType.INSTANCE.name())));
        }
        KeyframeTrack fovTrack = scene.keyframeTracks.get(fovTrackIndex);
        fovTrack.enabled = true;

        List<EditorSceneHistoryAction> undo = new ArrayList<>();
        List<EditorSceneHistoryAction> redo = new ArrayList<>();
        for (int tick : ticks) {
            Keyframe old = fovTrack.keyframesByTick.get(tick);
            if (old != null) {
                undo.add(new EditorSceneHistoryAction.SetKeyframe(FOVKeyframeType.INSTANCE, fovTrackIndex, tick, old.copy()));
            } else {
                undo.add(new EditorSceneHistoryAction.RemoveKeyframe(FOVKeyframeType.INSTANCE, fovTrackIndex, tick));
            }
            redo.add(new EditorSceneHistoryAction.SetKeyframe(FOVKeyframeType.INSTANCE, fovTrackIndex, tick, new FOVKeyframe(fov)));
        }
        scene.push(new EditorSceneHistoryEntry(undo, redo, I18n.get("flashback.modified_n_keyframes", ticks.size())));
        state.markDirty();
    }

    private static void applyEditToSelected(EditorScene scene, Keyframe editingKeyframe, Consumer<Keyframe> updateFunction) {
        upgradeToWrite();

        List<EditorSceneHistoryAction> undo = new ArrayList<>();
        List<EditorSceneHistoryAction> redo = new ArrayList<>();
        int modified = 0;

        for (SelectedKeyframes selectedKeyframes : TimelineWindow.getSelectedKeyframesList()) {
            KeyframeTrack track = scene.keyframeTracks.get(selectedKeyframes.trackIndex());
            for (int tick : selectedKeyframes.keyframeTicks()) {
                Keyframe keyframe = track.keyframesByTick.get(tick);
                if (keyframe != null && keyframe.getClass() == editingKeyframe.getClass()) {
                    modified += 1;
                    undo.add(new EditorSceneHistoryAction.SetKeyframe(track.keyframeType, selectedKeyframes.trackIndex(), tick, keyframe.copy()));
                    updateFunction.accept(keyframe);
                    redo.add(new EditorSceneHistoryAction.SetKeyframe(track.keyframeType, selectedKeyframes.trackIndex(), tick, keyframe.copy()));
                }
            }
        }

        if (modified > 0) {
            scene.push(new EditorSceneHistoryEntry(undo, redo, I18n.get("flashback.modified_n_keyframes", modified)));
            state.markDirty();
            ReplayServer replayServer = Flashback.getReplayServer();
            if (replayServer != null) {
                replayServer.forceApplyKeyframes.set(true);
            }
        }
    }

    private static void moveKeyframe(ReplayServer replayServer, EditorScene scene, SelectedKeyframes selection, int fromTick, int toTick) {
        if (fromTick == toTick) {
            return;
        }
        upgradeToWrite();

        int trackIndex = selection.trackIndex();
        KeyframeTrack track = scene.keyframeTracks.get(trackIndex);
        Keyframe keyframe = track.keyframesByTick.get(fromTick);
        if (keyframe == null) {
            return;
        }
        if (track.keyframesByTick.containsKey(toTick)) {
            com.moulberry.flashback.editor.ui.ReplayUI.setInfoOverlayShort(I18n.get("flashback.inspector.tick_taken", toTick));
            return;
        }

        scene.push(new EditorSceneHistoryEntry(
            List.of(new EditorSceneHistoryAction.RemoveKeyframe(track.keyframeType, trackIndex, toTick),
                new EditorSceneHistoryAction.SetKeyframe(track.keyframeType, trackIndex, fromTick, keyframe.copy())),
            List.of(new EditorSceneHistoryAction.RemoveKeyframe(track.keyframeType, trackIndex, fromTick),
                new EditorSceneHistoryAction.SetKeyframe(track.keyframeType, trackIndex, toTick, keyframe.copy())),
            I18n.get("flashback.modified_n_keyframes", 1)));
        state.markDirty();

        selection.keyframeTicks().remove(fromTick);
        selection.keyframeTicks().add(toTick);
        replayServer.forceApplyKeyframes.set(true);
    }

}
