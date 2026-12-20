package com.moulberry.flashback.project;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Cutting up what is open in the editor, a project or a recording on its own: cut through at a tick, take a piece out
 * of the film, put it back. Saved at once; the recordings themselves are never changed. What is taken out stays on
 * the timeline and is jumped over, see {@link TimelineCuts}.
 */
public final class ProjectTrim {

    public enum Result {
        DONE,
        /** Nothing of the film would be left. */
        NOTHING_LEFT,
        /** There was nothing to do: it is already cut through here, or the piece is not taken out. */
        NOTHING,
        FAILED
    }

    /** A piece on the timeline: its first tick, the tick after its last one, whether it is taken out of the film. */
    public record Piece(int recording, int from, int to, boolean cut) {}

    private ProjectTrim() {}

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

    private static RecordingCuts cutsOf(ReplayServer server, int recording) {
        List<RecordingCuts> all = server.getRecordingCuts();
        return recording < all.size() ? all.get(recording) : RecordingCuts.NONE;
    }

    /** The piece that is on the timeline at this tick. */
    @Nullable
    public static Piece pieceAt(ReplayServer server, int tick) {
        List<PlaybackSource.Segment> segments = server.getSegments();
        if (segments.isEmpty()) {
            return null;
        }
        int index = recordingAt(segments, Math.max(0, tick));
        PlaybackSource.Segment segment = segments.get(index);
        if (segment.lengthTicks() <= 0) {
            return null;
        }
        int[] piece = cutsOf(server, index).piece(tick - segment.startTick(), segment.lengthTicks());
        return new Piece(index, segment.startTick() + piece[0], segment.startTick() + piece[1], piece[2] != 0);
    }

    /** All pieces on the timeline, in order. */
    public static List<Piece> pieces(ReplayServer server) {
        List<Piece> pieces = new ArrayList<>();
        List<PlaybackSource.Segment> segments = server.getSegments();
        for (int i = 0; i < segments.size(); i++) {
            PlaybackSource.Segment segment = segments.get(i);
            for (int[] piece : cutsOf(server, i).pieces(segment.lengthTicks())) {
                pieces.add(new Piece(i, segment.startTick() + piece[0], segment.startTick() + piece[1], piece[2] != 0));
            }
        }
        return pieces;
    }

    /** Cuts the recording through at this tick of the timeline. Nothing is taken out yet. */
    public static Result splitAt(int tick) {
        return change(tick, 0);
    }

    /** Takes the piece at this tick out of the film. */
    public static Result removeAt(int tick) {
        return change(tick, 1);
    }

    /** Puts the piece at this tick back into the film. */
    public static Result restoreAt(int tick) {
        return change(tick, 2);
    }

    /** Everything is whole again: nothing taken out, nothing cut through. Pieces that were moved apart stay apart. */
    public static Result restoreAll() {
        return change(0, 3);
    }

    /** The pieces are pushed together again: no empty room between them. */
    public static Result closeGaps() {
        return change(0, 4);
    }

    /** The tick of the timeline the empty room in front of this piece is in front of. */
    public static int gapTickOf(ReplayServer server, Piece piece) {
        List<PlaybackSource.Segment> segments = server.getSegments();
        if (piece.recording() >= segments.size()) {
            return piece.from();
        }
        int start = segments.get(piece.recording()).startTick();
        return TimelineGaps.tickOf(start, piece.recording(), piece.from() - start);
    }

    /** How the recordings are cut up when there is this much empty room in front of this piece. Nothing is changed. */
    public static List<RecordingCuts> withGap(ReplayServer server, List<RecordingCuts> all, Piece piece, int length) {
        List<PlaybackSource.Segment> segments = server.getSegments();
        List<RecordingCuts> changed = new ArrayList<>(all);
        if (piece.recording() < segments.size() && piece.recording() < changed.size()) {
            PlaybackSource.Segment segment = segments.get(piece.recording());
            changed.set(piece.recording(), changed.get(piece.recording()).withGap(piece.from() - segment.startTick(), Math.max(0, length), segment.lengthTicks()));
        }
        return changed;
    }

    /** Saves how the recordings are cut up right now: after the pieces were moved with the mouse. */
    public static Result saveCurrent() {
        ReplayServer server = Flashback.getReplayServer();
        if (server == null) {
            return Result.FAILED;
        }
        return save(server, server.getSegments(), server.getRecordingCuts()) ? Result.DONE : Result.FAILED;
    }

