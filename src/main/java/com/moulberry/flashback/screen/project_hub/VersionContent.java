package com.moulberry.flashback.screen.project_hub;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.FlashbackGson;
import com.moulberry.flashback.keyframe.KeyframeRegistry;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.review.ReviewShots;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * What is on the timeline of a project, to list it without opening the project: {@code elements} are the takes,
 * builds and whatever else is added to the world, {@code edits} the camera, time and sound. {@code shots}: from one cut of
 * the camera to the next, null when that is not known.
 */
record VersionContent(List<Item> elements, List<Item> edits, @Nullable ReviewShots shots) {
    static final VersionContent EMPTY = new VersionContent(List.of(), List.of(), null);
    private static final Set<String> ELEMENT_TYPES = Set.of("OVERDUB", "WORLD_BUILD", "BLOCK_OVERRIDE", "VISIBILITY");

    /** A track. {@code on}: false when it is switched off in the editor. */
    record Item(String name, int colour, boolean on) {}

    /** Reads the disk. An unreadable state counts as an empty one: the editor deals with it when it is opened. */
    static VersionContent read(UUID project, int ticks) {
        Path folder = Flashback.getDataDirectory().resolve("editor_states");
        for (String suffix : new String[]{".json", ".json.old"}) {
            Path file = folder.resolve(project + suffix);
            if (!Files.isRegularFile(file)) continue;
            try {
                JsonObject root = FlashbackGson.COMPRESSED.fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject.class);
                if (root != null) return of(root, ticks);
            } catch (Exception e) {
                Flashback.LOGGER.warn("Unable to read what is in project {}", project, e);
            }
        }
        return EMPTY;
    }

    private static VersionContent of(JsonObject root, int ticks) {
        Map<String, Item> elements = new LinkedHashMap<>();
        Map<String, Item> edits = new LinkedHashMap<>();
        if (root.has("scenes")) {
            for (JsonElement scene : root.getAsJsonArray("scenes")) {
                if (!scene.getAsJsonObject().has("keyframeTracks")) continue;
                for (JsonElement element : scene.getAsJsonObject().getAsJsonArray("keyframeTracks")) {
                    JsonObject track = element.getAsJsonObject();
                    // A track without anything on it is not worth a line
                    if (!track.has("keyframesByTick") || track.getAsJsonObject("keyframesByTick").isEmpty()) continue;
                    String type = track.get("keyframeType").getAsString();
                    String name = track.has("customName") && !track.get("customName").isJsonNull()
                        ? track.get("customName").getAsString() : typeName(type);
                    boolean on = !track.has("enabled") || track.get("enabled").getAsBoolean();
                    int custom = track.has("customColour") ? track.get("customColour").getAsInt() : 0;
                    // Stored the way ImGui has it: red and blue the other way round
                    int colour = custom != 0 ? 0xFF000000 | (custom & 0xFF) << 16 | custom & 0xFF00 | custom >> 16 & 0xFF
                        : HubStyle.groupColour(name);
                    // The same track in several scenes is one line, on when it is on in any of them
                    (ELEMENT_TYPES.contains(type) ? elements : edits).merge(name, new Item(name, colour, on),
                        (a, b) -> new Item(a.name(), a.colour(), a.on() || b.on()));
                }
            }
        }
        return new VersionContent(new ArrayList<>(elements.values()), new ArrayList<>(edits.values()), ReviewShots.of(root, ticks));
    }

    private static String typeName(String id) {
        for (KeyframeType<?> type : KeyframeRegistry.getTypes()) {
            if (type.id().equals(id)) return type.name();
        }
        return id;
    }
}
