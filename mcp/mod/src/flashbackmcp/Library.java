package flashbackmcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.moulberry.flashback.convert.ReplayConversion;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.FlashbackGson;
import com.moulberry.flashback.configuration.FlashbackConfigV1;
import com.moulberry.flashback.overdub.OverdubSession;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.project.ItemTags;
import com.moulberry.flashback.project.ProjectEdits;
import com.moulberry.flashback.project.ReplayProject;
import com.moulberry.flashback.record.FlashbackMeta;
import com.moulberry.flashback.screen.project_hub.ReplayGroups;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

/** Recordings and projects on the disk, opening them, and the settings of the editor. */
final class Library {

    private Library() {}

    static void register() {
        Bridge.add("list_recordings", Library::listRecordings);
        Bridge.add("list_projects", Library::listProjects);
        Bridge.add("open_replay", Library::open);
        Bridge.add("close_replay", args -> {
            if (Flashback.isInReplay()) {
                Game.client(60_000, () -> {
                    leave();
                    return null;
                });
                // Resource packs of the recording are unloaded now
                Game.frames(3);
                Game.waitUntil(60_000, () -> Minecraft.getInstance().gui.overlay() == null);
            }
            return Game.message("The game is in the main menu");
        });
        Bridge.add("edit_project", Library::editProject);
        Bridge.add("organize", Library::organize);
        Bridge.add("visuals", args -> Game.client(() -> {
            EditorState editor = Game.editor();
            boolean changed = applyAll(editor.replayVisuals, args);
            if (changed) {
                editor.markDirty();
            }
            return describe(editor.replayVisuals, 0);
        }));
        Bridge.add("config", args -> Game.client(() -> {
            FlashbackConfigV1 config = Flashback.getConfig();
            if (applyAll(config, args)) {
                config.delayedSaveToDefaultFolder();
            }
            JsonObject json = describe(config, 0);
            json.remove("keybinds");
            return json;
        }));
    }

    // ---- Recordings ----

    record Found(Path path, FlashbackMeta meta) {}

    private static List<Path> files() throws IOException {
        Path folder = Flashback.getReplayFolder();
        if (!Files.isDirectory(folder)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(folder, 6)) {
            return walk.filter(path -> path.toString().toLowerCase(Locale.ROOT).endsWith(".zip") && Files.isRegularFile(path))
                .sorted(Comparator.comparingLong((Path path) -> path.toFile().lastModified()).reversed()).toList();
        }
    }

    private static FlashbackMeta meta(Path path) {
        try (FileSystem zip = FileSystems.newFileSystem(path)) {
            return ReplayProject.readMetadata(zip);
        } catch (Exception e) {
            return null;
        }
    }

    /** By path (full, or in the replays folder), file name, or the name of the recording. */
    private static Found find(String what) throws IOException {
        Path direct;
        try {
            direct = Flashback.getReplayFolder().resolve(what).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            direct = null;
        }
        if (direct != null && Files.isRegularFile(direct)) {
            FlashbackMeta meta = meta(direct);
            if (meta == null) {
                throw new ToolError(direct + " is not a Flashback recording");
            }
            return new Found(direct, meta);
        }
        List<Found> named = new ArrayList<>();
        for (Path path : files()) {
            FlashbackMeta meta = meta(path);
            if (meta != null && (what.equalsIgnoreCase(meta.name) || path.getFileName().toString().equalsIgnoreCase(what)
                || path.getFileName().toString().equalsIgnoreCase(what + ".zip"))) {
                named.add(new Found(path, meta));
            }
        }
        if (named.size() > 1) {
            throw new ToolError("Several recordings are called '" + what + "', use the file: " + named.stream().map(found -> relative(found.path)).toList());
        }
        if (named.isEmpty()) {
            throw new ToolError("There is no recording '" + what + "'");
        }
        return named.getFirst();
    }

    static Path recording(String what) throws IOException {
        return find(what).path;
    }

