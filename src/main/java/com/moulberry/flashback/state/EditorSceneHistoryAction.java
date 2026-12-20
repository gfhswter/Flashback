package com.moulberry.flashback.state;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.KeyframeType;

import java.lang.reflect.Type;

public interface EditorSceneHistoryAction {

    void apply(EditorScene editorScene);

    record SetKeyframe(KeyframeType<?> type, int trackIndex, int tick, Keyframe keyframe) implements EditorSceneHistoryAction {
        @Override
        public void apply(EditorScene editorScene) {
            if (this.trackIndex < editorScene.keyframeTracks.size()) {
                KeyframeTrack track = editorScene.keyframeTracks.get(this.trackIndex);
                if (track.keyframeType == this.type) {
                    track.keyframesByTick.put(this.tick, this.keyframe.copy());
                }
            }
        }

        public static class TypeAdapter implements JsonSerializer<SetKeyframe>, JsonDeserializer<SetKeyframe> {
            @Override
            public SetKeyframe deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
                JsonObject jsonObject = json.getAsJsonObject();
                KeyframeType<?> type = context.deserialize(jsonObject.get("keyframe_type"), KeyframeType.class);
                int trackIndex = jsonObject.get("trackIndex").getAsInt();
                int tick = jsonObject.get("tick").getAsInt();
                Keyframe keyframe = context.deserialize(jsonObject.get("keyframe"), Keyframe.class);
                return new SetKeyframe(type, trackIndex, tick, keyframe);
            }

