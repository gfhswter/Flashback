package flashbackmcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.moulberry.flashback.FlashbackGson;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.KeyframeRegistry;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.impl.BlockOverrideKeyframe;
import com.moulberry.flashback.keyframe.impl.BuildKeyframe;
import com.moulberry.flashback.keyframe.interpolation.InterpolationType;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorSceneHistoryAction;
import com.moulberry.flashback.state.EditorSceneHistoryEntry;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.state.KeyframeTrack;
import com.moulberry.flashback.visuals.SpectateCamera;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Scenes, tracks and keyframes. Every change is one step of the editor's own undo history. */
final class Timeline {

    /** The "type" in the JSON of a keyframe, and the id of the type its track has. */
    private static final Map<String, String> TYPES = new TreeMap<>(Map.ofEntries(
        Map.entry("camera", "CAMERA"), Map.entry("camera_orbit", "CAMERA_ORBIT"), Map.entry("track_entity", "TRACK_ENTITY"),
        Map.entry("fov", "FOV"), Map.entry("tickrate", "SPEED"), Map.entry("freeze", "FREEZE"), Map.entry("timelapse", "TIMELAPSE"),
        Map.entry("time", "TIME_OF_DAY"), Map.entry("camera_shake", "CAMERA_SHAKE"), Map.entry("spectate", "SPECTATE"),
        Map.entry("audio", "AUDIO"), Map.entry("overdub", "OVERDUB"), Map.entry("block_override", "BLOCK_OVERRIDE"),
        Map.entry("visibility", "VISIBILITY"), Map.entry("world_build", com.moulberry.flashback.keyframe.types.BuildKeyframeType.INSTANCE.id())));

    private Timeline() {}

    static void register() {
        Bridge.add("get_scene", args -> Game.scene(false, (editor, scene, stamp) -> describe(editor, scene, stamp, args)));
        Bridge.add("manage_scene", Timeline::manageScene);
        Bridge.add("edit_keyframes", Timeline::editKeyframes);
        Bridge.add("history", Timeline::history);
    }

    // ---- Reading ----

    private static JsonObject describe(EditorState editor, EditorScene scene, long stamp, JsonObject args) {
        JsonObject json = new JsonObject();
        json.addProperty("scene", scene.name);
        JsonArray scenes = new JsonArray();
        for (EditorScene other : editor.getScenes(stamp)) {
            scenes.add(other.name);
        }
        json.add("scenes", scenes);
        json.addProperty("scene_index", editor.getSceneIndex());
        if (scene.exportStartTicks >= 0) {
            JsonArray range = new JsonArray();
            range.add(scene.exportStartTicks);
            range.add(scene.exportEndTicks);
            json.add("export_range", range);
        }

        int from = Game.integer(args, "from_tick", 0);
        int to = Game.integer(args, "to_tick", Integer.MAX_VALUE);
        JsonArray tracks = new JsonArray();
        for (int i = 0; i < scene.keyframeTracks.size(); i++) {
            KeyframeTrack track = scene.keyframeTracks.get(i);
            JsonObject trackJson = new JsonObject();
            trackJson.addProperty("track", i);
            trackJson.addProperty("type", jsonType(track.keyframeType));
            trackJson.addProperty("name", track.customName != null ? track.customName : track.keyframeType.name());
            trackJson.addProperty("enabled", track.enabled);
            if (track.customColour != 0) {
                trackJson.addProperty("colour", String.format("#%06X", Integer.reverseBytes(track.customColour) >>> 8));
            }
            JsonArray keyframes = new JsonArray();
            for (Map.Entry<Integer, Keyframe> entry : track.keyframesByTick.entrySet()) {
                if (entry.getKey() >= from && entry.getKey() <= to) {
                    JsonObject keyframe = new JsonObject();
                    keyframe.addProperty("tick", entry.getKey());
                    keyframe.addProperty("interpolation", entry.getValue().interpolationType().name());
                    keyframe.add("data", toJson(entry.getValue()));
                    keyframes.add(keyframe);
                }
            }
            trackJson.add("keyframes", keyframes);
            tracks.add(trackJson);
        }
        json.add("tracks", tracks);
        return json;
    }

