package com.moulberry.flashback.review;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.moulberry.flashback.playback.LiveCuts;
import com.moulberry.flashback.state.EditorState;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** The shots of a video: from one cut of the camera to the next. */
public final class ReviewShots {
    private static final Set<String> CAMERAS = Set.of("CAMERA", "CAMERA_ORBIT", "TRACK_ENTITY");

    /** The first tick of each, in order. Never empty. */
    private final int[] starts;
    public final int end;

    private ReviewShots(TreeSet<Integer> cuts, int end) {
        cuts.add(0);
        this.starts = cuts.stream().mapToInt(Integer::intValue).toArray();
        this.end = Math.max(end, this.starts[this.starts.length - 1] + 1);
    }

    /** Of the scene that is open in the editor. */
    static ReviewShots of(EditorState editor, int end) {
        TreeSet<Integer> cuts = new TreeSet<>(LiveCuts.cuts(editor));
        cuts.removeIf(tick -> tick >= end);
        return new ReviewShots(cuts, end);
    }

    /** Of the first scene in a saved editor state. {@code end}: how long the video is. */
    public static ReviewShots of(JsonObject state, int end) {
        TreeSet<Integer> cuts = new TreeSet<>();
        if (state.has("scenes") && !state.getAsJsonArray("scenes").isEmpty()) {
            var scenes = state.getAsJsonArray("scenes");
            int index = state.has("sceneIndex") ? state.get("sceneIndex").getAsInt() : 0;
            JsonObject scene = scenes.get(index >= 0 && index < scenes.size() ? index : 0).getAsJsonObject();
            if (scene.has("keyframeTracks")) for (JsonElement element : scene.getAsJsonArray("keyframeTracks")) {
                JsonObject track = element.getAsJsonObject();
                if (track.has("enabled") && !track.get("enabled").getAsBoolean() || !track.has("keyframesByTick")) continue;
                String type = track.get("keyframeType").getAsString();
                boolean spectate = type.equals("SPECTATE");
                if (!spectate && !CAMERAS.contains(type)) continue;
                TreeMap<Integer, JsonObject> keyframes = new TreeMap<>();
                for (Map.Entry<String, JsonElement> entry : track.getAsJsonObject("keyframesByTick").entrySet()) {
                    keyframes.put(Integer.parseInt(entry.getKey()), entry.getValue().getAsJsonObject());
                }
                JsonObject before = null;
                for (Map.Entry<Integer, JsonObject> entry : keyframes.entrySet()) {
                    if (spectate || before == null || before.has("interpolation_type") && before.get("interpolation_type").getAsString().equals("HOLD")) {
                        cuts.add(entry.getKey());
                    }
                    before = entry.getValue();
                }
            }
        }
        cuts.removeIf(tick -> tick < 0 || end > 0 && tick >= end);
        return new ReviewShots(cuts, end);
    }

    public int count() {
        return this.starts.length;
    }

    public int start(int index) {
        return this.starts[index];
    }

    /** The first tick after it. */
    public int end(int index) {
        return index + 1 < this.starts.length ? this.starts[index + 1] : this.end;
    }

    /** From 0. */
    public int at(int tick) {
        int index = 0;
        while (index + 1 < this.starts.length && this.starts[index + 1] <= tick) index++;
        return index;
    }
}
