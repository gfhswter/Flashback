package com.moulberry.flashback.worldbuild;

import com.moulberry.flashback.keyframe.impl.BuildKeyframe;
import com.moulberry.flashback.keyframe.types.BuildKeyframeType;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorSceneHistoryAction;
import com.moulberry.flashback.state.EditorSceneHistoryEntry;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.KeyframeTrack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The build clips of the timeline: which one an edit goes into, and its undo step. */
public final class BuildTimeline {
    private BuildTimeline() {}

    /** While the replay plays, edits made one after another stay in one clip. */
    private static final long SESSION_NANOS = 30_000_000_000L;

    /** The clip chosen in the Inspector to build in, wherever in it the replay stands. */
    public static volatile @Nullable UUID target;
    private static @Nullable UUID session;
    private static long sessionEdited;

    private record Place(int track, int tick, BuildKeyframe clip) {}

    /** Server thread. All of {@code changes} are one undo step. */
    static void add(ReplayServer server, int tick, List<BuildBlocks.Change> changes) {
        EditorState editor = server.getEditorState();
        long stamp = editor.acquireWrite();
        try {
            EditorScene scene = editor.getCurrentScene(stamp);
            Place place = find(scene, tick, !server.replayPaused);
            List<BuildBlocks.Change> after = new ArrayList<>(changes.size()), before = new ArrayList<>();
            for (BuildBlocks.Change change : changes) {
                // Back to how it was recorded: the clip forgets the block, unless another clip has one there
                boolean forget = change.asRecorded() && !builtByOthers(scene, tick, place, change);
                boolean held = place != null && place.clip().blocks.state(change.dimension(), change.pos()) != null;
                if (forget && !held) continue;
                after.add(forget ? new BuildBlocks.Change(change.dimension(), change.pos(), null, null, false) : change);
                if (place != null) {
                    before.add(new BuildBlocks.Change(change.dimension(), change.pos(), place.clip().blocks.state(change.dimension(), change.pos()),
                        place.clip().blocks.data(change.dimension(), change.pos()), false));
                }
            }
            if (after.isEmpty()) return;
            String step = I18n.get("flashback.build.undo_name", after.size());
            UUID id;
            if (place != null) {
                id = place.clip().id;
                scene.push(new EditorSceneHistoryEntry(
                    List.of(new EditorSceneHistoryAction.EditBuild(place.track(), place.tick(), BuildDelta.of(before))),
                    List.of(new EditorSceneHistoryAction.EditBuild(place.track(), place.tick(), BuildDelta.of(after))), step));
            } else {
                BuildKeyframe clip = new BuildKeyframe();
                clip.name = I18n.get("flashback.build.clip_name", count(scene) + 1);
                clip.blocks = BuildBlocks.EMPTY.with(after);
                id = clip.id;
                int track = freeTrack(scene, tick);
                List<EditorSceneHistoryAction> undo, redo;
                var set = new EditorSceneHistoryAction.SetKeyframe(BuildKeyframeType.INSTANCE, track, tick, clip);
                if (track < scene.keyframeTracks.size()) {
                    undo = List.of(new EditorSceneHistoryAction.RemoveKeyframe(BuildKeyframeType.INSTANCE, track, tick));
                    redo = List.of(set);
                } else {
                    undo = List.of(new EditorSceneHistoryAction.RemoveTrack(BuildKeyframeType.INSTANCE, track));
                    redo = List.of(new EditorSceneHistoryAction.AddTrack(BuildKeyframeType.INSTANCE, track), set);
                }
                scene.push(new EditorSceneHistoryEntry(undo, redo, step));
            }
            session = id;
            sessionEdited = System.nanoTime();
            editor.markDirty();
        } finally {
            editor.release(stamp);
        }
    }

    private static @Nullable Place find(EditorScene scene, int tick, boolean playing) {
        Place here = null, current = null;
        boolean joining = playing && session != null && System.nanoTime() - sessionEdited < SESSION_NANOS;
        for (int i = 0; i < scene.keyframeTracks.size(); i++) {
            KeyframeTrack track = scene.keyframeTracks.get(i);
            if (!track.enabled || track.keyframeType != BuildKeyframeType.INSTANCE) continue;
            for (var entry : track.keyframesByTick.headMap(tick, true).entrySet()) {
                if (!(entry.getValue() instanceof BuildKeyframe clip) || !clip.covers(entry.getKey(), tick)) continue;
                Place place = new Place(i, entry.getKey(), clip);
                if (clip.id.equals(target)) return place;
                if (joining && clip.id.equals(session)) current = place;
                if (entry.getKey() == tick) here = place;
            }
        }
        return current != null ? current : here;
    }

    private static boolean builtByOthers(EditorScene scene, int tick, @Nullable Place place, BuildBlocks.Change change) {
        for (KeyframeTrack track : scene.keyframeTracks) {
            if (!track.enabled || track.keyframeType != BuildKeyframeType.INSTANCE) continue;
            for (var entry : track.keyframesByTick.headMap(tick, true).entrySet()) {
                if (entry.getValue() instanceof BuildKeyframe clip && (place == null || clip != place.clip()) && clip.covers(entry.getKey(), tick)
                    && clip.blocks.state(change.dimension(), change.pos()) != null) return true;
            }
        }
        return false;
    }