    static JsonObject toJson(Keyframe keyframe) {
        if (keyframe instanceof BlockOverrideKeyframe blocks) {
            JsonObject json = new JsonObject();
            json.addProperty("changed_sections", blocks.blocks.size());
            return json;
        }
        if (keyframe instanceof BuildKeyframe build) {
            JsonObject json = new JsonObject();
            json.addProperty("name", build.name);
            json.addProperty("duration", build.durationTicks);
            json.addProperty("block_count", build.blocks.count());
            int[] box = build.blocks.bounds();
            if (box != null) {
                json.add("from", Game.array(box[0], box[1], box[2]));
                json.add("to", Game.array(box[3], box[4], box[5]));
            }
            return json;
        }
        // With its own class: the adapter for any keyframe doesn't know all of them
        JsonObject json = FlashbackGson.COMPRESSED.toJsonTree(keyframe, keyframe.getClass()).getAsJsonObject();
        json.remove("type");
        json.remove("interpolation_type");
        return json;
    }

    static String jsonType(KeyframeType<?> type) {
        for (Map.Entry<String, String> entry : TYPES.entrySet()) {
            if (entry.getValue().equals(type.id())) {
                return entry.getKey();
            }
        }
        return type.id().toLowerCase(Locale.ROOT);
    }

    static KeyframeType<?> type(String name) {
        String id = TYPES.getOrDefault(name.toLowerCase(Locale.ROOT), name);
        for (KeyframeType<?> type : KeyframeRegistry.getTypes()) {
            if (type.id().equalsIgnoreCase(id)) {
                return type;
            }
        }
        throw new ToolError("There is no keyframe type '" + name + "'. Known: " + TYPES.keySet());
    }

    // ---- Scenes ----

    private static JsonObject manageScene(JsonObject args) throws Exception {
        String action = Game.string(args, "action");
        JsonObject result = Game.scene(true, (editor, scene, stamp) -> {
            List<EditorScene> scenes = editor.getScenes(stamp);
            switch (action) {
                case "create" -> {
                    scenes.add(new EditorScene(Game.string(args, "name")));
                    editor.setSceneIndex(scenes.size() - 1, stamp);
                }
                case "switch" -> editor.setSceneIndex(findScene(scenes, args), stamp);
                case "rename" -> scene.name = Game.string(args, "name");
                case "delete" -> {
                    if (!scene.keyframeTracks.isEmpty()) {
                        throw new ToolError("Only an empty scene can be deleted. '" + scene.name + "' still has tracks.");
                    }
                    if (scenes.size() < 2) {
                        throw new ToolError("The last scene can't be deleted");
                    }
                    int index = editor.getSceneIndex();
                    scenes.remove(index);
                    editor.setSceneIndex(Math.min(index, scenes.size() - 1), stamp);
                }
                case "export_range" -> {}
                default -> throw new ToolError("'action' has to be create, switch, rename, delete or export_range");
            }
            return Game.message("Scene: " + editor.getCurrentScene(stamp).name);
        });
        if (action.equals("export_range")) {
            // Locks the editor itself
            int total = Game.replay().getTotalReplayTicks();
            Game.client(() -> {
                Game.editor().setExportTicks(Game.integer(args, "start", 0), Game.integer(args, "end", total), total);
                return null;
            });
        }
        Game.applyKeyframes(Game.replay());
        return result;
    }

    private static int findScene(List<EditorScene> scenes, JsonObject args) {
        if (Game.has(args, "index")) {
            int index = Game.integer(args, "index");
            if (index >= 0 && index < scenes.size()) {
                return index;
            }
            throw new ToolError("There is no scene " + index);
        }
        String name = Game.string(args, "name");
        for (int i = 0; i < scenes.size(); i++) {
            if (scenes.get(i).name.equalsIgnoreCase(name)) {
                return i;
            }
        }
        throw new ToolError("There is no scene called '" + name + "'");
    }

