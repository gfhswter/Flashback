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
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

/**
 * Which projects are versions of the same TikTok.
 * <p>
 * A version is an ordinary {@link ReplayProject} with a number and a note; the projects themselves are never touched,
 * everything here lives in {@value #FILE_NAME}. The same file remembers what was put aside to be looked at later.
 */
public final class TikToks {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public static final String FILE_NAME = "tiktoks.json";
    public static final int MAX_NOTE_LENGTH = 80;

    /** {@code note}: what is different in this version, may be empty. */
    public record Version(UUID project, int number, String note) {}

    public static final class TikTok {
        public final UUID id;
        private String name;
        /** The newest (highest number) first. */
        private final List<Version> versions = new ArrayList<>();

        private TikTok(UUID id, String name) {
            this.id = id;
            this.name = name;
        }

        public String name() {
            return this.name;
        }

        public List<Version> versions() {
            return Collections.unmodifiableList(this.versions);
        }

        @Nullable
        public Version version(@Nullable UUID project) {
            for (Version version : this.versions) {
                if (version.project().equals(project)) return version;
            }
            return null;
        }

        /** Numbers are not used again while a higher one exists, so a version keeps its number for good. */
        public int nextNumber() {
            int highest = 0;
            for (Version version : this.versions) highest = Math.max(highest, version.number());
            return highest + 1;
        }

        private void sort() {
            this.versions.sort(Comparator.comparingInt(Version::number).reversed());
        }
    }

    private final Path file;
    private final List<TikTok> tiktoks = new ArrayList<>();
    /** Projects and recordings put aside, by the keys the groups and tags use. */
    private final LinkedHashSet<String> review = new LinkedHashSet<>();
    /** The two folding rows of the list. */
    public boolean looseCollapsed = false;
    public boolean reviewCollapsed = true;

    private TikToks(Path file) {
        this.file = file;
    }

    public static TikToks load() {
        return load(Flashback.getDataDirectory().resolve(FILE_NAME));
    }

