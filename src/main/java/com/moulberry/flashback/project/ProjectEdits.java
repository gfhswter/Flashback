package com.moulberry.flashback.project;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Changes to the recordings of a saved project that keep its keyframes on their recordings. */
public final class ProjectEdits {

    private ProjectEdits() {}

    /** The recordings of a project after a change, with the timeline that says where the old ticks go. */
    public record Change(List<ReplayProject.Recording> recordings, ProjectTimeline timeline) {}

    /** New recordings at the end: nothing that is already on the timeline moves. */
    public static Change append(ReplayProject project, List<ReplayProject.Recording> added) {
        List<ReplayProject.Recording> recordings = new ArrayList<>(project.recordings);
        recordings.addAll(added);
        int[] origins = new int[recordings.size()];
        for (int i = 0; i < origins.length; i++) {
            origins[i] = i < project.recordings.size() ? i : -1;
        }
        return change(project, recordings, origins);
    }

    /** Without the recordings at these places; what comes after them moves up. */
    public static Change without(ReplayProject project, Set<Integer> removed) {
        List<ReplayProject.Recording> recordings = new ArrayList<>();
        List<Integer> origins = new ArrayList<>();
        for (int i = 0; i < project.recordings.size(); i++) {
            if (!removed.contains(i)) {
                recordings.add(project.recordings.get(i));
                origins.add(i);
            }
        }
        return change(project, recordings, origins.stream().mapToInt(Integer::intValue).toArray());
    }

    private static Change change(ReplayProject project, List<ReplayProject.Recording> recordings, int[] origins) {
        int[] lengths = recordings.stream().mapToInt(ReplayProject.Recording::ticks).toArray();
        return new Change(recordings, new ProjectTimeline(project.lengths(), lengths, origins));
    }

    /** How many keyframes the change would remove, over all scenes. */
    public static int keyframesLost(ReplayProject project, Change change) {
        return change.timeline().changesNothing() ? 0 : ProjectEditorState.countRemoved(project, change.timeline());
    }

    /** Saves the project with the changed recordings and moves its keyframes. On failure the project is as it was. */
    public static void apply(ReplayProject project, Change change) throws IOException {
        List<ReplayProject.Recording> before = List.copyOf(project.recordings);
        long modifiedBefore = project.modified;
        try {
            project.recordings.clear();
            project.recordings.addAll(change.recordings());
            project.modified = System.currentTimeMillis();
            project.save();
            ProjectEditorState.rearrange(project, change.timeline());
        } catch (IOException | RuntimeException e) {
            project.recordings.clear();
            project.recordings.addAll(before);
            project.modified = modifiedBefore;
            throw e instanceof IOException io ? io : new IOException(e);
        }
    }
}
