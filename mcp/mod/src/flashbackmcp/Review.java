package flashbackmcp;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.project.TikToks;
import com.moulberry.flashback.review.ReviewNote;
import com.moulberry.flashback.review.ReviewNotes;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/** The notes the user drew into the world of a video ("Fix in game"). */
final class Review {
    private static final Gson GSON = new Gson();
    private static final int MOST_BLOCKS = 60;

    private Review() {}

    static void register() {
        Bridge.add("review_notes", Review::notes);
    }

    private static JsonElement notes(JsonObject args) throws Exception {
        return switch (Game.string(args, "action", "list")) {
            case "list" -> Game.client(() -> {
                boolean all = Game.bool(args, "all", false);
                if (!Game.has(args, "video") && !Game.has(args, "project") && !Flashback.isInReplay()) return overview();
                return describe(project(args, "version"), all);
            });
            case "picture" -> picture(args);
            case "done" -> Game.client(() -> {
                ReviewNotes notes = ReviewNotes.load(project(args, "version"));
                ReviewNote note = note(notes, args);
                note.answer = Game.string(args, "answer");
                note.status = ReviewNote.Status.DONE;
                save(notes);
                return Game.message("Note " + note.number + " waits for the user to look at it");
            });
            case "take_over" -> Game.client(() -> {
                UUID from = project(args, "from_version"), to = project(args, "version");
                if (from.equals(to)) throw new ToolError("'from_version' and 'version' are the same");
                Map<Integer, String> answers = new HashMap<>();
                if (args.has("answers") && args.get("answers").isJsonObject()) {
                    for (Map.Entry<String, JsonElement> entry : args.getAsJsonObject("answers").entrySet()) {
                        answers.put(Integer.parseInt(entry.getKey()), entry.getValue().getAsString());
                    }
                }
                ReviewNotes older = ReviewNotes.load(from), notes = ReviewNotes.load(to);
                for (int number : answers.keySet()) {
                    if (older.byNumber(number) == null) throw new ToolError("There is no note " + number + " in the older version");
                }
                int count = notes.takeOver(older, answers);
                save(notes);
                return Game.message(count + " notes taken over, " + answers.size() + " of them to be checked by the user");
            });
            default -> throw new ToolError("'action' has to be list, picture, done or take_over");
        };
    }

    private static void save(ReviewNotes notes) {
        if (!notes.save()) throw new ToolError("The notes couldn't be saved, see the log of the game");
    }

    private static ReviewNote note(ReviewNotes notes, JsonObject args) {
        ReviewNote note = notes.byNumber(Game.integer(args, "number"));
        if (note == null) throw new ToolError("There is no note " + Game.integer(args, "number"));
        return note;
    }

    /** A version of a TikTok (the newest when none is given), a project, or what is open. */
    private static UUID project(JsonObject args, String versionName) {
        if (Game.has(args, "project") && versionName.equals("version")) {
            try {
                return UUID.fromString(Game.string(args, "project"));
            } catch (IllegalArgumentException e) {
                throw new ToolError("'project' has to be a uuid from list_projects");
            }
        }
        if (!Game.has(args, "video")) {
            if (versionName.equals("version")) return Game.replay().getMetadata().replayIdentifier;
            throw new ToolError("'video' is missing: the name of the TikTok, like TT4");
        }
        TikToks tiktoks = TikToks.load();
        String name = Game.string(args, "video").strip();
        TikToks.TikTok tiktok = tiktoks.byName(name);
        // "TT4" is enough for "TT4: ej admin", and must not find TT40
        if (tiktok == null) {
            tiktok = tiktoks.all().stream().filter(one -> one.name().toLowerCase(Locale.ROOT).startsWith(name.toLowerCase(Locale.ROOT) + ":")).findFirst().orElse(null);
        }
        if (tiktok == null) {
            throw new ToolError("There is no TikTok with that name. There are: " + String.join(", ", tiktoks.all().stream().map(TikToks.TikTok::name).toList()));
        }
        if (tiktok.versions().isEmpty()) throw new ToolError(tiktok.name() + " has no versions");
        if (!Game.has(args, versionName)) {
            if (!versionName.equals("version")) throw new ToolError("'" + versionName + "' is missing");
            return tiktok.versions().getFirst().project();
        }
        int number = Game.integer(args, versionName);
        for (TikToks.Version version : tiktok.versions()) if (version.number() == number) return version.project();
        throw new ToolError(tiktok.name() + " has no version " + number);
    }

