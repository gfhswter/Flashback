package com.moulberry.flashback.review;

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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** The notes of one project (or recording): flashback/review/&lt;id&gt;.json, with the pictures in a folder next to it. */
public final class ReviewNotes {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    public int version = 1;
    /** The project whose notes were taken over here, null when there is none. */
    public UUID previous;
    public List<ReviewNote> notes = new ArrayList<>();

    private transient UUID project;
    private transient long modified;
    /** The last change is only here: the file could not be written. */
    private transient boolean unsaved;
    /** Each note as it was when this and the file were last the same. */
    private transient Map<UUID, JsonObject> known = new HashMap<>();

    public static Path folder() {
        return Flashback.getDataDirectory().resolve("review");
    }

    private static Path file(UUID project) {
        return folder().resolve(project + ".json");
    }

    /** Never fails: no file means no notes, a damaged one is kept aside. */
    public static ReviewNotes load(UUID project) {
        Path file = file(project);
        ReviewNotes result = null;
        long modified = modified(file);
        if (modified != 0) {
            try {
                result = GSON.fromJson(read(file), ReviewNotes.class);
                if (result == null) throw new JsonParseException("empty file");
            } catch (IOException exception) {
                // Somebody else holds it. The notes are there, so it is not taken for read: the next look tries again
                Flashback.LOGGER.warn("Unable to read the notes in {} now", file, exception);
                modified = -1;
            } catch (RuntimeException exception) {
                Flashback.LOGGER.error("Unable to read the notes in {}", file, exception);
                result = null;
                try {
                    Files.copy(file, file.resolveSibling(file.getFileName() + ".damaged"), StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ignored) {}
            }
        }
        if (result == null) result = new ReviewNotes();
        if (result.notes == null) result.notes = new ArrayList<>();
        result.notes.removeIf(note -> note == null || !note.repair());
        result.project = project;
        result.modified = modified;
        result.known = result.snapshot();
        return result;
    }

    private interface FileWork<T> {
        T run() throws IOException;
    }

    /** On Windows a file that the app or Claude has open at this moment can't be read or replaced. It is soon over. */
    private static <T> T patiently(FileWork<T> work) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                return work.run();
            } catch (java.nio.file.NoSuchFileException | AtomicMoveNotSupportedException exception) {
                throw exception;
            } catch (IOException exception) {
                if (attempt >= 8) throw exception;
                java.util.concurrent.locks.LockSupport.parkNanos("waiting for the file of the notes", 10_000_000L);
            }
        }
    }

    private static String read(Path file) throws IOException {
        return patiently(() -> Files.readString(file, StandardCharsets.UTF_8));
    }

    /** Tries again what could not be saved. True when there is nothing left to save. */
    boolean settle() {
        return !this.unsaved || this.save();
    }

    private static long modified(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return 0;
        }
    }

    /** Whether something else wrote the file since this was read or saved. */
    boolean changedOnDisk() {
        return modified(file(this.project)) != this.modified;
    }

    public UUID project() {
        return this.project;
    }

    private Map<UUID, JsonObject> snapshot() {
        Map<UUID, JsonObject> all = new HashMap<>();
        for (ReviewNote note : this.notes) all.put(note.id, GSON.toJsonTree(note).getAsJsonObject());
        return all;
    }

    /**
     * What goes into the file: the file as it is now with only that changed that was changed here. The app and Claude
     * write into it too, also while the user is still typing in the game.
     */
    private JsonObject merged(Path file) throws IOException {
        JsonObject mine = GSON.toJsonTree(this).getAsJsonObject();
        JsonObject disk = null;
        if (Files.exists(file)) {
            try {
                disk = GSON.fromJson(read(file), JsonObject.class);
            } catch (JsonParseException exception) {
                // load() has put a damaged file aside
                Flashback.LOGGER.warn("The notes in {} can't be read, they are written anew", file);
            }
        }
        if (disk == null) return mine;

        JsonArray result = new JsonArray();
        Set<UUID> there = new HashSet<>();
        Set<Integer> numbers = new HashSet<>();
        int highest = 0;
        if (disk.get("notes") instanceof JsonArray list) {
            for (JsonElement element : list) {
                UUID id = null;
                if (element instanceof JsonObject object) {
                    try {
                        id = UUID.fromString(object.get("id").getAsString());
                        int number = object.get("number").getAsInt();
                        numbers.add(number);
                        highest = Math.max(highest, number);
                    } catch (RuntimeException ignored) {}
                    ReviewNote note = id == null ? null : this.get(id);
                    if (note != null) {
                        there.add(id);
                        change(object, this.known.get(id), GSON.toJsonTree(note).getAsJsonObject());
                    }
                }
                result.add(element);
            }
        }
        for (ReviewNote note : this.notes) {
            if (there.contains(note.id)) continue;
            if (!numbers.add(note.number)) {
                // Somebody else's new note got this number first
                for (ReviewNote other : this.notes) highest = Math.max(highest, other.number);
                note.number = ++highest;
                numbers.add(note.number);
            }
            result.add(GSON.toJsonTree(note));
        }
        for (Map.Entry<String, JsonElement> entry : mine.entrySet()) {
            if (!entry.getKey().equals("notes")) disk.add(entry.getKey(), entry.getValue());
        }
        disk.add("notes", result);
        return disk;
    }

    /** Puts into {@code target} what is different in {@code now} than it was {@code before}. */
    private static void change(JsonObject target, @Nullable JsonObject before, JsonObject now) {
        Set<String> keys = new HashSet<>(now.keySet());
        if (before != null) keys.addAll(before.keySet());
        for (String key : keys) {
            JsonElement value = now.get(key);
            if (before != null && Objects.equals(value, before.get(key))) continue;
            if (value == null) target.remove(key);
            else target.add(key, value);
        }
    }

    /** Takes in what others wrote. The notes that are held somewhere stay the same objects. */
    private void take(JsonObject written) {
        ReviewNotes file = GSON.fromJson(written, ReviewNotes.class);
        List<ReviewNote> all = new ArrayList<>();
        for (ReviewNote note : file.notes) {
            if (note == null || !note.repair()) continue;
            ReviewNote mine = this.get(note.id);
            if (mine != null) mine.become(note);
            all.add(mine == null ? note : mine);
        }
        this.notes.clear();
        this.notes.addAll(all);
    }

    /** Atomic, and leaves alone what others wrote meanwhile. A failure is logged; returns false then. */
    public boolean save() {
        Path file = file(this.project);
        Path temporary = null;
        try {
            Files.createDirectories(folder());
            JsonObject written = this.merged(file);
            temporary = Files.createTempFile(folder(), "notes-", ".tmp");
            Files.writeString(temporary, GSON.toJson(written), StandardCharsets.UTF_8);
            try {
                Path source = temporary;
                patiently(() -> Files.move(source, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING));
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            this.modified = modified(file);
            this.take(written);
            this.known = this.snapshot();
            COUNTS.remove(this.project);
            this.unsaved = false;
            return true;
        } catch (IOException | RuntimeException exception) {
            this.unsaved = true;
            Flashback.LOGGER.error("Unable to save the notes in {}", file, exception);
            return false;
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {}
            }
        }
    }

    /** Those that are not wiped off, in the order they are in the video. */
    public List<ReviewNote> shown() {
        List<ReviewNote> list = new ArrayList<>();
        for (ReviewNote note : this.notes) if (note.status != ReviewNote.Status.REMOVED) list.add(note);
        list.sort(Comparator.<ReviewNote>comparingInt(note -> note.tick).thenComparingInt(note -> note.number));
        return list;
    }

    public @Nullable ReviewNote get(UUID id) {
        for (ReviewNote note : this.notes) if (note.id.equals(id)) return note;
        return null;
    }

    public @Nullable ReviewNote byNumber(int number) {
        for (ReviewNote note : this.notes) if (note.number == number && note.status != ReviewNote.Status.REMOVED) return note;
        return null;
    }

    public ReviewNote add(ReviewNote note) {
        note.number = 1 + this.notes.stream().mapToInt(other -> other.number).max().orElse(0);
        this.notes.add(note);
        return note;
    }

    /**
     * Takes the notes of an older version over that are not settled yet: here they are done and wait for a look.
     * {@code answers}: what was done about each, by its number. A note without one stays to do.
     */
    public int takeOver(ReviewNotes older, Map<Integer, String> answers) {
        int count = 0;
        for (ReviewNote note : older.shown()) {
            if (note.status == ReviewNote.Status.OK || this.get(note.id) != null) continue;
            ReviewNote copy = GSON.fromJson(GSON.toJson(note), ReviewNote.class);
            String answer = answers.get(note.number);
            if (answer != null) {
                copy.answer = answer;
                copy.status = ReviewNote.Status.DONE;
            }
            if (this.byNumber(copy.number) != null) this.add(copy);
            else this.notes.add(copy);
            count++;
        }
        this.previous = older.project;
        return count;
    }

    // ---- For the list of versions ----

    /** {@code todo}: still to do, {@code check}: done, waiting for a look. */
    public record Count(int todo, int check, long modified, List<ReviewNote> shown) {}

    private static final Map<UUID, Count> COUNTS = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> ASKED = new ConcurrentHashMap<>();

    /** Cheap enough for every frame: the disk is only looked at once a second. */
    public static Count count(UUID project) {
        long now = System.currentTimeMillis();
        Count known = COUNTS.get(project);
        if (known != null && now - ASKED.getOrDefault(project, 0L) < 1000) return known;
        ASKED.put(project, now);
        long modified = modified(file(project));
        if (known == null || known.modified != modified) {
            List<ReviewNote> shown = modified == 0 ? List.of() : load(project).shown();
            int todo = 0, check = 0;
            for (ReviewNote note : shown) {
                if (note.status.open()) todo++;
                else if (note.status == ReviewNote.Status.DONE) check++;
            }
            known = new Count(todo, check, modified, shown);
            COUNTS.put(project, known);
        }
        return known;
    }
}