    /** Never fails: a missing file means no TikToks, a damaged one is kept aside and replaced by an empty list. */
    public static TikToks load(Path file) {
        TikToks result = new TikToks(file);
        if (!Files.isRegularFile(file)) {
            return result;
        }
        try {
            JsonObject root = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject.class);
            if (root == null) throw new JsonParseException("empty file");
            result.read(root);
        } catch (IOException | RuntimeException exception) {
            Flashback.LOGGER.error("Unable to read the TikToks in {}", file, exception);
            result.tiktoks.clear();
            result.review.clear();
            try {
                Files.copy(file, file.resolveSibling(file.getFileName() + ".damaged"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {}
        }
        return result;
    }

    private void read(JsonObject root) {
        if (root.has("looseCollapsed")) this.looseCollapsed = root.get("looseCollapsed").getAsBoolean();
        if (root.has("reviewCollapsed")) this.reviewCollapsed = root.get("reviewCollapsed").getAsBoolean();
        if (root.has("tiktoks")) {
            for (JsonElement element : root.getAsJsonArray("tiktoks")) {
                JsonObject json = element.getAsJsonObject();
                TikTok tiktok = new TikTok(UUID.fromString(json.get("id").getAsString()), json.get("name").getAsString());
                for (JsonElement versionElement : json.getAsJsonArray("versions")) {
                    JsonObject version = versionElement.getAsJsonObject();
                    UUID project = UUID.fromString(version.get("project").getAsString());
                    // A project is a version of one TikTok only
                    if (this.of(project) == null && tiktok.version(project) == null) {
                        tiktok.versions.add(new Version(project, version.get("number").getAsInt(),
                            version.has("note") ? version.get("note").getAsString() : ""));
                    }
                }
                tiktok.sort();
                this.tiktoks.add(tiktok);
            }
        }
        if (root.has("review")) {
            for (JsonElement element : root.getAsJsonArray("review")) this.review.add(element.getAsString());
        }
    }

    /** When the list was last written, to notice a version that somebody else put in. 0 without a list. */
    public static long lastWritten() {
        try {
            return Files.getLastModifiedTime(Flashback.getDataDirectory().resolve(FILE_NAME)).toMillis();
        } catch (IOException exception) {
            return 0;
        }
    }

    /** Atomic, so a crash mid-write never loses the list. */
    public void save() throws IOException {
        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        JsonArray list = new JsonArray();
        for (TikTok tiktok : this.tiktoks) {
            JsonObject json = new JsonObject();
            json.addProperty("id", tiktok.id.toString());
            json.addProperty("name", tiktok.name);
            JsonArray versions = new JsonArray();
            for (Version version : tiktok.versions) {
                JsonObject versionJson = new JsonObject();
                versionJson.addProperty("project", version.project().toString());
                versionJson.addProperty("number", version.number());
                versionJson.addProperty("note", version.note());
                versions.add(versionJson);
            }
            json.add("versions", versions);
            list.add(json);
        }
        root.add("tiktoks", list);
        JsonArray reviewed = new JsonArray();
        this.review.forEach(reviewed::add);
        root.add("review", reviewed);
        root.addProperty("looseCollapsed", this.looseCollapsed);
        root.addProperty("reviewCollapsed", this.reviewCollapsed);

        Path folder = this.file.getParent();
        Files.createDirectories(folder);
        Path temporary = Files.createTempFile(folder, "tiktoks-", ".tmp");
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

    /** Saves and logs a failure. Returns false when the file could not be written. */
    public boolean trySave() {
        try {
            this.save();
            return true;
        } catch (IOException | RuntimeException exception) {
            Flashback.LOGGER.error("Unable to save the TikToks in {}", this.file, exception);
            return false;
        }
    }

    public List<TikTok> all() {
        return Collections.unmodifiableList(this.tiktoks);
    }

    @Nullable
    public TikTok get(@Nullable UUID id) {
        for (TikTok tiktok : this.tiktoks) {
            if (tiktok.id.equals(id)) return tiktok;
        }
        return null;
    }

    @Nullable
    public TikTok byName(String name) {
        for (TikTok tiktok : this.tiktoks) {
            if (tiktok.name.equalsIgnoreCase(name)) return tiktok;
        }
        return null;
    }

    /** The TikTok a project is a version of, null for a project on its own. */
    @Nullable
    public TikTok of(@Nullable UUID project) {
        for (TikTok tiktok : this.tiktoks) {
            if (tiktok.version(project) != null) return tiktok;
        }
        return null;
    }

    public TikTok create(String name) {
        TikTok tiktok = new TikTok(UUID.randomUUID(), name);
        this.tiktoks.add(tiktok);
        return tiktok;
    }

    public void rename(TikTok tiktok, String name) {
        tiktok.name = name;
    }

    /** Only one without versions can go. */
    public boolean removeEmpty(TikTok tiktok) {
        return tiktok.versions.isEmpty() && this.tiktoks.remove(tiktok);
    }

    /** Makes a project the next version of a TikTok, taking it out of where it was. */
    public Version add(TikTok tiktok, UUID project, String note) {
        this.removeVersion(project);
        this.review.remove(projectKey(project));
        Version version = new Version(project, tiktok.nextNumber(), cleanNote(note));
        tiktok.versions.add(version);
        tiktok.sort();
        return version;
    }

    /** The project itself stays. */
    public void removeVersion(UUID project) {
        for (TikTok tiktok : this.tiktoks) tiktok.versions.removeIf(version -> version.project().equals(project));
    }

    public void setNote(UUID project, String note) {
        for (TikTok tiktok : this.tiktoks) {
            tiktok.versions.replaceAll(version -> version.project().equals(project)
                ? new Version(project, version.number(), cleanNote(note)) : version);
        }
    }

    // ---- Put aside ----

    public static String projectKey(UUID project) {
        return "project:" + project;
    }

    public boolean inReview(@Nullable String key) {
        return key != null && this.review.contains(key);
    }

    public void setReview(@Nullable String key, boolean aside) {
        if (key != null) {
            if (aside) this.review.add(key);
            else this.review.remove(key);
        }
    }

    public static String cleanNote(String raw) {
        String note = raw.replaceAll("\\p{Cntrl}", " ").trim();
        return note.length() > MAX_NOTE_LENGTH ? note.substring(0, MAX_NOTE_LENGTH).trim() : note;
    }
}