    /** Everything that waits for something. */
    private static JsonElement overview() throws Exception {
        JsonArray list = new JsonArray();
        Path folder = ReviewNotes.folder();
        if (!Files.isDirectory(folder)) return list;
        List<Path> files;
        try (Stream<Path> stream = Files.list(folder)) {
            files = stream.filter(file -> file.toString().endsWith(".json")).toList();
        }
        for (Path file : files) {
            String name = file.getFileName().toString();
            UUID project;
            try {
                project = UUID.fromString(name.substring(0, name.length() - 5));
            } catch (IllegalArgumentException e) {
                continue;
            }
            ReviewNotes.Count count = ReviewNotes.count(project);
            if (count.todo() + count.check() == 0) continue;
            JsonObject json = header(project);
            json.addProperty("to_do", count.todo());
            json.addProperty("waiting_for_the_user", count.check());
            list.add(json);
        }
        return list;
    }

    private static JsonObject header(UUID project) {
        JsonObject json = new JsonObject();
        TikToks.TikTok tiktok = TikToks.load().of(project);
        if (tiktok != null) {
            json.addProperty("video", tiktok.name());
            json.addProperty("version", tiktok.version(project).number());
        }
        json.addProperty("project", project.toString());
        return json;
    }

    private static JsonElement describe(UUID project, boolean all) {
        JsonObject json = header(project);
        JsonArray list = new JsonArray();
        for (ReviewNote note : ReviewNotes.load(project).shown()) {
            if (!all && note.status == ReviewNote.Status.OK) continue;
            JsonObject item = new JsonObject();
            item.addProperty("number", note.number);
            item.addProperty("status", note.status.name().toLowerCase(Locale.ROOT));
            item.addProperty("wants", note.kind.name().toLowerCase(Locale.ROOT));
            item.addProperty("text", note.text);
            if (!note.replies.isEmpty()) item.add("still_wrong", GSON.toJsonTree(note.replies));
            if (note.answer != null) item.addProperty("answer", note.answer);
            item.addProperty("tick", note.tick);
            item.addProperty("seconds", note.tick / 20.0);
            item.addProperty("shot", note.shot);
            item.add("about", Game.strings(note.about));
            item.add("blocks", Game.strings(note.blocks));
            if (note.camera != null) item.add("seen_from", GSON.toJsonTree(note.camera));
            item.addProperty("dimension", note.dimension);
            JsonArray shapes = new JsonArray();
            for (ReviewNote.Shape shape : note.shapes) {
                JsonObject drawing = GSON.toJsonTree(shape).getAsJsonObject();
                if (shape.blocks != null && shape.blocks.size() > MOST_BLOCKS) {
                    drawing.addProperty("block_count", shape.blocks.size());
                    drawing.add("blocks", GSON.toJsonTree(shape.blocks.subList(0, MOST_BLOCKS)));
                }
                shapes.add(drawing);
            }
            item.add("drawn", shapes);
            if (note.picture != null) item.addProperty("picture", ReviewNotes.folder().resolve(note.picture).toString());
            list.add(item);
        }
        json.add("notes", list);
        return json;
    }

    private static JsonElement picture(JsonObject args) throws Exception {
        ReviewNote note = Game.client(() -> note(ReviewNotes.load(project(args, "version")), args));
        Path file = note.picture == null ? null : ReviewNotes.folder().resolve(note.picture);
        if (file == null || !Files.isRegularFile(file)) throw new ToolError("Note " + note.number + " has no picture");
        JsonObject json = new JsonObject();
        // The saved picture has transparency, which a jpeg can't hold
        BufferedImage saved = ImageIO.read(file.toFile());
        BufferedImage solid = new BufferedImage(saved.getWidth(), saved.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = solid.createGraphics();
        graphics.drawImage(saved, 0, 0, null);
        graphics.dispose();
        json.add("image", Cameras.image(Cameras.fit(solid, 1280)));
        json.addProperty("text", note.text);
        return json;
    }
}