    static java.util.UUID id(Path path) {
        return meta(path).replayIdentifier;
    }

    /** The recording with this id, null when there is none. */
    static Path byId(java.util.UUID id) throws IOException {
        for (Path path : files()) {
            FlashbackMeta meta = meta(path);
            if (meta != null && id.equals(meta.replayIdentifier)) {
                return path;
            }
        }
        return null;
    }

    static String relative(Path path) {
        Path folder = Flashback.getReplayFolder().toAbsolutePath().normalize();
        Path absolute = path.toAbsolutePath().normalize();
        return (absolute.startsWith(folder) ? folder.relativize(absolute) : absolute).toString().replace('\\', '/');
    }

    private static String recordingKey(Path path) {
        return ItemTags.key("recording", relative(path));
    }

    private static String projectKey(ReplayProject project) {
        return ItemTags.key("project", project.uuid.toString());
    }

    private static JsonObject listRecordings(JsonObject args) throws Exception {
        String query = Game.string(args, "query", "").toLowerCase(Locale.ROOT);
        int limit = Math.clamp(Game.integer(args, "limit", 50), 1, 1000);
        ItemTags tags = ItemTags.load();
        ReplayGroups groups = ReplayGroups.load();
        JsonArray recordings = new JsonArray();
        int matching = 0;
        for (Path path : files()) {
            String key = recordingKey(path);
            FlashbackMeta meta = meta(path);
            String name = meta == null ? null : meta.name;
            String search = (relative(path) + " " + name + " " + (meta == null ? "" : meta.worldName) + " " + tags.of(key) + " " + groups.groupOf(key)).toLowerCase(Locale.ROOT);
            if (!search.contains(query) || matching++ >= limit) {
                continue;
            }
            JsonObject json = new JsonObject();
            json.addProperty("file", relative(path));
            json.addProperty("modified", Files.getLastModifiedTime(path).toString());
            json.addProperty("megabytes", Game.round(Files.size(path) / 1_000_000.0));
            if (meta == null) {
                json.addProperty("problem", "This file is damaged or not a Flashback recording");
            } else {
                int ticks = ReplayProject.durationOf(meta);
                json.addProperty("name", name);
                json.addProperty("world", meta.worldName);
                json.addProperty("version", meta.versionString);
                if (ReplayConversion.canConvert(meta.protocolVersion)) {
                    json.addProperty("needs", "convert_recording, before it can be opened here");
                }
                json.addProperty("ticks", ticks);
                json.addProperty("seconds", ticks / 20);
                json.addProperty("markers", meta.replayMarkers.size());
            }
            json.add("tags", Game.strings(tags.of(key)));
            json.addProperty("group", groups.groupOf(key));
            recordings.add(json);
        }
        JsonObject json = new JsonObject();
        json.addProperty("folder", Flashback.getReplayFolder().toString());
        json.addProperty("matching", matching);
        json.add("recordings", recordings);
        return json;
    }

    // ---- Projects ----

    private static JsonObject describe(ReplayProject project, ItemTags tags, ReplayGroups groups) {
        JsonObject json = project.toJson();
        json.remove("version");
        json.addProperty("ticks", project.totalTicks());
        json.add("tags", Game.strings(tags.of(projectKey(project))));
        json.addProperty("group", groups.groupOf(projectKey(project)));
        return json;
    }

    private static JsonObject listProjects(JsonObject args) {
        String query = Game.string(args, "query", "").toLowerCase(Locale.ROOT);
        ItemTags tags = ItemTags.load();
        ReplayGroups groups = ReplayGroups.load();
        JsonArray projects = new JsonArray();
        for (ReplayProject project : ReplayProject.loadAll()) {
            JsonObject json = describe(project, tags, groups);
            if (json.toString().toLowerCase(Locale.ROOT).contains(query)) {
                projects.add(json);
            }
        }
        JsonObject json = new JsonObject();
        json.add("projects", projects);
        json.add("groups", Game.strings(groups.groups()));
        return json;
    }