    // ---- Changing ----

    /** Collects changes that build on each other, then puts them into the history as a single step. */
    static final class Edit {
        private final EditorScene scene;
        private final List<EditorSceneHistoryAction> undo = new ArrayList<>();
        private final List<EditorSceneHistoryAction> redo = new ArrayList<>();

        Edit(EditorScene scene) {
            this.scene = scene;
        }

        private void step(EditorSceneHistoryAction undo, EditorSceneHistoryAction redo) {
            redo.apply(this.scene);
            this.undo.addFirst(undo);
            this.redo.add(redo);
        }

        KeyframeTrack track(int index) {
            if (index < 0 || index >= this.scene.keyframeTracks.size()) {
                throw new ToolError("There is no track " + index + ". The scene has " + this.scene.keyframeTracks.size() + " tracks.");
            }
            return this.scene.keyframeTracks.get(index);
        }

        int addTrack(KeyframeType<?> type) {
            int index = this.scene.keyframeTracks.size();
            this.step(new EditorSceneHistoryAction.RemoveTrack(type, index), new EditorSceneHistoryAction.AddTrack(type, index));
            return index;
        }

        /** The first track of the type that is switched on, or a new one. */
        int trackFor(KeyframeType<?> type) {
            for (int i = 0; i < this.scene.keyframeTracks.size(); i++) {
                KeyframeTrack track = this.scene.keyframeTracks.get(i);
                if (track.keyframeType == type && track.enabled) {
                    return i;
                }
            }
            return this.addTrack(type);
        }

        void set(int index, int tick, Keyframe keyframe) {
            KeyframeTrack track = this.track(index);
            Keyframe old = track.keyframesByTick.get(tick);
            this.step(old == null ? new EditorSceneHistoryAction.RemoveKeyframe(track.keyframeType, index, tick)
                    : new EditorSceneHistoryAction.SetKeyframe(track.keyframeType, index, tick, old.copy()),
                new EditorSceneHistoryAction.SetKeyframe(track.keyframeType, index, tick, keyframe.copy()));
        }

        Keyframe get(int index, int tick) {
            KeyframeTrack track = this.track(index);
            Keyframe keyframe = track.keyframesByTick.get(tick);
            if (keyframe == null) {
                throw new ToolError("Track " + index + " has no keyframe at tick " + tick + ", only at " + track.keyframesByTick.keySet());
            }
            return keyframe;
        }

        void remove(int index, int tick) {
            KeyframeType<?> type = this.track(index).keyframeType;
            Keyframe old = this.get(index, tick).copy();
            this.step(new EditorSceneHistoryAction.SetKeyframe(type, index, tick, old), new EditorSceneHistoryAction.RemoveKeyframe(type, index, tick));
        }

        /** Name, colour, and whether it is switched on. */
        void look(int index, JsonObject operation) {
            KeyframeTrack track = this.track(index);
            int colour = track.customColour;
            if (Game.has(operation, "colour")) {
                try {
                    // The editor keeps it the other way round, with the red at the end
                    colour = 0xFF000000 | Integer.reverseBytes(Integer.parseInt(Game.string(operation, "colour").replace("#", ""), 16)) >>> 8;
                } catch (NumberFormatException e) {
                    throw new ToolError("'colour' has to look like #FF5555");
                }
            }
            this.step(new EditorSceneHistoryAction.SetTrackLook(index, track.enabled, track.customName, track.customColour),
                new EditorSceneHistoryAction.SetTrackLook(index, Game.bool(operation, "enabled", track.enabled),
                    Game.string(operation, "name", track.customName), colour));
        }

        void moveTrack(int from, int to) {
            this.track(from);
            this.track(to);
            this.step(new EditorSceneHistoryAction.MoveTrack(to, from), new EditorSceneHistoryAction.MoveTrack(from, to));
        }

