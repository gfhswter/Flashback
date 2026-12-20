package com.moulberry.flashback.project;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.FlashbackGson;
import com.moulberry.flashback.record.FlashbackChunkMeta;
import com.moulberry.flashback.record.FlashbackMeta;
import com.moulberry.flashback.record.ReplayMarker;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A project: a name and several recordings that play one after another on a single timeline.
 * <p>
 * Only references are stored, the recordings stay where they are and are never changed. The project has its own id, so
 * it has its own editor state (scenes, keyframes) that has nothing to do with those of the recordings.
 */
public final class ReplayProject {

    public static final String FILE_NAME = "project.json";
    public static final int MAX_NAME_LENGTH = 80;
    private static final int VERSION = 1;

    /**
     * A recording of the project. {@code file} is relative to the replays folder when it is inside it.
     * {@code trimStart} and {@code trimEnd} are the ticks cut away from its start and its end: they stay on the
     * timeline but are not played, see {@link TimelineCuts}.
     */
    public record Recording(String file, @Nullable UUID uuid, String name, int ticks, int trimStart, int trimEnd) {
        public Recording(String file, @Nullable UUID uuid, String name, int ticks) {
            this(file, uuid, name, ticks, 0, 0);
        }

        /** The same recording trimmed like this, as far as its length allows: at least one tick is always left. */
        public Recording withTrim(int trimStart, int trimEnd) {
            int start = Math.max(0, Math.min(this.ticks - 1, trimStart));
            int end = Math.max(0, Math.min(this.ticks - 1 - start, trimEnd));
            return new Recording(this.file, this.uuid, this.name, this.ticks, start, end);
        }

        public boolean isTrimmed() {
            return this.trimStart > 0 || this.trimEnd > 0;
        }

        /** How much of it is in the film. */
        public int playedTicks() {
            return Math.max(0, this.ticks - this.trimStart - this.trimEnd);
        }

        public Path path() {
            return Flashback.getReplayFolder().resolve(this.file).normalize();
        }

        public static Recording of(Path path, FlashbackMeta metadata) {
            Path folder = Flashback.getReplayFolder().toAbsolutePath().normalize();
            Path absolute = path.toAbsolutePath().normalize();
            String file = absolute.startsWith(folder) ? folder.relativize(absolute).toString() : absolute.toString();
            return new Recording(file.replace('\\', '/'), metadata.replayIdentifier, metadata.name, durationOf(metadata));
        }
    }

    /** Why a project can't be opened, ready to be shown. */
    public static final class ProjectException extends Exception {
        private final transient Component reason;

        public ProjectException(Component reason) {
            super(reason.getString());
            this.reason = reason;
        }

        public Component reason() {
            return this.reason;
        }
    }

    public final UUID uuid;
    public String name;
    public long created;
    public long modified;
    public final List<Recording> recordings = new ArrayList<>();

    private ReplayProject(UUID uuid, String name) {
        this.uuid = uuid;
        this.name = name;
    }

    public static ReplayProject create(String name) {
        ReplayProject project = new ReplayProject(UUID.randomUUID(), name);
        project.created = System.currentTimeMillis();
        project.modified = project.created;
        return project;
    }

    // ---- Files ----

    public static Path getProjectsFolder() {
        return Flashback.getDataDirectory().resolve("projects");
    }

    public Path folder() {
        return getProjectsFolder().resolve(this.uuid.toString());
    }

    public Path file() {
        return this.folder().resolve(FILE_NAME);
    }

    public static boolean isProjectFile(Path path) {
        return path.getFileName() != null && path.getFileName().toString().equals(FILE_NAME);
    }

    /** Length as it is played: what the chunks add up to. */
    public static int durationOf(FlashbackMeta metadata) {
        int ticks = 0;
        for (FlashbackChunkMeta chunk : metadata.chunks.values()) {
            ticks += chunk.duration;
        }
        return ticks;
    }

    public int totalTicks() {
        int ticks = 0;
        for (Recording recording : this.recordings) {
            ticks += recording.ticks();
        }
        return ticks;
    }

    /** The length of the film: without what is trimmed away. */
    public int playedTicks() {
        int ticks = 0;
        for (Recording recording : this.recordings) {
            ticks += recording.playedTicks();
        }
        return ticks;
    }

