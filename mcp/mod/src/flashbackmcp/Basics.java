package flashbackmcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.DualCamera;
import com.moulberry.flashback.editor.ui.PathEditor;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.editor.ui.windows.RenderCameraWindow;
import com.moulberry.flashback.overdub.OverdubSession;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.record.ReplayMarker;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.Map;

/** What the game is doing, playback, and messages on the screen. */
final class Basics {

    private Basics() {}

    static void register() {
        Bridge.add("status", args -> Flashback.isExporting() ? whileExporting() : Game.client(Basics::status));
        Bridge.add("playback", Basics::playback);
        Bridge.add("show_message", args -> Game.client(() -> {
            String text = Game.string(args, "text");
            if (Flashback.isInReplay()) {
                ReplayUI.setInfoOverlayShort(text);
            } else {
                Minecraft.getInstance().gui.hud.setOverlayMessage(Component.literal(text), false);
            }
            return Game.message("Shown");
        }));
    }

    static String version(String mod) {
        return FabricLoader.getInstance().getModContainer(mod).map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse(null);
    }

    private static JsonObject whileExporting() {
        JsonObject json = new JsonObject();
        json.add("exporting", Exports.progress());
        return json;
    }

    private static JsonObject status() {
        Minecraft minecraft = Minecraft.getInstance();
        JsonObject json = new JsonObject();
        json.addProperty("minecraft", version("minecraft"));
        json.addProperty("flashback", version("flashback"));
        json.addProperty("mcp_mod", version("flashbackmcp"));
        json.addProperty("game_folder", minecraft.gameDirectory.toPath().toAbsolutePath().normalize().toString());
        json.addProperty("fps", minecraft.getFps());

        Screen screen = minecraft.gui.screen();
        json.addProperty("screen", screen == null ? null : screen.getClass().getSimpleName() + ": " + screen.getTitle().getString());
        json.addProperty("where", Flashback.isInReplay() ? "replay" : minecraft.level == null ? "menu"
            : minecraft.getSingleplayerServer() != null ? "singleplayer world" : "multiplayer server");

        json.addProperty("recording", Flashback.RECORDER != null);
        JsonObject overdub = new JsonObject();
        overdub.addProperty("stage", OverdubSession.stage().name());
        overdub.addProperty("error", OverdubSession.lastError());
        json.add("overdub", overdub);

        if (Flashback.isInReplay() && Flashback.getReplayServer() != null) {
            json.add("replay", replayStatus(Flashback.getReplayServer()));
        }
        return json;
    }

    static JsonObject replayStatus(ReplayServer replay) {
        JsonObject json = new JsonObject();
        json.addProperty("name", replay.getMetadata().name);
        json.addProperty("file", String.valueOf(Flashback.getOpenedReplayPath()));
        json.addProperty("tick", replay.getReplayTick());
        json.addProperty("total_ticks", replay.getTotalReplayTicks());
        json.addProperty("ready", Game.settled(replay));
        json.addProperty("paused", replay.replayPaused);
        json.addProperty("speed", Game.round(replay.getDesiredTickRate(true) / 20.0));
        json.addProperty("recorded_in_version", replay.getMetadata().versionString);

        EditorState editor = EditorStateManager.getCurrent();
        if (editor != null) {
            long stamp = editor.acquireRead();
            try {
                json.addProperty("scene", editor.getCurrentScene(stamp).name);
                json.addProperty("scenes", editor.getScenes(stamp).size());
            } finally {
                editor.release(stamp);
            }
        }

        JsonObject views = new JsonObject();
        views.addProperty("editor_visible", ReplayUI.isActive());
        views.addProperty("dual_camera", DualCamera.enabled);
        views.addProperty("render_camera_window", RenderCameraWindow.isVisible());
        views.addProperty("live_preview", DualCamera.livePreview);
        views.addProperty("path_editor", PathEditor.enabled);
        if (PathEditor.hasVisibleRange()) {
            JsonArray range = new JsonArray();
            range.add(PathEditor.visibleRangeStart);
            range.add(PathEditor.visibleRangeEnd);
            views.add("path_visible_ticks", range);
        }
        json.add("views", views);

        if (replay.getSegments().size() > 1) {
            JsonArray recordings = new JsonArray();
            for (var segment : replay.getSegments()) {
                JsonObject part = new JsonObject();
                part.addProperty("name", segment.name());
                part.addProperty("start", segment.startTick());
                part.addProperty("ticks", segment.lengthTicks());
                recordings.add(part);
            }
            json.add("recordings_on_timeline", recordings);
        }

        JsonArray markers = new JsonArray();
        for (Map.Entry<Integer, ReplayMarker> entry : replay.getMetadata().replayMarkers.entrySet()) {
            JsonObject marker = new JsonObject();
            marker.addProperty("tick", entry.getKey());
            marker.addProperty("description", entry.getValue().description());
            marker.addProperty("colour", String.format("#%06X", entry.getValue().colour() & 0xFFFFFF));
            if (entry.getValue().position() != null) {
                var position = entry.getValue().position().position();
                marker.add("position", Game.array(position.x, position.y, position.z));
            }
            markers.add(marker);
        }
        json.add("markers", markers);
        return json;
    }

    private static JsonObject playback(JsonObject args) throws Exception {
        ReplayServer replay = Game.replay();
        Game.editor();
        boolean play = switch (Game.string(args, "action", "")) {
            case "" -> !replay.replayPaused;
            case "play" -> true;
            case "pause" -> false;
            case "toggle" -> replay.replayPaused;
            default -> throw new ToolError("'action' has to be play, pause or toggle");
        };

        Game.PLAYHEAD.lock();
        try {
            if (Game.has(args, "speed")) {
                double speed = Game.number(args, "speed", 1.0);
                if (!(speed >= 0.01 && speed <= 50.0)) {
                    throw new ToolError("'speed' has to be between 0.01 and 50");
                }
                replay.setDesiredTickRate((float) (speed * 20.0), true);
            }
            if (Game.has(args, "tick") || Game.has(args, "seconds")) {
                Game.seek(replay, Game.has(args, "tick") ? Game.integer(args, "tick") : (int) Math.round(Game.number(args, "seconds", 0) * 20.0));
            }
            replay.replayPaused = !play;
            if (play && Game.has(args, "stop_at")) {
                int stopAt = Math.min(Game.integer(args, "stop_at"), replay.getTotalReplayTicks());
                boolean arrived = Game.waitUntil(240_000, () -> replay.getReplayTick() >= stopAt || replay.replayPaused);
                replay.replayPaused = true;
                if (!arrived) {
                    throw new ToolError("Stopped at tick " + replay.getReplayTick() + ": it takes longer than 4 minutes to get to " + stopAt);
                }
            }
        } finally {
            Game.PLAYHEAD.unlock();
        }
        Game.frames(2);

        JsonObject json = new JsonObject();
        json.addProperty("tick", replay.getReplayTick());
        json.addProperty("total_ticks", replay.getTotalReplayTicks());
        json.addProperty("paused", replay.replayPaused);
        json.addProperty("speed", Game.round(replay.getDesiredTickRate(true) / 20.0));
        return json;
    }
}
