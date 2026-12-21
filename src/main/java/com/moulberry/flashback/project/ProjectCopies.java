package com.moulberry.flashback.project;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.FlashbackGson;
import com.moulberry.flashback.overdub.OverdubStore;
import org.apache.commons.io.FileUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** A second project that starts as the same thing: recordings, cuts, everything on the timeline and the takes. */
public final class ProjectCopies {
    /** A picture of a project, shown on its card in place of the one of its first recording. */
    public static final String ICON_FILE_NAME = "icon.png";
    private static final String TAKE_SUFFIX = ".nbt.gz";

    private ProjectCopies() {}

    /**
     * Copies a saved project; the original is only read. What the editor holds of it has to be saved before
     * ({@link com.moulberry.flashback.state.EditorStateManager#reset}). The project file is written last, so a copy
     * that failed never shows up.
     */
    public static ReplayProject copy(ReplayProject source, String name) throws IOException {
        ReplayProject copy = ReplayProject.create(name);
        copy.recordings.addAll(source.recordings);
        Path data = Flashback.getDataDirectory();
        Path takes = data.resolve("overdubs").resolve(copy.uuid.toString());
        Path state = data.resolve("editor_states").resolve(copy.uuid + ".json");
        try {
            copyTakes(data.resolve("overdubs").resolve(source.uuid.toString()), takes, copy.uuid);
            copyState(source, copy, state);
            Path icon = source.folder().resolve(ICON_FILE_NAME);
            if (Files.isRegularFile(icon)) {
                Files.createDirectories(copy.folder());
                Files.copy(icon, copy.folder().resolve(ICON_FILE_NAME));
            }
            copy.save();
            return copy;
        } catch (IOException | RuntimeException e) {
            // Only what this copy made: its folders carry an id that nothing else has
            FileUtils.deleteQuietly(takes.toFile());
            FileUtils.deleteQuietly(copy.folder().toFile());
            Files.deleteIfExists(state);
            throw e instanceof IOException io ? io : new IOException(e);
        }
    }

    private static void copyTakes(Path from, Path to, UUID uuid) throws IOException {
        if (!Files.isDirectory(from)) {
            return;
        }
        List<Path> files;
        try (var list = Files.list(from)) {
            files = list.filter(Files::isRegularFile).toList();
        }
        for (Path file : files) {
            String name = file.getFileName().toString();
            if (name.endsWith(TAKE_SUFFIX)) {
                OverdubStore.copyForReplay(file, to.resolve(name), uuid);
            } else if (name.endsWith(".zip")) {
                Files.createDirectories(to);
                Files.copy(file, to.resolve(name));
            }
        }
    }

    private static void copyState(ReplayProject source, ReplayProject copy, Path to) throws IOException {
        Path folder = to.getParent();
        Path from = folder.resolve(source.uuid + ".json");
        if (!Files.isRegularFile(from)) {
            from = folder.resolve(source.uuid + ".json.old");
            if (!Files.isRegularFile(from)) return;
        }
        JsonObject root = FlashbackGson.COMPRESSED.fromJson(Files.readString(from, StandardCharsets.UTF_8), JsonObject.class);
        if (root == null) {
            throw new IOException("Empty editor state " + from);
        }
        // Says whose state it is, else it would be cleaned up as one that belongs to nothing
        JsonArray usedBy = new JsonArray();
        usedBy.add(copy.file().toString());
        root.add("usedByPaths", usedBy);
        Files.writeString(to, FlashbackGson.COMPRESSED.toJson(root), StandardCharsets.UTF_8);
    }
}