        void removeTrack(int index) {
            KeyframeType<?> type = this.track(index).keyframeType;
            KeyframeTrack look = this.track(index);
            if (!look.enabled || look.customName != null || look.customColour != 0) {
                // So that undo also brings these back
                this.step(new EditorSceneHistoryAction.SetTrackLook(index, look.enabled, look.customName, look.customColour),
                    new EditorSceneHistoryAction.SetTrackLook(index, true, null, 0));
            }
            for (int tick : new ArrayList<>(this.track(index).keyframesByTick.keySet())) {
                this.remove(index, tick);
            }
            this.step(new EditorSceneHistoryAction.AddTrack(type, index), new EditorSceneHistoryAction.RemoveTrack(type, index));
        }

        void rollBack() {
            for (EditorSceneHistoryAction action : this.undo) {
                action.apply(this.scene);
            }
        }

        /** The history applies the step when it is pushed, so what was done while collecting is taken back first. */
        void push(String description) {
            this.rollBack();
            this.scene.push(new EditorSceneHistoryEntry(List.copyOf(this.undo), List.copyOf(this.redo), description));
        }
    }

    private static JsonObject editKeyframes(JsonObject args) throws Exception {
        if (!Game.has(args, "operations") || !args.get("operations").isJsonArray()) {
            throw new ToolError("'operations' has to be a list");
        }
        JsonArray operations = args.getAsJsonArray("operations");
        JsonArray done = new JsonArray();
        Game.scene(true, (editor, scene, stamp) -> {
            Edit edit = new Edit(scene);
            try {
                for (JsonElement element : operations) {
                    done.add(apply(edit, element.getAsJsonObject()));
                }
            } catch (RuntimeException e) {
                edit.rollBack();
                throw new ToolError("Nothing was changed. Operation " + done.size() + " (counted from 0): " + e.getMessage());
            }
            edit.push(Game.string(args, "description", "Claude: " + operations.size() + " changes"));
            return null;
        });
        Game.applyKeyframes(Game.replay());

        JsonObject json = new JsonObject();
        json.addProperty("ok", true);
        json.add("done", done);
        return json;
    }

    private static JsonObject apply(Edit edit, JsonObject operation) {
        JsonObject done = new JsonObject();
        String op = Game.string(operation, "op");
        done.addProperty("op", op);
        switch (op) {
            case "add" -> {
                int tick = tick(operation, "tick");
                KeyframeType<?> type = type(Game.string(operation, "type"));
                Keyframe keyframe = create(operation, jsonType(type));
                int index = Game.has(operation, "track") ? Game.integer(operation, "track") : edit.trackFor(type);
                if (edit.track(index).keyframeType != type) {
                    throw new ToolError("Track " + index + " is for " + jsonType(edit.track(index).keyframeType) + " keyframes");
                }
                edit.set(index, tick, keyframe);
                done.addProperty("track", index);
                done.addProperty("tick", tick);
            }
            case "change" -> {
                int index = Game.integer(operation, "track");
                int tick = tick(operation, "tick");
                Keyframe old = edit.get(index, tick);
                if (old instanceof BlockOverrideKeyframe) {
                    throw new ToolError("Use set_blocks to change blocks");
                }
                if (old instanceof BuildKeyframe) {
                    JsonObject data = data(operation);
                    if (!java.util.Set.of("name", "duration").containsAll(data.keySet())) {
                        throw new ToolError("Only name and duration (ticks, 0 until the end) of a build clip can be changed here. Use set_blocks or worldedit for its blocks.");
                    }
                    BuildKeyframe build = (BuildKeyframe) old.copy();
                    build.name = Game.string(data, "name", build.name);
                    build.durationTicks = Math.max(0, Game.integer(data, "duration", build.durationTicks));
                    edit.set(index, tick, build);
                    break;
                }
                JsonObject json = toJson(old);
                json.addProperty("type", jsonType(edit.track(index).keyframeType));
                merge(json, data(operation));
                edit.set(index, tick, read(json, interpolation(operation, old.interpolationType())));
            }
            case "remove" -> edit.remove(Game.integer(operation, "track"), tick(operation, "tick"));
            case "move", "copy" -> {
                int index = Game.integer(operation, "track");
                int from = tick(operation, "tick");
                int to = tick(operation, "to_tick");
                Keyframe keyframe = edit.get(index, from).copy();
                if (op.equals("move")) {
                    edit.remove(index, from);
                } else if (keyframe instanceof BuildKeyframe build) {
                    build.id = java.util.UUID.randomUUID();
                }
                edit.set(index, to, keyframe);
            }
            case "shift" -> shift(edit, operation);
            case "add_track" -> {
                int index = edit.addTrack(type(Game.string(operation, "type")));
                done.addProperty("track", index);
                if (Game.has(operation, "name")) {
                    edit.look(index, operation);
                }
            }
            case "remove_track" -> edit.removeTrack(Game.integer(operation, "track"));
            case "set_track" -> {
                int index = Game.integer(operation, "track");
                edit.look(index, operation);
                if (Game.has(operation, "to_track")) {
                    edit.moveTrack(index, Game.integer(operation, "to_track"));
                }
            }
            default -> throw new ToolError("Unknown op '" + op + "'");
        }
        return done;
    }