            @Override
            public JsonElement serialize(SetKeyframe src, Type typeOfSrc, JsonSerializationContext context) {
                JsonObject jsonObject = new JsonObject();
                jsonObject.addProperty("action_type", "set_keyframe");
                jsonObject.add("keyframe_type", context.serialize(src.type));
                jsonObject.addProperty("trackIndex", src.trackIndex);
                jsonObject.addProperty("tick", src.tick);
                jsonObject.add("keyframe", context.serialize(src.keyframe));
                return jsonObject;
            }
        }
    }

    record RemoveKeyframe(KeyframeType<?> type, int trackIndex, int tick) implements EditorSceneHistoryAction {
        @Override
        public void apply(EditorScene editorScene) {
            if (this.trackIndex < editorScene.keyframeTracks.size()) {
                KeyframeTrack track = editorScene.keyframeTracks.get(this.trackIndex);
                if (track.keyframeType == this.type) {
                    track.keyframesByTick.remove(this.tick);
                }
            }
        }

        public static class TypeAdapter implements JsonSerializer<RemoveKeyframe>, JsonDeserializer<RemoveKeyframe> {
            @Override
            public RemoveKeyframe deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
                JsonObject jsonObject = json.getAsJsonObject();
                KeyframeType<?> type = context.deserialize(jsonObject.get("keyframe_type"), KeyframeType.class);
                int trackIndex = jsonObject.get("trackIndex").getAsInt();
                int tick = jsonObject.get("tick").getAsInt();
                return new RemoveKeyframe(type, trackIndex, tick);
            }

            @Override
            public JsonElement serialize(RemoveKeyframe src, Type typeOfSrc, JsonSerializationContext context) {
                JsonObject jsonObject = new JsonObject();
                jsonObject.addProperty("action_type", "remove_keyframe");
                jsonObject.add("keyframe_type", context.serialize(src.type));
                jsonObject.addProperty("trackIndex", src.trackIndex);
                jsonObject.addProperty("tick", src.tick);
                return jsonObject;
            }
        }
    }

    record AddTrack(KeyframeType<?> type, int trackIndex) implements EditorSceneHistoryAction {
        @Override
        public void apply(EditorScene editorScene) {
            if (this.trackIndex <= editorScene.keyframeTracks.size()) {
                editorScene.keyframeTracks.add(this.trackIndex, new KeyframeTrack(this.type));
            }
        }

        public static class TypeAdapter implements JsonSerializer<AddTrack>, JsonDeserializer<AddTrack> {
            @Override
            public AddTrack deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
                JsonObject jsonObject = json.getAsJsonObject();
                KeyframeType<?> type = context.deserialize(jsonObject.get("keyframe_type"), KeyframeType.class);
                int trackIndex = jsonObject.get("trackIndex").getAsInt();
                return new AddTrack(type, trackIndex);
            }

            @Override
            public JsonElement serialize(AddTrack src, Type typeOfSrc, JsonSerializationContext context) {
                JsonObject jsonObject = new JsonObject();
                jsonObject.addProperty("action_type", "add_track");
                jsonObject.add("keyframe_type", context.serialize(src.type));
                jsonObject.addProperty("trackIndex", src.trackIndex);
                return jsonObject;
            }
        }
    }

    record RemoveTrack(KeyframeType<?> type, int trackIndex) implements EditorSceneHistoryAction {
        @Override
        public void apply(EditorScene editorScene) {
            if (this.trackIndex < editorScene.keyframeTracks.size()) {
                KeyframeTrack keyframeTrack = editorScene.keyframeTracks.get(this.trackIndex);
                if (keyframeTrack.keyframeType == type) {
                    editorScene.keyframeTracks.remove(this.trackIndex);
                }
            }
        }

        public static class TypeAdapter implements JsonSerializer<RemoveTrack>, JsonDeserializer<RemoveTrack> {
            @Override
            public RemoveTrack deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
                JsonObject jsonObject = json.getAsJsonObject();
                KeyframeType<?> type = context.deserialize(jsonObject.get("keyframe_type"), KeyframeType.class);
                int trackIndex = jsonObject.get("trackIndex").getAsInt();
                return new RemoveTrack(type, trackIndex);
            }

            @Override
            public JsonElement serialize(RemoveTrack src, Type typeOfSrc, JsonSerializationContext context) {
                JsonObject jsonObject = new JsonObject();
                jsonObject.addProperty("action_type", "remove_track");
                jsonObject.add("keyframe_type", context.serialize(src.type));
                jsonObject.addProperty("trackIndex", src.trackIndex);
                return jsonObject;
            }
        }
    }

    /** Blocks put into or taken out of the build clip at this place. */
    record EditBuild(int trackIndex, int tick, com.moulberry.flashback.worldbuild.BuildDelta delta) implements EditorSceneHistoryAction {
        @Override
        public void apply(EditorScene editorScene) {
            if (this.trackIndex < editorScene.keyframeTracks.size()) {
                KeyframeTrack track = editorScene.keyframeTracks.get(this.trackIndex);
                if (track.keyframesByTick.get(this.tick) instanceof com.moulberry.flashback.keyframe.impl.BuildKeyframe clip) {
                    var edited = (com.moulberry.flashback.keyframe.impl.BuildKeyframe) clip.copy();
                    edited.blocks = this.delta.applyTo(clip.blocks);
                    track.keyframesByTick.put(this.tick, edited);
                }
            }
        }

        public static class TypeAdapter implements JsonSerializer<EditBuild>, JsonDeserializer<EditBuild> {
            @Override
            public EditBuild deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
                JsonObject jsonObject = json.getAsJsonObject();
                return new EditBuild(jsonObject.get("trackIndex").getAsInt(), jsonObject.get("tick").getAsInt(),
                    com.moulberry.flashback.worldbuild.BuildDelta.load(jsonObject.getAsJsonObject("delta")));
            }

            @Override
            public JsonElement serialize(EditBuild src, Type typeOfSrc, JsonSerializationContext context) {
                JsonObject jsonObject = new JsonObject();
                jsonObject.addProperty("action_type", "edit_build");
                jsonObject.addProperty("trackIndex", src.trackIndex);
                jsonObject.addProperty("tick", src.tick);
                jsonObject.add("delta", src.delta.save());
                return jsonObject;
            }
        }
    }

    /**
     * How the recordings on the timeline are cut up, see {@link com.moulberry.flashback.project.ProjectTrim}. That is
     * not part of a scene, but it is undone and redone with the same keys as everything else in the editor.
     */
    record SetRecordingCuts(java.util.List<com.moulberry.flashback.project.RecordingCuts> cuts) implements EditorSceneHistoryAction {
        public SetRecordingCuts {
            cuts = java.util.List.copyOf(cuts);
        }

        @Override
        public void apply(EditorScene editorScene) {
            com.moulberry.flashback.project.ProjectTrim.setAll(this.cuts);
        }

        public static class TypeAdapter implements JsonSerializer<SetRecordingCuts>, JsonDeserializer<SetRecordingCuts> {
            @Override
            public SetRecordingCuts deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
                java.util.List<com.moulberry.flashback.project.RecordingCuts> cuts = new java.util.ArrayList<>();
                for (JsonElement element : json.getAsJsonObject().getAsJsonArray("recordings")) {
                    cuts.add(com.moulberry.flashback.project.RecordingCuts.read(element.getAsJsonObject(), Integer.MAX_VALUE));
                }
                return new SetRecordingCuts(cuts);
            }

            @Override
            public JsonElement serialize(SetRecordingCuts src, Type typeOfSrc, JsonSerializationContext context) {
                JsonObject jsonObject = new JsonObject();
                jsonObject.addProperty("action_type", "set_recording_cuts");
                com.google.gson.JsonArray recordings = new com.google.gson.JsonArray();
                for (com.moulberry.flashback.project.RecordingCuts cuts : src.cuts) {
                    JsonObject recording = new JsonObject();
                    cuts.write(recording);
                    recordings.add(recording);
                }
                jsonObject.add("recordings", recordings);
                return jsonObject;
            }
        }
    }

    /** What a track looks like in the list: shown or not, its own name and its own colour. */
    record SetTrackLook(int trackIndex, boolean enabled, String customName, int customColour) implements EditorSceneHistoryAction {
        @Override
        public void apply(EditorScene editorScene) {
            if (this.trackIndex >= 0 && this.trackIndex < editorScene.keyframeTracks.size()) {
                KeyframeTrack keyframeTrack = editorScene.keyframeTracks.get(this.trackIndex);
                keyframeTrack.enabled = this.enabled;
                keyframeTrack.customName = this.customName;
                keyframeTrack.customColour = this.customColour;
                keyframeTrack.nameEditField = null;
            }
        }

        public static class TypeAdapter implements JsonSerializer<SetTrackLook>, JsonDeserializer<SetTrackLook> {
            @Override
            public SetTrackLook deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
                JsonObject jsonObject = json.getAsJsonObject();
                return new SetTrackLook(jsonObject.get("trackIndex").getAsInt(), jsonObject.get("enabled").getAsBoolean(),
                    jsonObject.has("customName") ? jsonObject.get("customName").getAsString() : null,
                    jsonObject.has("customColour") ? jsonObject.get("customColour").getAsInt() : 0);
            }

            @Override
            public JsonElement serialize(SetTrackLook src, Type typeOfSrc, JsonSerializationContext context) {
                JsonObject jsonObject = new JsonObject();
                jsonObject.addProperty("action_type", "set_track_look");
                jsonObject.addProperty("trackIndex", src.trackIndex);
                jsonObject.addProperty("enabled", src.enabled);
                if (src.customName != null) {
                    jsonObject.addProperty("customName", src.customName);
                }
                if (src.customColour != 0) {
                    jsonObject.addProperty("customColour", src.customColour);
                }
                return jsonObject;
            }
        }
    }

    /** A track taken out of one place in the list and put into another. */
    record MoveTrack(int from, int to) implements EditorSceneHistoryAction {
        @Override
        public void apply(EditorScene editorScene) {
            int size = editorScene.keyframeTracks.size();
            if (this.from >= 0 && this.from < size && this.to >= 0 && this.to < size && this.from != this.to) {
                editorScene.keyframeTracks.add(this.to, editorScene.keyframeTracks.remove(this.from));
            }
        }

        public static class TypeAdapter implements JsonSerializer<MoveTrack>, JsonDeserializer<MoveTrack> {
            @Override
            public MoveTrack deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
                JsonObject jsonObject = json.getAsJsonObject();
                return new MoveTrack(jsonObject.get("from").getAsInt(), jsonObject.get("to").getAsInt());
            }

            @Override
            public JsonElement serialize(MoveTrack src, Type typeOfSrc, JsonSerializationContext context) {
                JsonObject jsonObject = new JsonObject();
                jsonObject.addProperty("action_type", "move_track");
                jsonObject.addProperty("from", src.from);
                jsonObject.addProperty("to", src.to);
                return jsonObject;
            }
        }
    }

    /** The part of the timeline that is rendered, between the "in" and the "out" point. */
    record SetExportRange(int start, int end) implements EditorSceneHistoryAction {
        @Override
        public void apply(EditorScene editorScene) {
            editorScene.exportStartTicks = this.start;
            editorScene.exportEndTicks = this.end;
        }

        public static class TypeAdapter implements JsonSerializer<SetExportRange>, JsonDeserializer<SetExportRange> {
            @Override
            public SetExportRange deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
                JsonObject jsonObject = json.getAsJsonObject();
                return new SetExportRange(jsonObject.get("start").getAsInt(), jsonObject.get("end").getAsInt());
            }

            @Override
            public JsonElement serialize(SetExportRange src, Type typeOfSrc, JsonSerializationContext context) {
                JsonObject jsonObject = new JsonObject();
                jsonObject.addProperty("action_type", "set_export_range");
                jsonObject.addProperty("start", src.start);
                jsonObject.addProperty("end", src.end);
                return jsonObject;
            }
        }
    }

    class TypeAdapter implements JsonSerializer<EditorSceneHistoryAction>, JsonDeserializer<EditorSceneHistoryAction> {
        @Override
        public EditorSceneHistoryAction deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
            JsonObject jsonObject = json.getAsJsonObject();
            String type = jsonObject.get("action_type").getAsString();
            return switch (type) {
                case "set_keyframe" -> context.deserialize(json, SetKeyframe.class);
                case "remove_keyframe" -> context.deserialize(json, RemoveKeyframe.class);
                case "add_track" -> context.deserialize(json, AddTrack.class);
                case "remove_track" -> context.deserialize(json, RemoveTrack.class);
                case "edit_build" -> context.deserialize(json, EditBuild.class);
                case "set_recording_cuts" -> context.deserialize(json, SetRecordingCuts.class);
                case "set_track_look" -> context.deserialize(json, SetTrackLook.class);
                case "move_track" -> context.deserialize(json, MoveTrack.class);
                case "set_export_range" -> context.deserialize(json, SetExportRange.class);
                default -> throw new IllegalStateException("Unknown action type: " + type);
            };
        }

        @Override
        public JsonElement serialize(EditorSceneHistoryAction src, Type typeOfSrc, JsonSerializationContext context) {
            JsonObject jsonObject;
            switch (src) {
                case SetKeyframe setKeyframe -> {
                    jsonObject = (JsonObject) context.serialize(setKeyframe);
                    jsonObject.addProperty("action_type", "set_keyframe");
                }
                case RemoveKeyframe removeKeyframe -> {
                    jsonObject = (JsonObject) context.serialize(removeKeyframe);
                    jsonObject.addProperty("action_type", "remove_keyframe");
                }
                case AddTrack addTrack -> {
                    jsonObject = (JsonObject) context.serialize(addTrack);
                    jsonObject.addProperty("action_type", "add_track");
                }
                case RemoveTrack removeTrack -> {
                    jsonObject = (JsonObject) context.serialize(removeTrack);
                    jsonObject.addProperty("action_type", "remove_track");
                }
                case EditBuild editBuild -> jsonObject = (JsonObject) context.serialize(editBuild);
                case SetRecordingCuts setRecordingCuts -> jsonObject = (JsonObject) context.serialize(setRecordingCuts);
                case SetTrackLook setTrackLook -> jsonObject = (JsonObject) context.serialize(setTrackLook);
                case MoveTrack moveTrack -> jsonObject = (JsonObject) context.serialize(moveTrack);
                case SetExportRange setExportRange -> jsonObject = (JsonObject) context.serialize(setExportRange);
                default -> throw new IllegalStateException("Unknown action type: " + src.getClass());
            }
            return jsonObject;
        }
    }

}