    private static ReplayProject project(String what) {
        List<ReplayProject> named = new ArrayList<>();
        for (ReplayProject project : ReplayProject.loadAll()) {
            if (project.uuid.toString().equalsIgnoreCase(what)) {
                return project;
            }
            if (project.name.equalsIgnoreCase(what)) {
                named.add(project);
            }
        }
        if (named.size() == 1) {
            return named.getFirst();
        }
        throw new ToolError(named.isEmpty() ? "There is no project '" + what + "'" : "Several projects are called '" + what + "', use the uuid");
    }

    private static List<ReplayProject.Recording> recordings(JsonObject args) throws IOException {
        List<ReplayProject.Recording> recordings = new ArrayList<>();
        if (Game.has(args, "recordings")) {
            for (JsonElement element : args.getAsJsonArray("recordings")) {
                Found found = find(element.getAsString());
                recordings.add(ReplayProject.Recording.of(found.path, found.meta));
            }
        }
        return recordings;
    }

    private static JsonObject editProject(JsonObject args) throws Exception {
        String action = Game.string(args, "action");
        ReplayProject project;
        int lost = 0;
        if (action.equals("create")) {
            project = ReplayProject.create(name(args));
            project.recordings.addAll(recordings(args));
            project.save();
        } else {
            project = project(Game.string(args, "project"));
            // Its keyframes are moved on the disk, so they must not be open in the editor at the same time
            if (Flashback.isInReplay() && project.file().toAbsolutePath().normalize().equals(Flashback.getOpenedReplayPath())) {
                throw new ToolError("This project is open right now. Use close_replay first.");
            }
            switch (action) {
                case "rename" -> {
                    project.name = name(args);
                    project.modified = System.currentTimeMillis();
                    project.save();
                }
                case "append", "remove" -> {
                    ProjectEdits.Change change;
                    if (action.equals("append")) {
                        change = ProjectEdits.append(project, recordings(args));
                    } else {
                        Set<Integer> removed = new TreeSet<>();
                        for (JsonElement element : args.getAsJsonArray("recordings")) {
                            removed.add(place(project, element.getAsString()));
                        }
                        change = ProjectEdits.without(project, removed);
                    }
                    lost = Game.client(60_000, () -> {
                        if (Flashback.isInReplay()) {
                            throw new ToolError("Use close_replay first, the recordings of a project can't be changed while a replay is open");
                        }
                        int keyframes = ProjectEdits.keyframesLost(project, change);
                        if (keyframes > 0 && !Game.bool(args, "allow_losing_keyframes", false)) {
                            throw new ToolError("This would delete " + keyframes + " keyframes that are on the removed recordings. Ask the user, then repeat it with allow_losing_keyframes.");
                        }
                        ProjectEdits.apply(project, change);
                        return keyframes;
                    });
                }
                default -> throw new ToolError("'action' has to be create, append, remove or rename");
            }
        }
        JsonObject json = describe(project, ItemTags.load(), ReplayGroups.load());
        if (lost > 0) {
            json.addProperty("deleted_keyframes", lost);
        }
        return json;
    }

    private static int place(ReplayProject project, String what) {
        for (int i = 0; i < project.recordings.size(); i++) {
            ReplayProject.Recording recording = project.recordings.get(i);
            if (recording.file().equalsIgnoreCase(what) || recording.name().equalsIgnoreCase(what)) {
                return i;
            }
        }
        throw new ToolError("'" + what + "' is not in this project");
    }

    private static String name(JsonObject args) {
        String name = Game.string(args, "name").strip();
        return name.length() > ReplayProject.MAX_NAME_LENGTH ? name.substring(0, ReplayProject.MAX_NAME_LENGTH) : name;
    }

    // ---- Names, tags and groups ----