    /** Moves everything between two ticks, on one track or all, by the same amount. */
    private static void shift(Edit edit, JsonObject operation) {
        int by = Game.integer(operation, "by");
        int from = Game.integer(operation, "from_tick", 0);
        int to = Game.integer(operation, "to_tick", Integer.MAX_VALUE);
        int only = Game.integer(operation, "track", -1);
        for (int index = 0; index < edit.scene.keyframeTracks.size(); index++) {
            if (only >= 0 && index != only) {
                continue;
            }
            TreeMap<Integer, Keyframe> moved = new TreeMap<>();
            for (Map.Entry<Integer, Keyframe> entry : edit.track(index).keyframesByTick.entrySet()) {
                if (entry.getKey() >= from && entry.getKey() <= to) {
                    moved.put(entry.getKey(), entry.getValue().copy());
                }
            }
            if (!moved.isEmpty() && moved.firstKey() + by < 0) {
                throw new ToolError("That would move a keyframe before the start");
            }
            for (int tick : moved.keySet()) {
                edit.remove(index, tick);
            }
            for (Map.Entry<Integer, Keyframe> entry : moved.entrySet()) {
                edit.set(index, entry.getKey() + by, entry.getValue());
            }
        }
    }

    private static int tick(JsonObject operation, String name) {
        int tick = Game.integer(operation, name);
        if (tick < 0) {
            throw new ToolError("'" + name + "' can't be negative");
        }
        return tick;
    }

    private static InterpolationType interpolation(JsonObject operation, InterpolationType otherwise) {
        return Game.has(operation, "interpolation") ? Game.choice(InterpolationType.class, Game.string(operation, "interpolation")) : otherwise;
    }

    private static JsonObject data(JsonObject operation) {
        return Game.has(operation, "data") ? operation.getAsJsonObject("data") : new JsonObject();
    }

