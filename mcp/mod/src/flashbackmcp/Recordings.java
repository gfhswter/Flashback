package flashbackmcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.keyframe.impl.OverdubKeyframe;
import com.moulberry.flashback.keyframe.types.OverdubKeyframeType;
import com.moulberry.flashback.overdub.OverdubClips;
import com.moulberry.flashback.overdub.OverdubSession;
import com.moulberry.flashback.record.Recorder;
import com.moulberry.flashback.record.ReplayExporter;
import com.moulberry.flashback.record.ReplayMarker;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.KeyframeTrack;
import net.minecraft.client.Minecraft;
import net.minecraft.util.FileUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

/** Recording the game, and takes that are played into a replay (overdub). */
final class Recordings {

    private Recordings() {}

    static void register() {
        Bridge.add("recording", Recordings::recording);
        Bridge.add("overdub", Recordings::overdub);
    }

    // ---- Recording ----

    private static Recorder recorder() {
        Recorder recorder = Flashback.RECORDER;
        if (recorder == null) {
            throw new ToolError("Nothing is being recorded");
        }
        if (OverdubSession.isBusy()) {
            throw new ToolError("This is a take that is played into a replay, use the overdub tool for it");
        }
        return recorder;
    }

    private static JsonObject recording(JsonObject args) throws Exception {
        String saved = null;
        switch (Game.string(args, "action")) {
            case "status" -> {}
            case "start" -> Game.client(() -> {
                if (Flashback.isInReplay() || Minecraft.getInstance().level == null) {
                    throw new ToolError("Go into a world first, only there something can be recorded");
                }
                if (Flashback.RECORDER != null) {
                    throw new ToolError("It is recording already");
                }
                Flashback.startRecordingReplay();
                return null;
            });
            case "pause", "resume" -> Game.client(() -> {
                recorder();
                Flashback.pauseRecordingReplay(Game.string(args, "action").equals("pause"));
                return null;
            });
            case "marker" -> Game.client(() -> {
                String colour = Game.string(args, "colour", "#FF5555").replaceAll("[^0-9a-fA-F]", "");
                Entity camera = Minecraft.getInstance().getCameraEntity();
                ReplayMarker.MarkerPosition position = camera == null ? null
                    : new ReplayMarker.MarkerPosition(camera.getEyePosition().toVector3f(), camera.level().dimension().toString());
                recorder().addMarker(new ReplayMarker(Integer.parseInt(colour.isEmpty() ? "FF5555" : colour, 16) & 0xFFFFFF, position, Game.string(args, "name", null)));
                return null;
            });
            case "finish" -> {
                String name = Game.string(args, "name", null);
                Path folder = Game.client(60_000, () -> {
                    Recorder recorder = recorder();
                    Flashback.RECORDER = null;
                    recorder.endTickWithContext(true);
                    return recorder.finish();
                });
                Path replays = Flashback.getReplayFolder();
                Files.createDirectories(replays);
                String base = name != null ? name : LocalDateTime.now().withNano(0).toString();
                Path file = replays.resolve(FileUtil.findAvailableName(replays, base, ".zip"));
                ReplayExporter.export(folder, file, name);
                if (!Files.exists(file)) {
                    throw new ToolError("The recording couldn't be saved, see the game's log. Its parts are still in " + folder);
                }
                saved = file.toString();
            }
            case "discard" -> Game.client(60_000, () -> {
                recorder();
                if (!Game.bool(args, "sure", false)) {
                    throw new ToolError("This throws the recording away for good. Ask the user, then repeat it with sure.");
                }
                Flashback.cancelRecordingReplay();
                return null;
            });
            default -> throw new ToolError("'action' has to be status, start, pause, resume, marker, finish or discard");
        }
        String file = saved;
        return Game.client(() -> {
            JsonObject json = new JsonObject();
            json.addProperty("recording", Flashback.RECORDER != null);
            if (Flashback.RECORDER != null) {
                json.addProperty("paused", Flashback.RECORDER.isPaused());
                json.addProperty("info", Flashback.RECORDER.getDebugString());
            }
            json.addProperty("saved", file);
            return json;
        });
    }

    // ---- Takes ----

    private record Clip(int track, int tick, OverdubKeyframe keyframe) {}

    private static Clip clip(JsonObject args) throws Exception {
        String wanted = Game.string(args, "clip");
        return Game.scene(false, (editor, scene, stamp) -> {
            for (int i = 0; i < scene.keyframeTracks.size(); i++) {
                KeyframeTrack track = scene.keyframeTracks.get(i);
                if (track.keyframeType != OverdubKeyframeType.INSTANCE) {
                    continue;
                }
                for (var entry : track.keyframesByTick.entrySet()) {
                    if (entry.getValue() instanceof OverdubKeyframe clip
                        && (wanted.equalsIgnoreCase(clip.name) || wanted.equalsIgnoreCase(String.valueOf(clip.slot)))) {
                        return new Clip(i, entry.getKey(), clip);
                    }
                }
            }
            throw new ToolError("There is no take '" + wanted + "' in this scene");
        });
    }

