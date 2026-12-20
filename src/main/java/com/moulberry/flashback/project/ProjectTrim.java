package com.moulberry.flashback.project;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Trimming the recordings of the project that is open: the start or the end of the recording under the playback head
 * is cut away at the head. Saved in the project file at once; the recordings themselves are never changed.
 */
public final class ProjectTrim {

    public enum Result {
        DONE,
        /** Nothing would be left of the recording. */
        TOO_SHORT,
        /** It was not trimmed, so there is nothing to take back. */
        NOTHING,
        FAILED
    }

    private ProjectTrim() {}

    @Nullable
    private static ReplayProject openedProject(ReplayServer server) {
        if (!server.isProject()) {
            return null;
        }
        Path file = ReplayProject.getProjectsFolder().resolve(server.getMetadata().replayIdentifier.toString()).resolve(ReplayProject.FILE_NAME);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            ReplayProject project = ReplayProject.load(file);
            return project.recordings.size() == server.getSegments().size() ? project : null;
        } catch (IOException e) {
            Flashback.LOGGER.error("Unable to read the open project", e);
            return null;
        }
    }

    /** The recording that is on the timeline at this tick. The end of the timeline belongs to the last one. */
    public static int recordingAt(List<PlaybackSource.Segment> segments, int tick) {
        int found = 0;
        for (int i = 0; i < segments.size(); i++) {
            if (segments.get(i).lengthTicks() > 0 && tick >= segments.get(i).startTick()) {
                found = i;
            }
        }
        return found;
    }

    /** The recording under the playback head starts here: what is before is cut away. */
    public static Result trimStartHere() {
        return change(0);
    }

    /** The recording under the playback head ends here: what comes after is cut away. */
    public static Result trimEndHere() {
        return change(1);
    }

    /** The recording under the playback head is whole again. */
    public static Result reset() {
        return change(2);
    }

    private static Result change(int what) {
        ReplayServer server = Flashback.getReplayServer();
        if (server == null) {
            return Result.FAILED;
        }
        ReplayProject project = openedProject(server);
        if (project == null) {
            return Result.FAILED;
        }
        List<PlaybackSource.Segment> segments = server.getSegments();
        int tick = Math.max(0, server.getReplayTick());
        int index = recordingAt(segments, tick);
        PlaybackSource.Segment segment = segments.get(index);
        ReplayProject.Recording recording = project.recordings.get(index);
        if (recording.ticks() != segment.lengthTicks()) {
            return Result.FAILED;
        }
        int inside = Math.max(0, Math.min(segment.lengthTicks(), tick - segment.startTick()));

        int trimStart = recording.trimStart();
        int trimEnd = recording.trimEnd();
        switch (what) {
            case 0 -> trimStart = inside;
            // The tick under the head is the last one that is still played
            case 1 -> trimEnd = Math.max(0, segment.lengthTicks() - inside - 1);
            default -> {
                if (trimStart == 0 && trimEnd == 0) {
                    return Result.NOTHING;
                }
                trimStart = 0;
                trimEnd = 0;
            }
        }
        if (trimStart + trimEnd >= recording.ticks()) {
            return Result.TOO_SHORT;
        }

        ReplayProject.Recording changed = recording.withTrim(trimStart, trimEnd);
        if (changed.equals(recording)) {
            return what == 2 ? Result.NOTHING : Result.DONE;
        }
        long modifiedBefore = project.modified;
        project.recordings.set(index, changed);
        project.modified = System.currentTimeMillis();
        try {
            project.save();
        } catch (IOException e) {
            Flashback.LOGGER.error("Unable to save the trimmed project", e);
            project.recordings.set(index, recording);
            project.modified = modifiedBefore;
            return Result.FAILED;
        }
        server.setCuts(TimelineCuts.of(project));
        return Result.DONE;
    }

}
