package flashbackmcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.moulberry.flashback.overdub.OverdubSession;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.project.PlaybackSource;
import com.moulberry.flashback.project.ProjectTrim;
import com.moulberry.flashback.project.RecordingCuts;
import com.moulberry.flashback.project.TimelineCuts;
import com.moulberry.flashback.state.EditorSceneHistoryAction;
import com.moulberry.flashback.state.EditorSceneHistoryEntry;

import java.util.ArrayList;
import java.util.List;

/** Cutting the recordings on the timeline up, like with the razor in the editor. The recordings stay whole on the disk. */
final class Cuts {

    private Cuts() {}

    static void register() {
        Bridge.add("cut_timeline", Cuts::cut);
    }

    private static JsonObject cut(JsonObject args) throws Exception {
        ReplayServer replay = Game.replay();
        if (!Game.has(args, "operations")) {
            return Game.client(() -> describe(replay));
        }
        if (!args.get("operations").isJsonArray()) {
            throw new ToolError("'operations' has to be a list");
        }
        JsonArray operations = args.getAsJsonArray("operations");
        Game.scene(true, (editor, scene, stamp) -> {
            if (OverdubSession.isBusy()) {
                throw new ToolError("A take is being recorded, finish or cancel it first");
            }
            List<PlaybackSource.Segment> segments = replay.getSegments();
            List<RecordingCuts> before = new ArrayList<>(replay.getRecordingCuts());
            while (before.size() < segments.size()) {
                before.add(RecordingCuts.NONE);
            }
            List<RecordingCuts> after = new ArrayList<>(before);
            int number = 0;
            for (JsonElement element : operations) {
                try {
                    apply(segments, after, element.getAsJsonObject());
                } catch (RuntimeException e) {
                    throw new ToolError("Nothing was changed. Operation " + number + " (counted from 0): " + e.getMessage());
                }
                number++;
            }
            switch (ProjectTrim.setAll(after)) {
                case DONE -> {}
                case NOTHING -> throw new ToolError("Nothing was changed: it is like that already");
                case NOTHING_LEFT -> throw new ToolError("Nothing was changed: nothing of the film would be left");
                case FAILED -> throw new ToolError("The cuts could not be saved, nothing was changed");
            }
            scene.push(new EditorSceneHistoryEntry(List.of(new EditorSceneHistoryAction.SetRecordingCuts(before)),
                List.of(new EditorSceneHistoryAction.SetRecordingCuts(after)), Game.string(args, "description", "Claude: cuts")));
            return null;
        });
        // When the playhead stood in what was taken out, it moves to the next part that is left
        Game.waitUntil(30_000, () -> Game.settled(replay) && !replay.getCuts().contains(replay.getReplayTick()));
        return Game.client(() -> describe(replay));
    }

    private static void apply(List<PlaybackSource.Segment> segments, List<RecordingCuts> all, JsonObject operation) {
        String op = Game.string(operation, "op");
        switch (op) {
            case "split" -> {
                int tick = tick(segments, operation, "tick");
                int index = ProjectTrim.recordingAt(segments, tick);
                PlaybackSource.Segment segment = segments.get(index);
                all.set(index, all.get(index).withSplit(tick - segment.startTick(), segment.lengthTicks()));
            }
            case "remove", "restore" -> {
                int[] range = range(segments, all, operation);
                for (int i = 0; i < segments.size(); i++) {
                    PlaybackSource.Segment segment = segments.get(i);
                    int from = Math.max(0, range[0] - segment.startTick());
                    int to = Math.min(segment.lengthTicks(), range[1] - segment.startTick());
                    if (from < to) {
                        all.set(i, op.equals("remove") ? all.get(i).withCut(from, to, segment.lengthTicks()) : restore(all.get(i), from, to, segment.lengthTicks()));
                    }
                }
            }
            case "gap" -> {
                int tick = tick(segments, operation, "tick");
                int length = Game.integer(operation, "length");
                if (length < 0 || length > 20 * 60 * 10) {
                    throw new ToolError("'length' has to be between 0 and 12000 ticks");
                }
                int index = ProjectTrim.recordingAt(segments, tick);
                PlaybackSource.Segment segment = segments.get(index);
                int[] piece = all.get(index).piece(tick - segment.startTick(), segment.lengthTicks());
                if (piece[2] != 0) {
                    throw new ToolError("The piece at tick " + tick + " is taken out of the film, there can't be a gap in front of it");
                }
                all.set(index, all.get(index).withGap(piece[0], length, segment.lengthTicks()));
            }
            case "restore_all", "close_gaps" -> {
                for (int i = 0; i < segments.size(); i++) {
                    int ticks = segments.get(i).lengthTicks();
                    all.set(i, op.equals("restore_all") ? all.get(i).restored(ticks) : all.get(i).withoutGaps(ticks));
                }
            }
            default -> throw new ToolError("Unknown op '" + op + "'");
        }
    }

