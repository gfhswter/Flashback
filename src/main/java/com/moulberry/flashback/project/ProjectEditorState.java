package com.moulberry.flashback.project;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.state.KeyframeTrack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Keeps the keyframes of a project on their recordings when those are moved around. */
public final class ProjectEditorState {

    public static final String BACKUP_FILE_NAME = "editor_state_before_change.json";

    private ProjectEditorState() {}

    private static Path stateFile(ReplayProject project, String suffix) {
        return Flashback.getDataDirectory().resolve("editor_states").resolve(project.uuid + suffix);
    }

    private static boolean exists(ReplayProject project) {
        return Files.exists(stateFile(project, ".json")) || Files.exists(stateFile(project, ".json.old"));
    }

    /** How many keyframes the change would remove, over all scenes. */
    public static int countRemoved(ReplayProject project, ProjectTimeline timeline) {
        EditorStateManager.reset();
        if (!exists(project)) {
            return 0;
        }
        EditorState state = EditorStateManager.get(project.uuid);
        long stamp = state.acquireRead();
        try {
            int removed = 0;
            for (EditorScene scene : state.getScenes(stamp)) {
                for (KeyframeTrack track : scene.keyframeTracks) {
                    for (int tick : track.keyframesByTick.keySet()) {
                        if (timeline.map(tick) == ProjectTimeline.REMOVED) {
                            removed++;
                        }
                    }
                }
            }
            return removed;
        } finally {
            state.release(stamp);
        }
    }

    /** Moves all keyframes and export ranges, after putting a copy of the old state in the project folder. */
    public static void rearrange(ReplayProject project, ProjectTimeline timeline) throws IOException {
        EditorStateManager.reset();
        if (!exists(project) || timeline.changesNothing()) {
            return;
        }

        Path saved = stateFile(project, ".json");
        if (Files.exists(saved)) {
            Files.createDirectories(project.folder());
            Files.copy(saved, project.folder().resolve(BACKUP_FILE_NAME), StandardCopyOption.REPLACE_EXISTING);
        }

        EditorState state = EditorStateManager.get(project.uuid);
        long stamp = state.acquireWrite();
        try {
            apply(state.getScenes(stamp), timeline);
            // Overdub takes on the timeline follow their clips; earlier attempts remember where they were recorded
            for (var take : state.overdubTakes) {
                int tick = timeline.map(take.startTick);
                if (tick != ProjectTimeline.REMOVED) {
                    take.startTick = tick;
                }
            }
        } finally {
            state.release(stamp);
        }
        state.zoomMin = 0.0;
        state.zoomMax = 1.0;
        state.markDirty();
        EditorStateManager.reset();
    }

    static void apply(List<EditorScene> scenes, ProjectTimeline timeline) {
        for (EditorScene scene : scenes) {
            for (KeyframeTrack track : scene.keyframeTracks) {
                TreeMap<Integer, Keyframe> moved = new TreeMap<>();
                for (Map.Entry<Integer, Keyframe> entry : track.keyframesByTick.entrySet()) {
                    int tick = timeline.map(entry.getKey());
                    if (tick != ProjectTimeline.REMOVED) {
                        moved.put(tick, entry.getValue());
                    }
                }
                track.keyframesByTick = moved;
            }
            int[] range = timeline.mapRange(scene.exportStartTicks, scene.exportEndTicks);
            scene.exportStartTicks = range == null ? -1 : range[0];
            scene.exportEndTicks = range == null ? -1 : range[1];
            // The steps to undo name ticks that mean something else now
            scene.clearHistory();
        }
    }

}
