package com.moulberry.flashback.review;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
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
import java.util.List;
import java.util.Map;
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
                result = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), ReviewNotes.class);
                if (result == null) throw new JsonParseException("empty file");
            } catch (IOException | RuntimeException exception) {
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
        return result;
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

    /** Atomic. A failure is logged; returns false then. */
    public boolean save() {
        Path file = file(this.project);
        Path temporary = null;
        try {
            Files.createDirectories(folder());
            temporary = Files.createTempFile(folder(), "notes-", ".tmp");
            Files.writeString(temporary, GSON.toJson(this), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            this.modified = modified(file);
            COUNTS.remove(this.project);
            return true;
        } catch (IOException | RuntimeException exception) {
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