    private static JsonObject overdub(JsonObject args) throws Exception {
        String action = Game.string(args, "action");
        switch (action) {
            case "status" -> {}
            case "add" -> {
                Game.replay();
                int tick = Game.integer(args, "tick", Game.replay().getReplayTick());
                // Finds the new one again by what was there before
                var before = Game.scene(false, (editor, scene, stamp) -> slots(scene.keyframeTracks));
                Game.client(() -> {
                    OverdubClips.addEmpty(Game.editor(), tick);
                    return null;
                });
                UUID slot = Game.scene(false, (editor, scene, stamp) -> {
                    var after = slots(scene.keyframeTracks);
                    after.keySet().removeAll(before.keySet());
                    return after.isEmpty() ? null : after.keySet().iterator().next();
                });
                if (slot == null) {
                    throw new ToolError("The take couldn't be added");
                }
                change(slot, tick, args);
            }
            case "change" -> {
                Clip clip = clip(args);
                change(clip.keyframe.slot, clip.tick, args);
                if (Game.has(args, "length") && clip.keyframe.takeId != null) {
                    // A recorded take keeps its frames, only less or more of them is shown
                    Game.client(() -> {
                        OverdubClips.resize(Game.editor(), clip.track, clip.tick, Game.integer(args, "length"));
                        return null;
                    });
                }
            }
            case "record" -> {
                Clip clip = clip(args);
                GameType mode = Game.choice(GameType.class, Game.string(args, "gamemode", "survival"));
                Game.client(() -> {
                    Game.replay();
                    if (OverdubSession.isBusy()) {
                        throw new ToolError("A take is being recorded already");
                    }
                    clip.keyframe.startRecording(clip.tick, mode, Game.integer(args, "length", -1));
                    return null;
                });
                boolean recording = Game.waitUntil(180_000, () -> OverdubSession.stage() == OverdubSession.Stage.RECORDING && !OverdubSession.isCountingDown()
                    || OverdubSession.stage() == OverdubSession.Stage.IDLE && failed());
                if (!recording || OverdubSession.stage() != OverdubSession.Stage.RECORDING) {
                    throw new ToolError("The take didn't start: " + (failed() ? OverdubSession.lastError() : "stage " + OverdubSession.stage()));
                }
            }
            case "finish" -> {
                busy();
                Game.client(60_000, () -> {
                    OverdubSession.finish();
                    return null;
                });
                waitForReturn();
            }
            case "cancel" -> {
                busy();
                Game.client(60_000, () -> {
                    OverdubSession.cancel();
                    return null;
                });
                waitForReturn();
            }
            case "rewind" -> {
                busy();
                Game.client(() -> {
                    OverdubSession.rewind(Math.max(1, Game.integer(args, "seconds", 3)));
                    return null;
                });
                // It goes on after a countdown
                Game.frames(2);
                for (int i = 0; i < 300 && Game.client(OverdubSession::isCountingDown); i++) {
                    Thread.sleep(50);
                }
            }
            case "retake" -> {
                busy();
                Game.client(() -> {
                    OverdubSession.retake();
                    return null;
                });
            }
            case "again" -> {
                if (!Game.client(OverdubSession::again)) {
                    throw new ToolError("There is no last take to record again");
                }
            }
            default -> throw new ToolError("'action' has to be status, add, change, record, finish, cancel, rewind, retake or again");
        }
        return Game.client(Recordings::overdubStatus);
    }

    private static Map<UUID, Integer> slots(Iterable<KeyframeTrack> tracks) {
        Map<UUID, Integer> slots = new java.util.HashMap<>();
        for (KeyframeTrack track : tracks) {
            for (var entry : track.keyframesByTick.entrySet()) {
                if (entry.getValue() instanceof OverdubKeyframe clip && clip.slot != null) {
                    slots.put(clip.slot, entry.getKey());
                }
            }
        }
        return slots;
    }

    private static boolean failed() {
        return OverdubSession.lastError() != null && !OverdubSession.lastError().isBlank();
    }

    private static void busy() {
        if (!OverdubSession.isBusy()) {
            throw new ToolError("No take is being recorded");
        }
    }

    private static void waitForReturn() throws Exception {
        boolean back = Game.waitUntil(180_000, () -> switch (OverdubSession.stage()) {
            case IDLE -> Flashback.isInReplay() && Flashback.getReplayServer() != null && Game.settled(Flashback.getReplayServer());
            case SAVE_FAILED -> true;
            default -> false;
        });
        if (OverdubSession.stage() == OverdubSession.Stage.SAVE_FAILED) {
            throw new ToolError("The take couldn't be saved: " + OverdubSession.lastError());
        }
        if (!back) {
            throw new ToolError("The replay didn't come back, stage " + OverdubSession.stage());
        }
        Game.frames(5);
    }