    private static Result change(int tick, int what) {
        ReplayServer server = Flashback.getReplayServer();
        if (server == null) {
            return Result.FAILED;
        }
        List<PlaybackSource.Segment> segments = server.getSegments();
        if (segments.isEmpty()) {
            return Result.FAILED;
        }
        List<RecordingCuts> all = new ArrayList<>();
        for (int i = 0; i < segments.size(); i++) {
            all.add(cutsOf(server, i));
        }

        tick = Math.max(0, tick);
        int index = recordingAt(segments, tick);
        PlaybackSource.Segment segment = segments.get(index);
        int length = segment.lengthTicks();
        int inside = Math.max(0, Math.min(length - 1, tick - segment.startTick()));
        RecordingCuts before = all.get(index);

        switch (what) {
            case 0 -> all.set(index, before.withSplit(inside, length));
            case 1 -> {
                int[] piece = before.piece(inside, length);
                if (piece[2] != 0) {
                    return Result.NOTHING;
                }
                all.set(index, before.withCut(piece[0], piece[1], length));
            }
            case 2 -> {
                int[] piece = before.piece(inside, length);
                if (piece[2] == 0) {
                    return Result.NOTHING;
                }
                all.set(index, before.withoutCut(piece[0], piece[1], length));
            }
            default -> {
                boolean any = false;
                for (int i = 0; i < all.size(); i++) {
                    int ticks = segments.get(i).lengthTicks();
                    RecordingCuts changed = what == 3 ? all.get(i).restored(ticks) : all.get(i).withoutGaps(ticks);
                    any |= !changed.equals(all.get(i));
                    all.set(i, changed);
                }
                if (!any) {
                    return Result.NOTHING;
                }
            }
        }
        if (what < 3 && all.get(index).equals(before)) {
            return Result.NOTHING;
        }

        int left = 0;
        for (int i = 0; i < segments.size(); i++) {
            left += segments.get(i).lengthTicks() - all.get(i).cutTicks();
        }
        if (left <= 0) {
            return Result.NOTHING_LEFT;
        }

        if (!save(server, segments, all)) {
            return Result.FAILED;
        }
        server.setRecordingCuts(all);
        if (what == 1) {
            moveHeadOutOfCut(server);
        }
        return Result.DONE;
    }

    /** The playback head does not stay inside what was just taken out. */
    private static void moveHeadOutOfCut(ReplayServer server) {
        TimelineCuts cuts = server.getCuts();
        int head = server.getReplayTick();
        if (cuts.contains(head)) {
            int after = cuts.skip(head);
            if (after > server.getTotalReplayTicks()) {
                after = cuts.before(head);
            }
            if (after >= 0 && after != head) {
                server.goToReplayTick(after);
            }
        }
    }

    /** Everything at once, as it was before or after a change: for undo and redo. */
    public static Result setAll(List<RecordingCuts> wanted) {
        ReplayServer server = Flashback.getReplayServer();
        if (server == null) {
            return Result.FAILED;
        }
        List<PlaybackSource.Segment> segments = server.getSegments();
        if (segments.isEmpty() || wanted.size() != segments.size()) {
            return Result.FAILED;
        }
        List<RecordingCuts> all = new ArrayList<>();
        int left = 0;
        for (int i = 0; i < segments.size(); i++) {
            RecordingCuts fitted = wanted.get(i).fitted(segments.get(i).lengthTicks());
            all.add(fitted);
            left += segments.get(i).lengthTicks() - fitted.cutTicks();
        }
        if (all.equals(server.getRecordingCuts())) {
            return Result.NOTHING;
        }
        if (left <= 0) {
            return Result.NOTHING_LEFT;
        }
        if (!save(server, segments, all)) {
            return Result.FAILED;
        }
        server.setRecordingCuts(all);
        moveHeadOutOfCut(server);
        return Result.DONE;
    }

    private static boolean save(ReplayServer server, List<PlaybackSource.Segment> segments, List<RecordingCuts> all) {
        try {
            if (!server.isProject()) {
                if (segments.size() != 1) {
                    return false;
                }
                RecordingTrims.set(server.getMetadata().replayIdentifier, all.get(0));
                return true;
            }
            Path file = ReplayProject.getProjectsFolder().resolve(server.getMetadata().replayIdentifier.toString()).resolve(ReplayProject.FILE_NAME);
            if (!Files.isRegularFile(file)) {
                return false;
            }
            ReplayProject project = ReplayProject.load(file);
            if (project.recordings.size() != segments.size()) {
                return false;
            }
            for (int i = 0; i < segments.size(); i++) {
                if (project.recordings.get(i).ticks() != segments.get(i).lengthTicks()) {
                    return false;
                }
            }
            for (int i = 0; i < segments.size(); i++) {
                project.recordings.set(i, project.recordings.get(i).withCuts(all.get(i)));
            }
            project.modified = System.currentTimeMillis();
            project.save();
            return true;
        } catch (IOException e) {
            Flashback.LOGGER.error("Unable to save the cuts", e);
            return false;
        }
    }

}