    private static JsonObject organize(JsonObject args) throws Exception {
        boolean isProject = Game.has(args, "project");
        ReplayProject project = isProject ? project(Game.string(args, "project")) : null;
        Found recording = isProject ? null : find(Game.string(args, "recording"));
        String key = isProject ? projectKey(project) : recordingKey(recording.path);

        return Game.client(() -> {
            if (Game.has(args, "name") && !isProject) {
                if (Flashback.isInReplay()) {
                    throw new ToolError("Use close_replay first, the name can't be written into a recording while a replay is open");
                }
                recording.meta.name = Game.string(args, "name");
                try (FileSystem zip = FileSystems.newFileSystem(recording.path)) {
                    Files.writeString(zip.getPath("/metadata.json"), FlashbackGson.PRETTY.toJson(recording.meta.toJson()));
                }
            } else if (Game.has(args, "name")) {
                throw new ToolError("Use edit_project to rename a project");
            }

            ItemTags tags = ItemTags.load();
            if (Game.has(args, "tags")) {
                List<String> list = new ArrayList<>();
                for (JsonElement element : args.getAsJsonArray("tags")) {
                    list.add(element.getAsString());
                }
                tags.set(key, list);
                tags.save();
            }
            ReplayGroups groups = ReplayGroups.load();
            if (args.has("group")) {
                if (!Game.has(args, "group") || args.get("group").getAsString().isBlank()) {
                    groups.assign(key, null);
                } else {
                    String name = args.get("group").getAsString();
                    String existing = groups.find(name);
                    groups.assign(key, existing != null ? existing : groups.create(name));
                }
                groups.save();
            }

            JsonObject json = new JsonObject();
            json.addProperty("item", key);
            json.add("tags", Game.strings(tags.of(key)));
            json.addProperty("group", groups.groupOf(key));
            if (Minecraft.getInstance().gui.screen() != null && Minecraft.getInstance().gui.screen().getClass().getSimpleName().contains("Hub")) {
                json.addProperty("note", "The list on the screen shows this after it is opened again");
            }
            return json;
        });
    }

    // ---- Opening ----

    static void checkFree() {
        if (Flashback.RECORDER != null) {
            throw new ToolError("The game is being recorded right now. Finish the recording first.");
        }
        if (OverdubSession.isBusy()) {
            throw new ToolError("A take is being recorded right now. Finish or cancel it with the overdub tool first.");
        }
    }