    private static void change(UUID slot, int tick, JsonObject args) throws Exception {
        Game.client(() -> {
            EditorState editor = Game.editor();
            // Everything that can fail comes before the change
            UUID replaced = Game.has(args, "instead_of") && !args.get("instead_of").getAsString().isEmpty() ? Entities.uuidOf(Game.string(args, "instead_of")) : null;
            UUID skin = Game.has(args, "skin_of") && !args.get("skin_of").getAsString().isEmpty() ? Entities.uuidOf(Game.string(args, "skin_of")) : null;
            Vec3 start = Game.has(args, "start") ? Game.vec(args.get("start"), "start") : null;
            String[] loadout = Game.has(args, "loadout") ? loadout(args.getAsJsonArray("loadout")) : null;
            boolean found = OverdubClips.editClip(editor, slot, tick, clip -> {
                clip.name = Game.string(args, "name", clip.name);
                if (Game.has(args, "instead_of")) clip.replacedPlayer = replaced;
                if (Game.has(args, "skin_of")) clip.skinSource = skin;
                if (start != null) {
                    clip.hasStart = true;
                    clip.startX = start.x;
                    clip.startY = start.y;
                    clip.startZ = start.z;
                }
                clip.startYaw = (float) Game.number(args, "start_yaw", clip.startYaw);
                clip.leaveAfterEnd = Game.bool(args, "leave_after_end", clip.leaveAfterEnd);
                if (Game.has(args, "length") && clip.takeId == null) clip.durationTicks = Math.max(0, Game.integer(args, "length"));
                if (loadout != null) clip.loadout = loadout;
            }, true);
            if (!found) {
                throw new ToolError("The take is not there anymore");
            }
            return null;
        });
        Game.applyKeyframes(Game.replay());
    }

    /** 14 items: the hotbar, off hand, head, chest, legs, feet. */
    private static String[] loadout(JsonArray items) {
        String[] loadout = new String[OverdubKeyframe.LOADOUT_SLOTS];
        if (items.size() > loadout.length) {
            throw new ToolError("'loadout' has " + loadout.length + " places: 9 of the hotbar, off hand, head, chest, legs, feet");
        }
        int i = 0;
        for (JsonElement item : items) {
            loadout[i++] = item.isJsonNull() || item.getAsString().isEmpty() ? null : item.getAsString();
        }
        return loadout;
    }

    private static JsonObject overdubStatus() {
        JsonObject json = new JsonObject();
        json.addProperty("stage", OverdubSession.stage().name());
        json.addProperty("error", OverdubSession.lastError());
        json.addProperty("notice", OverdubSession.lastNotice());
        if (OverdubSession.isRecording()) {
            json.addProperty("recorded_ticks", OverdubSession.recordedTicks());
        }
        if (!Flashback.isInReplay() || OverdubSession.isBusy()) {
            return json;
        }
        EditorState editor = Game.editor();
        JsonArray clips = new JsonArray();
        long stamp = editor.acquireRead();
        try {
            var tracks = editor.getCurrentScene(stamp).keyframeTracks;
            for (int i = 0; i < tracks.size(); i++) {
                for (var entry : tracks.get(i).keyframesByTick.entrySet()) {
                    if (entry.getValue() instanceof OverdubKeyframe clip) {
                        JsonObject clipJson = new JsonObject();
                        clipJson.addProperty("clip", clip.name);
                        clipJson.addProperty("slot", String.valueOf(clip.slot));
                        clipJson.addProperty("track", i);
                        clipJson.addProperty("enabled", tracks.get(i).enabled);
                        clipJson.addProperty("tick", entry.getKey());
                        clipJson.addProperty("length", clip.durationTicks);
                        clipJson.addProperty("recorded", clip.takeId != null);
                        clipJson.addProperty("instead_of", clip.replacedPlayer == null ? null : clip.replacedPlayer.toString());
                        if (clip.hasStart) {
                            clipJson.add("start", Game.array(clip.startX, clip.startY, clip.startZ));
                            clipJson.addProperty("start_yaw", clip.startYaw);
                        }
                        clips.add(clipJson);
                    }
                }
            }
            JsonArray attempts = new JsonArray();
            for (var take : editor.overdubTakes) {
                JsonObject takeJson = new JsonObject();
                takeJson.addProperty("name", take.name);
                takeJson.addProperty("ticks", take.durationTicks);
                takeJson.addProperty("on_timeline", take.onTimeline);
                takeJson.addProperty("slot", String.valueOf(take.slot));
                attempts.add(takeJson);
            }
            json.add("attempts", attempts);
        } finally {
            editor.release(stamp);
        }
        json.add("clips", clips);
        return json;
    }
}