    private static int freeTrack(EditorScene scene, int tick) {
        for (int i = 0; i < scene.keyframeTracks.size(); i++) {
            KeyframeTrack track = scene.keyframeTracks.get(i);
            if (track.enabled && track.keyframeType == BuildKeyframeType.INSTANCE && !track.keyframesByTick.containsKey(tick)) return i;
        }
        return scene.keyframeTracks.size();
    }

    private static int count(EditorScene scene) {
        int count = 0;
        for (KeyframeTrack track : scene.keyframeTracks) if (track.keyframeType == BuildKeyframeType.INSTANCE) count += track.keyframesByTick.size();
        return count;
    }

    private static boolean undoDown, redoDown;

    /** Every client tick. The editor has its own undo keys, but it is hidden while somebody builds in creative. */
    public static void tickKeys() {
        Minecraft minecraft = Minecraft.getInstance();
        var window = minecraft.getWindow();
        boolean control = com.mojang.blaze3d.platform.InputConstants.isKeyDown(window, org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_CONTROL)
            || com.mojang.blaze3d.platform.InputConstants.isKeyDown(window, org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT_CONTROL);
        boolean shift = com.mojang.blaze3d.platform.InputConstants.isKeyDown(window, org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_SHIFT)
            || com.mojang.blaze3d.platform.InputConstants.isKeyDown(window, org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT_SHIFT);
        boolean keyZ = com.mojang.blaze3d.platform.InputConstants.isKeyDown(window, org.lwjgl.glfw.GLFW.GLFW_KEY_Z);
        // Ctrl+Shift+Z is redo, like Ctrl+Y
        boolean undo = control && keyZ && !shift;
        boolean redo = control && (com.mojang.blaze3d.platform.InputConstants.isKeyDown(window, org.lwjgl.glfw.GLFW.GLFW_KEY_Y) || (keyZ && shift));
        boolean building = com.moulberry.flashback.Flashback.isInReplay() && com.moulberry.flashback.Flashback.EXPORT_JOB == null && minecraft.gui.screen() == null
            && minecraft.player != null && !minecraft.player.isSpectator() && !com.moulberry.flashback.editor.ui.ReplayUI.isActive();
        if (building && undo && !undoDown) step(false);
        if (building && redo && !redoDown) step(true);
        undoDown = undo;
        redoDown = redo;
    }

    /** One step back or forward in the history of the timeline. */
    public static void step(boolean redo) {
        EditorState editor = com.moulberry.flashback.state.EditorStateManager.getCurrent();
        if (editor == null) return;
        java.util.function.Consumer<String> told = text -> Minecraft.getInstance().player.sendOverlayMessage(net.minecraft.network.chat.Component.literal(text));
        long stamp = editor.acquireWrite();
        try {
            if (redo) editor.getCurrentScene(stamp).redo(told);
            else editor.getCurrentScene(stamp).undo(told);
            editor.markDirty();
        } finally {
            editor.release(stamp);
        }
    }

    /** Client thread, outside any editor lock. The clip at this tick ends after {@code ticks}. */
    public static void resize(EditorState editor, int trackIndex, int tick, int ticks) {
        long stamp = editor.acquireWrite();
        try {
            EditorScene scene = editor.getCurrentScene(stamp);
            if (trackIndex < 0 || trackIndex >= scene.keyframeTracks.size()) return;
            if (!(scene.keyframeTracks.get(trackIndex).keyframesByTick.get(tick) instanceof BuildKeyframe clip)) return;
            BuildKeyframe resized = (BuildKeyframe) clip.copy();
            resized.durationTicks = Math.max(1, ticks);
            if (resized.durationTicks == clip.durationTicks) return;
            scene.push(new EditorSceneHistoryEntry(List.of(new EditorSceneHistoryAction.SetKeyframe(BuildKeyframeType.INSTANCE, trackIndex, tick, clip.copy())),
                List.of(new EditorSceneHistoryAction.SetKeyframe(BuildKeyframeType.INSTANCE, trackIndex, tick, resized)), I18n.get("flashback.build.undo_length")));
            editor.markDirty();
        } finally {
            editor.release(stamp);
        }
    }

    /** Flies to where the whole box is in view. */
    public static void lookAt(int[] box) {
        var connection = Minecraft.getInstance().getConnection();
        if (connection == null) return;
        double x = (box[0] + box[3] + 1) / 2.0, y = (box[1] + box[4] + 1) / 2.0, z = (box[2] + box[5] + 1) / 2.0;
        double away = Math.max(6, Math.max(box[3] - box[0], Math.max(box[4] - box[1], box[5] - box[2])) * 1.3 + 3);
        connection.sendCommand(String.format(java.util.Locale.ROOT, "teleport @s %.3f %.3f %.3f facing %.3f %.3f %.3f", x - away * 0.7, y + away * 0.6, z - away * 0.7, x, y, z));
    }
}