    private static Keyframe create(JsonObject operation, String type) {
        JsonObject data = data(operation);
        JsonObject json = new JsonObject();
        LocalPlayer player = Game.player();
        switch (type) {
            case "camera" -> {
                json.add("position", Game.array(player.position()));
                json.addProperty("yaw", player.getYRot());
                json.addProperty("pitch", player.getXRot());
                json.addProperty("roll", 0.0);
            }
            case "camera_orbit" -> {
                json.addProperty("distance", 8.0);
                json.addProperty("yaw", 0.0);
                json.addProperty("pitch", 20.0);
            }
            case "track_entity" -> {
                json.addProperty("bodyPart", "HEAD");
                json.addProperty("yawOffset", 0.0);
                json.addProperty("pitchOffset", 0.0);
                json.add("positionOffset", Game.array(0, 0, 0));
                json.add("viewOffset", Game.array(0, 0, 0));
                json.addProperty("roll", 0.0);
                json.addProperty("attached", true);
            }
            case "tickrate" -> json.addProperty("tickrate", 20.0);
            case "freeze" -> {
                json.addProperty("freeze", true);
                json.addProperty("freezeDelay", 0);
            }
            case "camera_shake" -> {
                json.addProperty("frequencyX", 1.0);
                json.addProperty("amplitudeX", 1.0);
                json.addProperty("frequencyY", 1.0);
                json.addProperty("amplitudeY", 1.0);
                json.addProperty("splitParams", false);
            }
            case "spectate" -> {
                Entity entity = Entities.find(Game.string(data, "target"));
                json = toJson(SpectateCamera.createKeyframe(entity, Game.choice(SpectateCamera.View.class, Game.string(data, "view", "third_person"))));
            }
            case "visibility" -> json.addProperty("visible", false);
            case "overdub" -> throw new ToolError("Use the overdub tool to add takes");
            case "block_override", "world_build" -> throw new ToolError("Use set_blocks to change blocks");
            default -> {}
        }
        json.addProperty("type", type);
        merge(json, data);
        return read(json, interpolation(operation, InterpolationType.getDefault()));
    }

    /** Puts the given values over the ones that are there, and works out look_at and the names of entities. */
    private static void merge(JsonObject json, JsonObject data) {
        for (String name : data.keySet()) {
            if (!name.equals("look_at") && !name.equals("type") && !name.equals("view")) {
                json.add(name, data.get(name));
            }
        }
        if (Game.has(data, "path") && !java.nio.file.Files.isRegularFile(java.nio.file.Path.of(Game.string(data, "path")))) {
            throw new ToolError("There is no file " + Game.string(data, "path"));
        }
        if (Game.has(data, "target")) {
            json.addProperty("target", Entities.uuidOf(Game.string(data, "target")).toString());
        }
        if (Game.has(data, "look_at")) {
            Vec3 eye = Game.vec(json.get("position"), "position").add(0, Cameras.EYE_HEIGHT, 0);
            float[] angles = Cameras.angles(eye, Cameras.target(data.get("look_at")));
            json.addProperty("yaw", angles[0]);
            json.addProperty("pitch", angles[1]);
        }
    }

    static Keyframe read(JsonObject json, InterpolationType interpolation) {
        json.add("interpolation_type", FlashbackGson.COMPRESSED.toJsonTree(interpolation));
        Keyframe keyframe;
        try {
            keyframe = FlashbackGson.COMPRESSED.fromJson(json, Keyframe.class);
        } catch (RuntimeException e) {
            throw new ToolError("This is not a complete keyframe, something is missing or wrong: " + json + " (" + e.getMessage() + ")");
        }
        keyframe.interpolationType(interpolation);
        return keyframe;
    }

    // ---- Undo ----

    private static JsonObject history(JsonObject args) throws Exception {
        String action = Game.string(args, "action");
        if (action.equals("save")) {
            Game.client(() -> {
                Game.editor();
                EditorStateManager.saveNow();
                return null;
            });
            return Game.message("Saved");
        }
        if (!action.equals("undo") && !action.equals("redo")) {
            throw new ToolError("'action' has to be undo, redo or save");
        }
        int steps = Math.clamp(Game.integer(args, "steps", 1), 1, 256);
        List<String> done = new ArrayList<>();
        Game.scene(true, (editor, scene, stamp) -> {
            for (int i = 0; i < steps; i++) {
                if (action.equals("undo")) {
                    scene.undo(done::add);
                } else {
                    scene.redo(done::add);
                }
            }
            return null;
        });
        if (!done.isEmpty()) {
            WorldEdits.rebuildWorld(Game.replay());
        }
        JsonObject json = new JsonObject();
        json.add("done", Game.strings(done));
        return json;
    }
}
