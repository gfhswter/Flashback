package com.moulberry.flashback.project;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.moulberry.flashback.Flashback;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Tags of anything that has a name on disk: recordings, projects, and whatever comes later (schematics).
 * <p>
 * An item is named by a key of the form {@code kind:id}, see {@link #key}. The items themselves are never touched, the
 * tags live in {@value #FILE_NAME}. Tags are lower case and have no spaces, so {@code #tag} can be typed in a search.
 */
public final class ItemTags {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public static final String FILE_NAME = "tags.json";
    public static final int MAX_TAG_LENGTH = 24;
    public static final int MAX_TAGS_PER_ITEM = 12;

    private final Path file;
    private final Map<String, LinkedHashSet<String>> tags = new LinkedHashMap<>();

    private ItemTags(Path file) {
        this.file = file;
    }

    public static String key(String kind, String id) {
        return kind + ":" + id;
    }

    public static ItemTags load() {
        return load(Flashback.getDataDirectory().resolve(FILE_NAME));
    }

    /** Never fails: a missing file means no tags, a damaged one is kept aside and replaced by an empty list. */
    public static ItemTags load(Path file) {
        ItemTags tags = new ItemTags(file);
        if (!Files.isRegularFile(file)) {
            return tags;
        }
        try {
            JsonObject root = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject.class);
            if (root == null) throw new JsonParseException("empty file");
            JsonElement items = root.get("items");
            if (items != null && items.isJsonObject()) {
                for (Map.Entry<String, JsonElement> entry : items.getAsJsonObject().entrySet()) {
                    if (!entry.getValue().isJsonArray()) continue;
                    List<String> list = new ArrayList<>();
                    for (JsonElement element : entry.getValue().getAsJsonArray()) {
                        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) list.add(element.getAsString());
                    }
                    tags.set(entry.getKey(), list);
                }
            }
        } catch (IOException | RuntimeException exception) {
            Flashback.LOGGER.error("Unable to read the tags in {}", file, exception);
            tags.tags.clear();
            try {
                Files.copy(file, file.resolveSibling(file.getFileName() + ".damaged"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {}
        }
        return tags;
    }

    /** Atomic, so a crash mid-write never loses the tags. */
    public void save() throws IOException {
        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        JsonObject items = new JsonObject();
        for (Map.Entry<String, LinkedHashSet<String>> entry : this.tags.entrySet()) {
            JsonArray list = new JsonArray();
            entry.getValue().forEach(list::add);
            items.add(entry.getKey(), list);
        }
        root.add("items", items);

        Path folder = this.file.getParent();
        Files.createDirectories(folder);
        Path temporary = Files.createTempFile(folder, "tags-", ".tmp");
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

    /** Saves and logs a failure; the tags in memory stay as they are. Returns false when the file could not be written. */
    public boolean trySave() {
        try {
            this.save();
            return true;
        } catch (IOException | RuntimeException exception) {
            Flashback.LOGGER.error("Unable to save the tags in {}", this.file, exception);
            return false;
        }
    }

    /** The tags of an item in the order they were given; empty for an unknown item. */
    public List<String> of(@Nullable String key) {
        LinkedHashSet<String> set = key == null ? null : this.tags.get(key);
        return set == null ? List.of() : List.copyOf(set);
    }

    /** Replaces the tags of an item. Tags that are not valid are left out, see {@link #clean}. */
    public void set(@Nullable String key, Collection<String> newTags) {
        if (key == null || key.isBlank()) {
            return;
        }
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String raw : newTags) {
            String tag = clean(raw);
            if (tag != null && set.size() < MAX_TAGS_PER_ITEM) set.add(tag);
        }
        if (set.isEmpty()) {
            this.tags.remove(key);
        } else {
            this.tags.put(key, set);
        }
    }

    /** For an item that was deleted. */
    public void forget(@Nullable String key) {
        if (key != null) this.tags.remove(key);
    }

    /** Every tag in use with the number of items that have it: the most used first, then by name. */
    public LinkedHashMap<String, Integer> counts() {
        Map<String, Integer> counts = new TreeMap<>();
        for (LinkedHashSet<String> set : this.tags.values()) {
            for (String tag : set) counts.merge(tag, 1, Integer::sum);
        }
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
        sorted.sort(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder()).thenComparing(Map.Entry.comparingByKey()));
        LinkedHashMap<String, Integer> result = new LinkedHashMap<>();
        sorted.forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return result;
    }

    /**
     * A tag as it is stored: lower case, no leading {@code #}, spaces turned into {@code -}, at most
     * {@value #MAX_TAG_LENGTH} characters. Null when nothing is left.
     */
    @Nullable
    public static String clean(@Nullable String raw) {
        if (raw == null) return null;
        String tag = raw.replaceAll("\\p{Cntrl}", " ").trim().toLowerCase(Locale.ROOT);
        while (tag.startsWith("#")) tag = tag.substring(1).trim();
        tag = tag.replaceAll("[\\s,;]+", "-");
        if (tag.length() > MAX_TAG_LENGTH) {
            int end = MAX_TAG_LENGTH;
            // Never cut a surrogate pair in half
            if (Character.isHighSurrogate(tag.charAt(end - 1))) end--;
            tag = tag.substring(0, end);
        }
        while (tag.endsWith("-")) tag = tag.substring(0, tag.length() - 1);
        return tag.isEmpty() ? null : tag;
    }
}
