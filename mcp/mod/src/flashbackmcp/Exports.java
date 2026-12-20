package flashbackmcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.Utils;
import com.moulberry.flashback.combo_options.AudioCodec;
import com.moulberry.flashback.combo_options.VideoCodec;
import com.moulberry.flashback.combo_options.VideoContainer;
import com.moulberry.flashback.configuration.FlashbackConfigV1;
import com.moulberry.flashback.exporting.ExportJob;
import com.moulberry.flashback.exporting.ExportJobQueue;
import com.moulberry.flashback.exporting.ExportSettings;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/** Rendering videos. The client thread is busy all the time during an export, so the status is read from outside. */
final class Exports {

    /** The last export started from here, to tell what became of it. */
    private static volatile ExportSettings last;
    private static volatile long lastStarted;

    private Exports() {}

    static void register() {
        Bridge.add("export_video", Exports::export);
        Bridge.add("export_status", args -> status());
        Bridge.add("export_queue", args -> Game.client(() -> {
            switch (Game.string(args, "action", "list")) {
                case "list" -> {}
                case "start" -> {
                    if (ExportJobQueue.queuedJobs.isEmpty()) {
                        throw new ToolError("Nothing is in the queue");
                    }
                    checkWindow();
                    lastStarted = System.currentTimeMillis();
                    last = ExportJobQueue.queuedJobs.getLast();
                    ExportJobQueue.drainingQueue = true;
                }
                case "remove" -> {
                    int index = Game.integer(args, "index");
                    if (index < 0 || index >= ExportJobQueue.queuedJobs.size()) {
                        throw new ToolError("There is no job " + index + " in the queue");
                    }
                    ExportJobQueue.queuedJobs.remove(index);
                }
                default -> throw new ToolError("'action' has to be list, start or remove");
            }
            JsonObject json = new JsonObject();
            json.add("queue", queue());
            return json;
        }));
    }

    static JsonObject progress() {
        ExportJob job = Flashback.EXPORT_JOB;
        if (job == null) {
            return null;
        }
        JsonObject json = describe(job.getSettings());
        json.addProperty("frame", job.progressCount);
        json.addProperty("frames", job.progressOutOf);
        json.addProperty("percent", job.progressOutOf > 0 ? Game.round(100.0 * job.progressCount / job.progressOutOf) : 0);
        json.addProperty("to_cancel", "Only the user can: by holding ESC for 3 seconds in the game");
        return json;
    }

    private static JsonObject describe(ExportSettings settings) {
        JsonObject json = new JsonObject();
        json.addProperty("name", settings.name());
        json.addProperty("output", settings.output().toString());
        json.addProperty("start", settings.startTick());
        json.addProperty("end", settings.endTick());
        json.addProperty("resolution", settings.resolutionX() + "x" + settings.resolutionY());
        json.addProperty("fps", settings.framerate());
        json.addProperty("format", settings.container() + " " + settings.codec() + " " + settings.encoder());
        json.addProperty("audio", settings.audioCodec() != null);
        return json;
    }

    private static JsonArray queue() {
        JsonArray queue = new JsonArray();
        for (ExportSettings settings : List.copyOf(ExportJobQueue.queuedJobs)) {
            queue.add(describe(settings));
        }
        return queue;
    }

    private static JsonObject status() throws IOException {
        JsonObject json = new JsonObject();
        json.add("running", progress());
        json.add("queue", queue());
        ExportSettings settings = last;
        if (settings != null && Flashback.EXPORT_JOB == null) {
            JsonObject finished = describe(settings);
            Path output = settings.output();
            long size = 0;
            if (Files.isDirectory(output)) {
                try (Stream<Path> files = Files.list(output)) {
                    finished.addProperty("files", files.count());
                }
                finished.addProperty("done", finished.get("files").getAsLong() > 0);
            } else {
                size = Files.exists(output) && Files.getLastModifiedTime(output).toMillis() >= lastStarted ? Files.size(output) : 0;
                finished.addProperty("done", size > 0);
                if (size == 0) {
                    finished.addProperty("note", "The file is not there: the user cancelled it, or it failed and the game's log says why");
                }
                finished.addProperty("megabytes", Game.round(size / 1_000_000.0));
            }
            json.add("last", finished);
        }
        return json;
    }

    private static void checkWindow() {
        if (Minecraft.getInstance().getWindow().isFullscreen()) {
            throw new ToolError("Videos can't be exported in fullscreen. Ask the user to press F11.");
        }
    }