    /** Only what really is taken out, so the rest of the range is not cut through. */
    private static RecordingCuts restore(RecordingCuts cuts, int from, int to, int ticks) {
        RecordingCuts result = cuts;
        for (int i = 0; i + 1 < cuts.cuts().size(); i += 2) {
            int start = Math.max(from, cuts.cuts().get(i));
            int end = Math.min(to, cuts.cuts().get(i + 1));
            if (start < end) {
                result = result.withoutCut(start, end, ticks);
            }
        }
        return result;
    }

    /** from and to, or the whole piece at a tick. In ticks of the timeline. */
    private static int[] range(List<PlaybackSource.Segment> segments, List<RecordingCuts> all, JsonObject operation) {
        if (Game.has(operation, "tick")) {
            int tick = tick(segments, operation, "tick");
            int index = ProjectTrim.recordingAt(segments, tick);
            PlaybackSource.Segment segment = segments.get(index);
            int[] piece = all.get(index).piece(tick - segment.startTick(), segment.lengthTicks());
            return new int[]{segment.startTick() + piece[0], segment.startTick() + piece[1]};
        }
        int from = tick(segments, operation, "from");
        int to = tick(segments, operation, "to");
        if (to <= from) {
            throw new ToolError("'to' has to be after 'from'");
        }
        return new int[]{from, to};
    }

    private static int tick(List<PlaybackSource.Segment> segments, JsonObject operation, String name) {
        int tick = Game.integer(operation, name);
        int end = segments.isEmpty() ? 0 : segments.getLast().startTick() + segments.getLast().lengthTicks();
        if (tick < 0 || tick > end) {
            throw new ToolError("'" + name + "' has to be between 0 and " + end);
        }
        return tick;
    }

    // ---- Telling ----

    private static JsonObject describe(ReplayServer replay) {
        JsonObject json = new JsonObject();
        JsonArray pieces = new JsonArray();
        List<PlaybackSource.Segment> segments = replay.getSegments();
        List<RecordingCuts> cuts = replay.getRecordingCuts();
        for (ProjectTrim.Piece piece : ProjectTrim.pieces(replay)) {
            PlaybackSource.Segment segment = segments.get(piece.recording());
            JsonObject part = new JsonObject();
            part.addProperty("recording", segment.name());
            part.addProperty("from", piece.from());
            part.addProperty("to", piece.to());
            if (piece.cut()) {
                part.addProperty("taken_out", true);
            }
            int gap = piece.recording() < cuts.size() ? cuts.get(piece.recording()).gapAt(piece.from() - segment.startTick()) : 0;
            if (gap > 0) {
                part.addProperty("gap_before", gap);
            }
            pieces.add(part);
        }
        json.add("pieces", pieces);
        film(replay, json);
        json.addProperty("tick", replay.getReplayTick());
        return json;
    }

    /** How long the film is with the cuts and the gaps. */
    static void film(ReplayServer replay, JsonObject json) {
        int total = replay.getTotalReplayTicks();
        int cut = replay.getCuts().cutTicks(total);
        int gaps = replay.getGaps().total();
        json.addProperty("total_ticks", total);
        if (cut > 0) {
            json.addProperty("ticks_taken_out", cut);
        }
        if (gaps > 0) {
            json.addProperty("gap_ticks", gaps);
        }
        json.addProperty("film_ticks", total - cut + gaps);
    }

    /** Ticks spread evenly over what is left of this part of the timeline. */
    static List<Integer> spread(ReplayServer replay, int start, int end, int count) {
        TimelineCuts cuts = replay.getCuts();
        List<Integer> left = new ArrayList<>();
        for (int tick = Math.max(0, start); tick <= Math.min(end, replay.getTotalReplayTicks()); tick++) {
            if (!cuts.contains(tick)) {
                left.add(tick);
            }
        }
        if (left.isEmpty()) {
            throw new ToolError("Everything between these ticks is taken out of the film");
        }
        List<Integer> ticks = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ticks.add(left.get(count == 1 ? 0 : Math.round((left.size() - 1) * (i / (float) (count - 1)))));
        }
        return ticks;
    }
}