    public int[] lengths() {
        return this.recordings.stream().mapToInt(Recording::ticks).toArray();
    }

    public JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("version", VERSION);
        root.addProperty("uuid", this.uuid.toString());
        root.addProperty("name", this.name);
        root.addProperty("created", this.created);
        root.addProperty("modified", this.modified);
        JsonArray list = new JsonArray();
        for (Recording recording : this.recordings) {
            JsonObject json = new JsonObject();
            json.addProperty("file", recording.file());
            if (recording.uuid() != null) {
                json.addProperty("uuid", recording.uuid().toString());
            }
            json.addProperty("name", recording.name());
            json.addProperty("ticks", recording.ticks());
            if (recording.trimStart() > 0) {
                json.addProperty("trimStart", recording.trimStart());
            }
            if (recording.trimEnd() > 0) {
                json.addProperty("trimEnd", recording.trimEnd());
            }
            list.add(json);
        }
        root.add("recordings", list);
        return root;
    }

    public static ReplayProject fromJson(JsonObject root) {
        ReplayProject project = new ReplayProject(UUID.fromString(root.get("uuid").getAsString()), root.get("name").getAsString());
        project.created = root.has("created") ? root.get("created").getAsLong() : 0;
        project.modified = root.has("modified") ? root.get("modified").getAsLong() : project.created;
        for (JsonElement element : root.getAsJsonArray("recordings")) {
            JsonObject json = element.getAsJsonObject();
            UUID uuid = json.has("uuid") ? UUID.fromString(json.get("uuid").getAsString()) : null;
            String file = json.get("file").getAsString();
            project.recordings.add(new Recording(file, uuid, json.has("name") ? json.get("name").getAsString() : file,
                json.has("ticks") ? json.get("ticks").getAsInt() : 0)
                .withTrim(json.has("trimStart") ? json.get("trimStart").getAsInt() : 0, json.has("trimEnd") ? json.get("trimEnd").getAsInt() : 0));
        }
        return project;
    }

    public static ReplayProject load(Path file) throws IOException {
        try {
            JsonObject root = FlashbackGson.PRETTY.fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject.class);
            if (root == null) {
                throw new IOException("Empty project file " + file);
            }
            return fromJson(root);
        } catch (RuntimeException e) {
            throw new IOException("Damaged project file " + file, e);
        }
    }

    /** Written to a temporary file first, so a crash never leaves half a project. */
    public void save() throws IOException {
        Path folder = this.folder();
        Files.createDirectories(folder);
        Path temporary = Files.createTempFile(folder, "project-", ".tmp");
        try {
            Files.writeString(temporary, FlashbackGson.PRETTY.toJson(this.toJson()), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, this.file(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, this.file(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** All projects that can be read, the newest first. Reads the disk. */
    public static List<ReplayProject> loadAll() {
        List<ReplayProject> projects = new ArrayList<>();
        Path folder = getProjectsFolder();
        if (!Files.isDirectory(folder)) {
            return projects;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder)) {
            for (Path path : stream) {
                Path file = path.resolve(FILE_NAME);
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                try {
                    projects.add(load(file));
                } catch (IOException e) {
                    Flashback.LOGGER.error("Unable to read project {}", file, e);
                }
            }
        } catch (IOException e) {
            Flashback.LOGGER.error("Unable to list the projects", e);
        }
        projects.sort((a, b) -> Long.compare(b.modified, a.modified));
        return projects;
    }

    // ---- Opening ----

    @Nullable
    public static FlashbackMeta readMetadata(FileSystem fileSystem) throws IOException {
        Path path = fileSystem.getPath("/metadata.json");
        if (!Files.exists(path)) {
            return null;
        }
        return FlashbackMeta.fromJson(FlashbackGson.PRETTY.fromJson(Files.readString(path), JsonObject.class));
    }

    /** A recording that was renamed or moved is found again by its id. */
    @Nullable
    private static Path findByUuid(@Nullable UUID uuid) {
        if (uuid == null) {
            return null;
        }
        try (var files = Files.walk(Flashback.getReplayFolder(), 4)) {
            for (Path path : (Iterable<Path>) files.filter(file -> file.toString().endsWith(".zip"))::iterator) {
                try (FileSystem fileSystem = FileSystems.newFileSystem(path)) {
                    FlashbackMeta metadata = readMetadata(fileSystem);
                    if (metadata != null && uuid.equals(metadata.replayIdentifier)) {
                        return path;
                    }
                } catch (Exception ignored) {}
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            Flashback.LOGGER.error("Unable to look for a moved recording", e);
        }
        return null;
    }

    /**
     * Opens every recording into {@code opened} (the caller closes them, also after a failure) and returns the metadata
     * of the whole project. When a recording was moved or its length changed, the project file is brought up to date.
     */
    public FlashbackMeta open(List<PlaybackSource> opened) throws IOException, ProjectException {
        if (this.recordings.isEmpty()) {
            throw new ProjectException(Component.translatable("flashback.project.error.empty"));
        }

        int[] oldLengths = this.lengths();
        boolean changed = false;
        for (int i = 0; i < this.recordings.size(); i++) {
            Recording recording = this.recordings.get(i);
            Path path = recording.path();
            if (!Files.isRegularFile(path)) {
                path = findByUuid(recording.uuid());
                if (path == null) {
                    throw new ProjectException(Component.translatable("flashback.project.error.missing", recording.name(), recording.file()));
                }
            }
            FileSystem fileSystem = FileSystems.newFileSystem(path);
            FlashbackMeta metadata;
            try {
                metadata = readMetadata(fileSystem);
            } catch (IOException | RuntimeException e) {
                fileSystem.close();
                throw e;
            }
            if (metadata == null) {
                fileSystem.close();
                throw new ProjectException(Component.translatable("flashback.project.error.unreadable", recording.name()));
            }
            opened.add(new PlaybackSource(fileSystem, metadata));

            Recording current = Recording.of(path, metadata).withTrim(recording.trimStart(), recording.trimEnd());
            if (!current.equals(recording)) {
                this.recordings.set(i, current);
                changed = true;
            }

            FlashbackMeta first = opened.getFirst().metadata();
            if (first.protocolVersion != metadata.protocolVersion || first.dataVersion != metadata.dataVersion) {
                throw new ProjectException(Component.translatable("flashback.project.error.versions",
                    this.recordings.getFirst().name(), versionName(first), current.name(), versionName(metadata)));
            }
        }

        if (changed) {
            int[] origins = new int[this.recordings.size()];
            for (int i = 0; i < origins.length; i++) {
                origins[i] = i;
            }
            ProjectEditorState.rearrange(this, new ProjectTimeline(oldLengths, this.lengths(), origins));
            this.save();
        }
        return this.merge(opened.stream().map(PlaybackSource::metadata).toList());
    }

    public static String versionName(FlashbackMeta metadata) {
        return metadata.versionString != null ? metadata.versionString : String.valueOf(metadata.protocolVersion);
    }

    /** The metadata of all recordings as of one: chunks one after another and markers moved to where they play. */
    FlashbackMeta merge(List<FlashbackMeta> list) {
        FlashbackMeta first = list.getFirst();
        FlashbackMeta merged = new FlashbackMeta();
        merged.replayIdentifier = this.uuid;
        merged.name = this.name;
        merged.versionString = first.versionString;
        merged.worldName = first.worldName;
        merged.bobbyWorldName = first.bobbyWorldName;
        merged.dataVersion = first.dataVersion;
        merged.protocolVersion = first.protocolVersion;
        merged.namespacesForRegistries = first.namespacesForRegistries;
        merged.modVersions = first.modVersions;

        int offset = 0;
        for (int i = 0; i < list.size(); i++) {
            FlashbackMeta metadata = list.get(i);
            for (Map.Entry<Integer, ReplayMarker> entry : metadata.replayMarkers.entrySet()) {
                merged.replayMarkers.putIfAbsent(entry.getKey() + offset, entry.getValue());
            }
            for (Map.Entry<String, FlashbackChunkMeta> entry : metadata.chunks.entrySet()) {
                merged.chunks.put(i + "/" + entry.getKey(), entry.getValue());
            }
            metadata.distantHorizonPaths.forEach(merged.distantHorizonPaths::putIfAbsent);
            offset += durationOf(metadata);
        }
        merged.totalTicks = offset;
        return merged;
    }

}