    private static Path output(JsonObject args, VideoContainer container, FlashbackConfigV1 config) throws IOException {
        Path output;
        if (Game.has(args, "output")) {
            output = Path.of(Game.string(args, "output"));
            if (!output.isAbsolute()) {
                throw new ToolError("'output' has to be a full path");
            }
        } else {
            String folder = config.internalExport.defaultExportPath;
            Path parent = folder != null && Files.isDirectory(Path.of(folder)) ? Path.of(folder)
                : Minecraft.getInstance().gameDirectory.toPath().toAbsolutePath().resolve("flashback").resolve("exports");
            output = parent.resolve("claude_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")));
        }
        if (container.isImageSequence()) {
            if (Files.isDirectory(output)) {
                try (Stream<Path> files = Files.list(output)) {
                    if (files.findAny().isPresent()) {
                        throw new ToolError(output + " is not empty");
                    }
                }
            }
            Files.createDirectories(output);
        } else {
            String extension = "." + container.extension();
            if (!output.toString().toLowerCase().endsWith(extension)) {
                output = output.resolveSibling(output.getFileName() + extension);
            }
            if (Files.exists(output) && !Game.bool(args, "overwrite", false)) {
                throw new ToolError(output + " already exists. Choose another name, or set overwrite if the user wants that.");
            }
            Files.createDirectories(output.getParent());
        }
        return output.normalize();
    }

    private static JsonObject export(JsonObject args) throws Exception {
        ReplayServer replay = Game.replay();
        boolean queue = Game.bool(args, "queue", false);
        // Trying out which encoders work can take a moment the first time
        ExportSettings settings = Game.client(60_000, () -> {
            checkWindow();
            FlashbackConfigV1 config = Flashback.getConfig();
            var saved = config.internalExport;
            EditorState editor = Game.editor();
            LocalPlayer player = Game.player();

            boolean transparent = Game.bool(args, "transparent", false);
            if (transparent && editor.replayVisuals.renderSky) {
                throw new ToolError("For a transparent background the sky has to be off: visuals renderSky false");
            }
            VideoContainer container = Game.has(args, "format") ? Game.choice(VideoContainer.class, Game.string(args, "format"))
                : saved.container != null ? saved.container : VideoContainer.MP4;
            VideoCodec[] codecs = container.getSupportedVideoCodecs(transparent);
            if (codecs.length == 0) {
                throw new ToolError(container + " can't be written on this computer" + (transparent ? " with a transparent background" : ""));
            }
            VideoCodec codec = Game.has(args, "codec") ? Game.choice(VideoCodec.class, Game.string(args, "codec")) : saved.videoCodec;
            if (codec == null || !Arrays.asList(codecs).contains(codec)) {
                if (Game.has(args, "codec")) {
                    throw new ToolError(container + " supports " + Arrays.toString(codecs));
                }
                codec = codecs[0];
            }
            String[] encoders = codec.getEncoders();
            String encoder = encoders == null || encoders.length == 0 ? null
                : Arrays.asList(encoders).contains(saved.selectedVideoEncoder) ? saved.selectedVideoEncoder : encoders[0];

            AudioCodec audio = null;
            if (Game.bool(args, "audio", saved.recordAudio) && container.getSupportedAudioCodecs().length > 0) {
                List<AudioCodec> supported = Arrays.asList(container.getSupportedAudioCodecs());
                audio = supported.contains(saved.audioCodec) ? saved.audioCodec : supported.getFirst();
            }

            int width = Game.integer(args, "width", saved.resolution[0]);
            int height = Game.integer(args, "height", saved.resolution[1]);
            if (width < 16 || height < 16 || width > 16384 || height > 16384 || width % 2 != 0 || height % 2 != 0) {
                throw new ToolError("The size has to be even and between 16 and 16384");
            }
            double fps = Game.number(args, "fps", saved.framerate[0]);
            if (!(fps >= 1 && fps <= 1000)) {
                throw new ToolError("'fps' has to be between 1 and 1000");
            }

            // As the export window does it: the marked range, else from the first to the last keyframe, else everything
            int total = replay.getTotalReplayTicks();
            var marked = editor.getExportStartAndEnd();
            var range = marked.start() >= 0 && marked.end() > marked.start() ? marked : editor.getFirstAndLastTicksInTracks();
            boolean useRange = range.start() >= 0 && range.end() > range.start();
            int start = Math.clamp(Game.integer(args, "start", useRange ? range.start() : 0), 0, total);
            int end = Math.clamp(Game.integer(args, "end", useRange ? range.end() : total), 0, total);
            if (end < start) {
                throw new ToolError("'end' is before 'start'");
            }

            Path output = output(args, container, config);
            return new ExportSettings(Game.string(args, "name", queue ? output.getFileName().toString() : null), editor.copy(),
                player.position(), player.getYRot(), player.getXRot(), width, height, start, end,
                saved.projection, saved.orthographicZoom[0], fps, Game.bool(args, "reset_rng", saved.resetRng), false,
                container, codec, encoder, (int) (Game.number(args, "megabits", 20) * 1_000_000), transparent,
                Game.bool(args, "ssaa", saved.ssaa), Game.bool(args, "no_gui", saved.noGui), Game.bool(args, "stereo", saved.stereoAudio), audio,
                output, null);
        });

        JsonObject json = describe(settings);
        Game.client(() -> {
            Utils.exportSequenceCount += 1;
            if (queue) {
                ExportJobQueue.queuedJobs.add(settings);
            } else {
                lastStarted = System.currentTimeMillis();
                last = settings;
                Flashback.EXPORT_JOB = new ExportJob(settings);
            }
            return null;
        });
        json.addProperty("state", queue ? "In the queue. Start it with export_queue." : "Started. Ask export_status for the progress.");
        return json;
    }
}