    private static void leave() {
        checkFree();
        EditorStateManager.saveNow();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null) {
            minecraft.level.disconnect(Component.empty());
        }
        minecraft.disconnectWithProgressScreen();
        minecraft.gui.setScreen(new TitleScreen());
    }

    private static JsonObject open(JsonObject args) throws Exception {
        Path path;
        if (Game.has(args, "project")) {
            path = project(Game.string(args, "project")).file();
        } else {
            path = find(Game.string(args, "recording")).path;
        }
        ReplayServer before = Flashback.getReplayServer();
        Game.client(() -> {
            checkFree();
            if (Minecraft.getInstance().level != null && !Flashback.isInReplay() && !Game.bool(args, "leave_world", false)) {
                throw new ToolError("A normal world is open. Opening a replay leaves it: repeat this with leave_world if that is fine.");
            }
            if (Flashback.isInReplay()) {
                EditorStateManager.saveNow();
            }
            // Loading keeps the client thread busy for a while, so it starts after this call has been answered
            Game.inTick(() -> Flashback.openReplayWorld(path));
            return null;
        });

        boolean opened = Game.waitUntil(120_000, () -> {
            ReplayServer replay = Flashback.getReplayServer();
            Minecraft minecraft = Minecraft.getInstance();
            return replay != null && replay != before && Flashback.isInReplay() && Game.settled(replay) && minecraft.level != null && minecraft.player != null
                && minecraft.gui.overlay() == null && minecraft.gui.screen() == null && EditorStateManager.getCurrent() != null;
        });
        if (!opened) {
            Screen screen = Minecraft.getInstance().gui.screen();
            throw new ToolError("The replay didn't open within 2 minutes." + (screen == null ? "" : " The game shows: " + screen.getTitle().getString()));
        }
        Game.frames(5);
        return Game.client(() -> Basics.replayStatus(Game.replay()));
    }

    // ---- Settings, by the names they have in the code ----

    private static boolean applyAll(Object target, JsonObject args) throws Exception {
        if (!Game.has(args, "set")) {
            return false;
        }
        JsonObject values = args.getAsJsonObject("set");
        // All of them are checked first, so it is all or nothing
        List<Runnable> changes = new ArrayList<>();
        for (String path : values.keySet()) {
            Object owner = target;
            String[] names = path.split("\\.");
            for (int i = 0; i < names.length - 1; i++) {
                owner = field(owner, names[i]).get(owner);
            }
            Field field = field(owner, names[names.length - 1]);
            Object value = convert(field.getType(), values.get(path), path);
            Object current = field.get(owner);
            if (value != null && field.getType().isArray() && current != null && Array.getLength(current) != Array.getLength(value)) {
                throw new ToolError("'" + path + "' needs " + Array.getLength(current) + " numbers");
            }
            Object where = owner;
            changes.add(() -> {
                try {
                    if (value != null && field.getType().isArray() && current != null) {
                        // Others may hold on to the array
                        System.arraycopy(value, 0, current, 0, Array.getLength(value));
                    } else {
                        field.set(where, value);
                    }
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            });
        }
        changes.forEach(Runnable::run);
        return !changes.isEmpty();
    }

    private static Field field(Object owner, String name) {
        try {
            Field field = owner.getClass().getField(name);
            if (!Modifier.isStatic(field.getModifiers()) && !Modifier.isTransient(field.getModifiers())) {
                return field;
            }
        } catch (NoSuchFieldException ignored) {}
        List<String> known = new ArrayList<>();
        for (Field field : owner.getClass().getFields()) {
            if (!Modifier.isStatic(field.getModifiers())) {
                known.add(field.getName());
            }
        }
        throw new ToolError("There is no setting '" + name + "'. There are: " + known);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object convert(Class<?> type, JsonElement value, String name) {
        if (value.isJsonNull()) {
            if (type.isPrimitive()) {
                throw new ToolError("'" + name + "' can't be null");
            }
            return null;
        }
        try {
            if (type == boolean.class) return value.getAsBoolean();
            if (type == int.class) return value.getAsInt();
            if (type == long.class) return value.getAsLong();
            if (type == float.class) return value.getAsFloat();
            if (type == double.class) return value.getAsDouble();
            if (type == String.class) return value.getAsString();
            if (type.isEnum()) return Game.choice((Class<Enum>) type, value.getAsString());
            if (type == float[].class || type == int[].class) return FlashbackGson.COMPRESSED.fromJson(value, type);
        } catch (ToolError e) {
            throw new ToolError("'" + name + "': " + e.getMessage());
        } catch (RuntimeException e) {
            throw new ToolError("'" + name + "' has to be a " + type.getSimpleName());
        }
        throw new ToolError("'" + name + "' can't be changed here");
    }

    private static JsonObject describe(Object object, int depth) throws IllegalAccessException {
        JsonObject json = new JsonObject();
        for (Field field : object.getClass().getFields()) {
            if (Modifier.isStatic(field.getModifiers()) || Modifier.isTransient(field.getModifiers())) {
                continue;
            }
            Object value = field.get(object);
            if (value != null && depth < 3 && value.getClass().getName().startsWith("com.moulberry.flashback.configuration")) {
                json.add(field.getName(), describe(value, depth + 1));
            } else if (value instanceof Enum<?> constant) {
                json.addProperty(field.getName(), constant.name());
            } else {
                json.add(field.getName(), FlashbackGson.COMPRESSED.toJsonTree(value));
            }
        }
        return json;
    }
}
