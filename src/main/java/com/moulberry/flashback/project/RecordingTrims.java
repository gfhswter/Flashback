package com.moulberry.flashback.project;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.moulberry.flashback.Flashback;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * How a recording is cut up when it is opened on its own, without a project. Kept in one small file next to the
 * recordings; the recordings themselves are never changed.
 */
public final class RecordingTrims {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private RecordingTrims() {}

    private static Path file() {
        return Flashback.getDataDirectory().resolve("cuts.json");
    }

    private static JsonObject readAll() {
        Path file = file();
        if (Files.isRegularFile(file)) {
            try {
                JsonElement json = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
                if (json.isJsonObject()) {
                    return json.getAsJsonObject();
                }
            } catch (Exception e) {
                Flashback.LOGGER.error("Unable to read the cuts of recordings", e);
            }
        }
        return new JsonObject();
    }

    public static synchronized RecordingCuts get(UUID recording, int ticks) {
        JsonElement entry = readAll().get(recording.toString());
        if (entry == null || !entry.isJsonObject()) {
            return RecordingCuts.NONE;
        }
        return RecordingCuts.read(entry.getAsJsonObject(), ticks);
    }

    public static synchronized void set(UUID recording, RecordingCuts cuts) throws IOException {
        JsonObject all = readAll();
        if (cuts.isEmpty()) {
            all.remove(recording.toString());
        } else {
            JsonObject json = new JsonObject();
            cuts.write(json);
            all.add(recording.toString(), json);
        }
        Path file = file();
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling("cuts.json.tmp");
        Files.writeString(temp, GSON.toJson(all), StandardCharsets.UTF_8);
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
    }

}
