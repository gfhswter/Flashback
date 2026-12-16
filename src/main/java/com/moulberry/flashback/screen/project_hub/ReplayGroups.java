package com.moulberry.flashback.screen.project_hub;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.project.ReplayProject;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The groups of the project hub. A group holds projects and recordings together.
 * <p>
 * The files stay where they are, only their names are kept in {@value #FILE_NAME}. Nothing but the hub reads it.
 */
public final class ReplayGroups {
    private static final Logger LOGGER = Flashback.LOGGER;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public static final String FILE_NAME = "project_groups.json";
    private static final String RECORDING = "recording:";
    private static final String PROJECT = "project:";
    public static final int MAX_NAME_LENGTH = 48;
    /** The collapsed state of the recordings that are in no group. */
    private static final String UNGROUPED_KEY = "";

    private final Path file;
    private final List<String> groups = new ArrayList<>();
    /** File name of a recording → its group. */
    private final Map<String, String> members = new LinkedHashMap<>();
    private final Set<String> collapsed = new HashSet<>();

    private ReplayGroups(Path file) {
        this.file = file;
    }

    public static ReplayGroups load() {
        return load(new ReplayGroups(Flashback.getDataDirectory().resolve(FILE_NAME)));
    }

    /** A recording by its place in the replays folder. */
    static String recordingKey(Path path) {
        Path folder = Flashback.getReplayFolder().toAbsolutePath().normalize();
        Path absolute = path.toAbsolutePath().normalize();
        return RECORDING + (absolute.startsWith(folder) ? folder.relativize(absolute) : absolute).toString().replace('\\', '/');
    }

    static String projectKey(java.util.UUID uuid) {
        return PROJECT + uuid;
    }

    private static boolean isValidKey(@Nullable String key) {
        return key != null && (key.startsWith(RECORDING) || key.startsWith(PROJECT));
    }

    private static boolean stillExists(String key) {
        try {
            if (key.startsWith(RECORDING)) {
                return Files.exists(Flashback.getReplayFolder().resolve(key.substring(RECORDING.length())));
            }
            return Files.exists(ReplayProject.getProjectsFolder().resolve(key.substring(PROJECT.length())).resolve(ReplayProject.FILE_NAME));
        } catch (java.nio.file.InvalidPathException e) {
            return false;
        }
    }

    /** Never fails: a missing file means no groups, a damaged one is kept aside and replaced by an empty list. */
    private static ReplayGroups load(ReplayGroups groups) {
        if (!Files.isRegularFile(groups.file)) {
            return groups;
        }
        try {
            JsonObject root = GSON.fromJson(Files.readString(groups.file, StandardCharsets.UTF_8), JsonObject.class);
            if (root == null) throw new JsonParseException("empty file");
            groups.read(root);
        } catch (IOException | RuntimeException exception) {
            LOGGER.error("Unable to read the recording groups in {}", groups.file, exception);
            groups.groups.clear();
            groups.members.clear();
            groups.collapsed.clear();
            try {
                Files.copy(groups.file, groups.file.resolveSibling(groups.file.getFileName() + ".damaged"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {}
        }
        return groups;
    }

    /** A value of the wrong type is skipped on its own, the rest of the file still counts. */
    private void read(JsonObject root) {
        if (isTrue(root.get("ungroupedCollapsed"))) {
            this.collapsed.add(UNGROUPED_KEY);
        }
        JsonArray list = root.has("groups") && root.get("groups").isJsonArray() ? root.getAsJsonArray("groups") : new JsonArray();
        for (JsonElement element : list) {
            if (!element.isJsonObject()) continue;
            JsonObject group = element.getAsJsonObject();
            String name = cleanName(string(group.get("name")));
            if (name == null) continue;
            // The same group twice (in other letters too): one group with the recordings of both
            String existing = this.find(name);
            if (existing == null) {
                this.groups.add(name);
                existing = name;
            }
            if (isTrue(group.get("collapsed"))) {
                this.collapsed.add(existing);
            }
            if (group.has("items") && group.get("items").isJsonArray()) {
                for (JsonElement recording : group.getAsJsonArray("items")) {
                    String fileName = string(recording);
                    if (fileName != null && isValidKey(fileName)) {
                        this.members.putIfAbsent(fileName, existing);
                    }
                }
            }
        }
    }

    @Nullable
    private static String string(@Nullable JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString() ? element.getAsString() : null;
    }

    private static boolean isTrue(@Nullable JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean() && element.getAsBoolean();
    }

    /**
     * Writes the file, leaving out recordings that no longer exist (deleted outside the game). Atomic, so a crash
     * mid-write never loses the groups.
     */
    public void save() throws IOException {
        Path folder = this.file.getParent();
        this.members.keySet().removeIf(key -> !stillExists(key));
        this.collapsed.removeIf(name -> !name.equals(UNGROUPED_KEY) && !this.groups.contains(name));

        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        root.addProperty("ungroupedCollapsed", this.collapsed.contains(UNGROUPED_KEY));
        JsonArray list = new JsonArray();
        for (String name : this.groups) {
            JsonObject group = new JsonObject();
            group.addProperty("name", name);
            group.addProperty("collapsed", this.collapsed.contains(name));
            JsonArray recordings = new JsonArray();
            for (String fileName : this.members(name)) recordings.add(fileName);
            group.add("items", recordings);
            list.add(group);
        }
        root.add("groups", list);

        Files.createDirectories(folder);
        Path temporary = Files.createTempFile(folder, "project_groups-", ".tmp");
        try {
            Files.writeString(temporary, GSON.toJson(root), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, this.file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, this.file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Saves and logs a failure; the groups in memory stay as they are. Returns false when the file could not be written. */
    public boolean trySave() {
        try {
            this.save();
            return true;
        } catch (IOException | RuntimeException exception) {
            LOGGER.error("Unable to save the recording groups in {}", this.file, exception);
            return false;
        }
    }

    // ---- reading ----------------------------------------------------------------------------------------------

    public List<String> groups() {
        return Collections.unmodifiableList(this.groups);
    }

    public boolean isEmpty() {
        return this.groups.isEmpty();
    }

    @Nullable
    public String groupOf(String fileName) {
        return this.members.get(fileName);
    }

    /** The file names in a group, in the order they were added. */
    public List<String> members(String group) {
        List<String> list = new ArrayList<>();
        for (Map.Entry<String, String> entry : this.members.entrySet()) {
            if (entry.getValue().equals(group)) list.add(entry.getKey());
        }
        return list;
    }

    /** {@code group} null: the recordings in no group. */
    public boolean isCollapsed(@Nullable String group) {
        return this.collapsed.contains(group == null ? UNGROUPED_KEY : group);
    }

    /** The existing group with this name, ignoring letter case, or null. */
    @Nullable
    public String find(String name) {
        for (String group : this.groups) {
            if (group.equalsIgnoreCase(name)) return group;
        }
        return null;
    }

    // ---- changes (call save afterwards) ---------------------------------------------------------------------------

    /** Returns the group's name as stored, or null for a blank name. An existing group (any letter case) is returned as it is. */
    @Nullable
    public String create(String rawName) {
        String name = cleanName(rawName);
        if (name == null) return null;
        String existing = this.find(name);
        if (existing != null) return existing;
        this.groups.add(name);
        return name;
    }

    /** False when the new name is blank or another group already has it. */
    public boolean rename(String group, String rawName) {
        String name = cleanName(rawName);
        int index = this.groups.indexOf(group);
        if (name == null || index < 0) return false;
        String existing = this.find(name);
        if (existing != null && !existing.equals(group)) return false;
        this.groups.set(index, name);
        this.members.replaceAll((fileName, member) -> member.equals(group) ? name : member);
        if (this.collapsed.remove(group)) this.collapsed.add(name);
        return true;
    }

    /** The recordings of the group stay, in no group. Nothing on disk is deleted. */
    public void remove(String group) {
        this.groups.remove(group);
        this.members.values().removeIf(member -> member.equals(group));
        this.collapsed.remove(group);
    }

    /** {@code group} null takes the recording out of its group; a group that does not exist yet is created. */
    public void assign(String fileName, @Nullable String group) {
        if (fileName == null || !isValidKey(fileName)) return;
        if (group == null) {
            this.members.remove(fileName);
            return;
        }
        String name = this.create(group);
        if (name == null) {
            this.members.remove(fileName);
        } else {
            this.members.remove(fileName);
            this.members.put(fileName, name);
        }
    }

    public void setCollapsed(@Nullable String group, boolean value) {
        String key = group == null ? UNGROUPED_KEY : group;
        if (value) this.collapsed.add(key);
        else this.collapsed.remove(key);
    }

    /** {@code base}, or {@code base (2)}, {@code base (3)}… when that name is taken. */
    public String uniqueName(String base) {
        String clean = cleanName(base);
        if (clean == null) clean = "Group";
        if (this.find(clean) == null) return clean;
        for (int number = 2; ; number++) {
            String suffix = " (" + number + ")";
            String candidate = trimTo(clean, MAX_NAME_LENGTH - suffix.length()) + suffix;
            if (this.find(candidate) == null) return candidate;
        }
    }

    // ---- names ----------------------------------------------------------------------------------------------------

    /** Trimmed, without control characters, at most {@value #MAX_NAME_LENGTH} characters; null when nothing is left. */
    @Nullable
    public static String cleanName(@Nullable String raw) {
        if (raw == null) return null;
        String name = raw.replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").trim();
        name = trimTo(name, MAX_NAME_LENGTH);
        return name.isEmpty() ? null : name;
    }

    private static String trimTo(String text, int length) {
        if (text.length() <= length) return text;
        int end = length;
        // Never cut a surrogate pair in half
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end).trim();
    }

    /** The search text names the group itself, so all its recordings are listed. */
    public static boolean nameMatches(String group, String lowerCaseFilter) {
        return !lowerCaseFilter.isEmpty() && group.toLowerCase(Locale.ROOT).contains(lowerCaseFilter);
    }
}
