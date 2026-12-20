package com.moulberry.flashback.overdub;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.UiKit;
import com.moulberry.flashback.keyframe.impl.OverdubKeyframe;
import com.moulberry.flashback.keyframe.types.OverdubKeyframeType;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorSceneHistoryAction;
import com.moulberry.flashback.state.EditorSceneHistoryEntry;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.KeyframeTrack;
import imgui.moulberry90.ImGui;
import net.minecraft.client.resources.language.I18n;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Takes as clips on the timeline. The clip (an {@link OverdubKeyframe}) is the authority: its tick is where the
 * take starts, its track turns the take on and off, and a take without a clip is not played.
 */
public final class OverdubClips {
    private OverdubClips() {}

    /** While a new attempt is recorded for a clip, the attempt it holds stays out of the world. */
    public static volatile UUID suppressedSlot;

    private static final java.util.regex.Pattern NUMBERED_TAKE = java.util.regex.Pattern.compile("^(?:Dubel|Take) (\\d{1,6})(?: \\(\\d{1,6}\\))?$");
    private static final java.util.regex.Pattern ATTEMPT = java.util.regex.Pattern.compile("^(.*) \\((\\d{1,6})\\)$");

    /** 3 for "Dubel 3" and "Dubel 3 (2)"; 0 for a name without a number. */
    public static int takeNumber(@Nullable String name) {
        if (name == null) return 0;
        var matcher = NUMBERED_TAKE.matcher(name.strip());
        return matcher.matches() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    /** The name without its attempt: "Walka" for "Walka (3)". */
    public static String baseName(String name) {
        var matcher = ATTEMPT.matcher(name);
        return matcher.matches() ? matcher.group(1) : name;
    }

    /** Which attempt the name says it is; a name without "(n)" is the first. */
    public static int attemptNumber(@Nullable String name) {
        if (name == null) return 1;
        var matcher = ATTEMPT.matcher(name);
        return matcher.matches() ? Integer.parseInt(matcher.group(2)) : 1;
    }

    /** Not while holding the editor lock: "Dubel n" with a number no take or clip of the project uses. */
    public static String nextTakeName(EditorState editor) {
        long stamp = editor.acquireRead();
        try {
            return nextTakeName(editor, stamp);
        } finally {
            editor.release(stamp);
        }
    }

    /** Caller holds the editor lock. */
    public static String nextTakeName(EditorState editor, long stamp) {
        int highest = 0;
        if (editor.overdubTakes != null) {
            for (OverdubTake.Reference reference : editor.overdubTakes) {
                if (reference != null) highest = Math.max(highest, takeNumber(reference.name));
            }
        }
        for (EditorScene scene : editor.getScenes(stamp)) {
            for (KeyframeTrack track : scene.keyframeTracks) {
                if (track.keyframeType != OverdubKeyframeType.INSTANCE) continue;
                for (var keyframe : track.keyframesByTick.values()) {
                    if (keyframe instanceof OverdubKeyframe clip) highest = Math.max(highest, takeNumber(clip.name));
                }
            }
        }
        return I18n.get("flashback.overdub.clip.numbered", highest + 1);
    }

    /** The name of the next attempt: one above every attempt this clip already has, also after renaming it. */
    public static String nextAttemptName(EditorState editor, @Nullable UUID slot, String name) {
        int highest = attemptNumber(name);
        if (slot != null && editor.overdubTakes != null) {
            for (OverdubTake.Reference reference : new java.util.ArrayList<>(editor.overdubTakes)) {
                if (reference != null && slot.equals(reference.slot)) highest = Math.max(highest, attemptNumber(reference.name));
            }
        }
        return OverdubSession.nextAttemptName(name, highest);
    }

    /**
     * Not while holding the editor lock: changes the clip with this slot (at {@code tick}, or the first one for -1) in
     * the current scene, as one undo step when {@code undoable}.
     */
    public static boolean editClip(EditorState editor, UUID slot, int tick, java.util.function.Consumer<OverdubKeyframe> change, boolean undoable) {
        long stamp = editor.acquireWrite();
        try {
            EditorScene scene = editor.getCurrentScene(stamp);
            for (int trackIndex = 0; trackIndex < scene.keyframeTracks.size(); trackIndex++) {
                KeyframeTrack track = scene.keyframeTracks.get(trackIndex);
                if (track.keyframeType != OverdubKeyframeType.INSTANCE) continue;
                for (var entry : track.keyframesByTick.entrySet()) {
                    if (!(entry.getValue() instanceof OverdubKeyframe clip) || !slot.equals(clip.slot) || tick >= 0 && entry.getKey() != tick) continue;
                    if (undoable) {
                        OverdubKeyframe changed = (OverdubKeyframe) clip.copy();
                        change.accept(changed);
                        scene.push(new EditorSceneHistoryEntry(
                            List.of(new EditorSceneHistoryAction.SetKeyframe(OverdubKeyframeType.INSTANCE, trackIndex, entry.getKey(), clip.copy())),
                            List.of(new EditorSceneHistoryAction.SetKeyframe(OverdubKeyframeType.INSTANCE, trackIndex, entry.getKey(), changed)),
                            "Overdub setup"));
                    } else {
                        change.accept(clip);
                    }
                    editor.markDirty();
                    return true;
                }
            }
            return false;
        } finally {
            editor.release(stamp);
        }
    }

    /** Where the clip of a take is in the current scene. */
    public record Placement(int startTick, boolean enabled, boolean leaveAfterEnd, int playTicks, int skipTicks, OverdubTweak tweak) {}

    /** Length of the whole recording in a recorded clip. */
    public static int recordedLength(OverdubKeyframe clip) {
        return clip.recordedTicks > 0 ? clip.recordedTicks : clip.durationTicks + Math.max(0, clip.trimStartTicks);
    }

    /** A recorded clip can only be made shorter than what is left of its recording, an empty one can be any length. */
    public static int clampLength(OverdubKeyframe clip, int ticks) {
        int max = clip.takeId == null ? OverdubTake.MAX_DURATION_TICKS : OverdubTrim.maxLength(clip.trimStartTicks, recordedLength(clip));
        return Math.clamp(ticks, Math.min(OverdubTrim.MIN_LENGTH, max), max);
    }

    /** The clip after its left edge is dragged to {@code target} on the timeline (not applied). */
    public static OverdubTrim.Clip draggedStart(KeyframeTrack track, int tick, OverdubKeyframe clip, int target) {
        Integer before = track.keyframesByTick.lowerKey(tick);
        int recorded = clip.takeId == null ? 0 : recordedLength(clip);
        return OverdubTrim.dragStart(tick, clip.trimStartTicks, clip.durationTicks, recorded, target, before == null ? 0 : before + 1);
    }

    /**
     * Client thread, outside any editor lock: the left edge of the clip at this tick goes to {@code target}.
     * The clip's keyframe moves there and skips the frames in between, as one undo step.
     * @return the tick the clip starts at afterwards
     */
    public static int trimStart(EditorState editor, int trackIndex, int tick, int target) {
        long stamp = editor.acquireWrite();
        try {
            EditorScene scene = editor.getCurrentScene(stamp);
            if (trackIndex < 0 || trackIndex >= scene.keyframeTracks.size()) return tick;
            KeyframeTrack track = scene.keyframeTracks.get(trackIndex);
            if (!(track.keyframesByTick.get(tick) instanceof OverdubKeyframe clip)) return tick;
            OverdubTrim.Clip next = draggedStart(track, tick, clip, target);
            if (next.tick() == tick) return tick;
            OverdubKeyframe trimmed = (OverdubKeyframe) clip.copy();
            if (trimmed.takeId != null) trimmed.recordedTicks = recordedLength(clip);
            trimmed.trimStartTicks = next.skip();
            trimmed.durationTicks = next.length();
            pushMove(scene, trackIndex, tick, clip, next.tick(), trimmed, "Overdub trim");
            editor.markDirty();
            return next.tick();
        } finally {
            editor.release(stamp);
        }
    }

    /** Client thread, outside any editor lock: the clip with this slot plays its whole recording again. */
    public static void restoreFull(EditorState editor, UUID slot) {
        long stamp = editor.acquireWrite();
        try {
            EditorScene scene = editor.getCurrentScene(stamp);
            for (int trackIndex = 0; trackIndex < scene.keyframeTracks.size(); trackIndex++) {
                KeyframeTrack track = scene.keyframeTracks.get(trackIndex);
                if (track.keyframeType != OverdubKeyframeType.INSTANCE) continue;
                for (var entry : track.keyframesByTick.entrySet()) {
                    if (!(entry.getValue() instanceof OverdubKeyframe clip) || !slot.equals(clip.slot) || clip.takeId == null) continue;
                    int tick = entry.getKey();
                    int full = recordedLength(clip);
                    // The recording goes back to where it was recorded; a clip right before it limits how far
                    Integer before = track.keyframesByTick.lowerKey(tick);
                    int start = Math.max(before == null ? 0 : before + 1, Math.max(0, tick - clip.trimStartTicks));
                    OverdubKeyframe restored = (OverdubKeyframe) clip.copy();
                    restored.recordedTicks = full;
                    restored.trimStartTicks = Math.max(0, clip.trimStartTicks - (tick - start));
                    restored.durationTicks = OverdubTrim.maxLength(restored.trimStartTicks, full);
                    pushMove(scene, trackIndex, tick, clip, start, restored, "Overdub length");
                    editor.markDirty();
                    return;
                }
            }
        } finally {
            editor.release(stamp);
        }
    }

    /** Caller holds the write lock. Replaces the clip at {@code from} by {@code changed} at {@code to}, one undo step. */
    private static void pushMove(EditorScene scene, int trackIndex, int from, OverdubKeyframe original, int to, OverdubKeyframe changed, String name) {
        List<EditorSceneHistoryAction> undo = new java.util.ArrayList<>();
        List<EditorSceneHistoryAction> redo = new java.util.ArrayList<>();
        if (from != to) {
            undo.add(new EditorSceneHistoryAction.RemoveKeyframe(OverdubKeyframeType.INSTANCE, trackIndex, to));
            redo.add(new EditorSceneHistoryAction.RemoveKeyframe(OverdubKeyframeType.INSTANCE, trackIndex, from));
        }
        undo.add(new EditorSceneHistoryAction.SetKeyframe(OverdubKeyframeType.INSTANCE, trackIndex, from, original.copy()));
        redo.add(new EditorSceneHistoryAction.SetKeyframe(OverdubKeyframeType.INSTANCE, trackIndex, to, changed));
        scene.push(new EditorSceneHistoryEntry(undo, redo, name));
    }

    /** Client thread, outside any editor lock: the new length of the clip at this tick, as one undo step. */
    public static void resize(EditorState editor, int trackIndex, int tick, int ticks) {
        long stamp = editor.acquireWrite();
        try {
            EditorScene scene = editor.getCurrentScene(stamp);
            if (trackIndex < 0 || trackIndex >= scene.keyframeTracks.size()) return;
            if (!(scene.keyframeTracks.get(trackIndex).keyframesByTick.get(tick) instanceof OverdubKeyframe clip)) return;
            OverdubKeyframe resized = (OverdubKeyframe) clip.copy();
            // Clips recorded before lengths could change remember their full length from now on
            if (resized.takeId != null) resized.recordedTicks = recordedLength(clip);
            resized.durationTicks = clampLength(resized, ticks);
            if (resized.durationTicks == clip.durationTicks) return;
            scene.push(new EditorSceneHistoryEntry(
                List.of(new EditorSceneHistoryAction.SetKeyframe(OverdubKeyframeType.INSTANCE, trackIndex, tick, clip.copy())),
                List.of(new EditorSceneHistoryAction.SetKeyframe(OverdubKeyframeType.INSTANCE, trackIndex, tick, resized)),
                "Overdub length"));
            editor.markDirty();
        } finally {
            editor.release(stamp);
        }
    }

    /** Caller holds the editor lock. Only takes shown in this scene are in the result. */
    public static Map<UUID, Placement> placements(EditorScene scene) {
        Map<UUID, Placement> result = new HashMap<>();
        for (KeyframeTrack track : scene.keyframeTracks) {
            if (track.keyframeType != OverdubKeyframeType.INSTANCE) continue;
            for (var entry : track.keyframesByTick.entrySet()) {
                if (entry.getValue() instanceof OverdubKeyframe clip && clip.takeId != null) {
                    int skip = clip.recordedTicks > 0 ? Math.max(0, clip.trimStartTicks) : 0;
                    result.putIfAbsent(clip.takeId, new Placement(entry.getKey(), track.enabled && !clip.hidden, clip.leaveAfterEnd,
                        OverdubTrim.playTicks(skip, clip.durationTicks, clip.recordedTicks), skip, clip.tweak));
                }
            }
        }
        return result;
    }

    /** Caller holds the editor lock. Every clip of each take, by start: a take cut with the razor has several. */
    public static Map<UUID, List<Placement>> segments(EditorScene scene) {
        Map<UUID, List<Placement>> result = new HashMap<>();
        for (KeyframeTrack track : scene.keyframeTracks) {
            if (track.keyframeType != OverdubKeyframeType.INSTANCE) continue;
            for (var entry : track.keyframesByTick.entrySet()) {
                if (entry.getValue() instanceof OverdubKeyframe clip && clip.takeId != null) {
                    int skip = clip.recordedTicks > 0 ? Math.max(0, clip.trimStartTicks) : 0;
                    result.computeIfAbsent(clip.takeId, ignored -> new java.util.ArrayList<>()).add(new Placement(entry.getKey(), track.enabled && !clip.hidden,
                        clip.leaveAfterEnd, OverdubTrim.playTicks(skip, clip.durationTicks, clip.recordedTicks), skip, clip.tweak));
                }
            }
        }
        for (List<Placement> list : result.values()) list.sort(java.util.Comparator.comparingInt(Placement::startTick));
        return result;
    }

    /** The clip of a cut take that plays at {@code tick}: the last one started, or the first before any has. */
    public static Placement segmentAt(List<Placement> segments, int tick) {
        Placement current = segments.getFirst();
        for (Placement segment : segments) {
            if (segment.startTick() <= tick) current = segment;
        }
        return current;
    }

    /**
     * Makes the references follow their clips. Caller holds the editor lock; the fields are plain values that
     * the replay thread snapshots right after, so writing them under the read lock is harmless.
     */
    public static void syncReferences(EditorState editor, EditorScene scene) {
        if (editor.overdubTakes == null) return;
        Map<UUID, Placement> placements = null;
        for (OverdubTake.Reference reference : editor.overdubTakes) {
            if (reference == null || reference.id == null || !reference.onTimeline) continue;
            UUID suppressed = suppressedSlot;
            if (suppressed != null && suppressed.equals(reference.slot)) {
                reference.enabled = false;
                continue;
            }
            if (placements == null) placements = placements(scene);
            Placement placement = placements.get(reference.id);
            if (placement == null) {
                reference.enabled = false;
            } else {
                reference.startTick = placement.startTick();
                reference.enabled = placement.enabled();
                reference.actorLeavesAfterEnd = placement.leaveAfterEnd();
                reference.playTicks = placement.playTicks();
                reference.skipTicks = placement.skipTicks();
                reference.tweak = placement.tweak();
            }
        }
    }

    /**
     * Caller holds the write lock. A take with a clip plays while its track is switched on ({@link #syncReferences}
     * copies that into the reference), so switching such a take on or off is the eye of its track on the timeline;
     * setting only {@code reference.enabled} would be undone on the next sync.
     */
    public static void setEnabled(EditorState editor, long stamp, OverdubTake.Reference reference, boolean enabled) {
        reference.enabled = enabled;
        if (reference.onTimeline && reference.id != null) setClipEnabled(editor.getCurrentScene(stamp), reference.id, enabled);
    }

    /** As {@link #setEnabled}, only the track of the take's clip; false when it has no clip in this scene. */
    private static boolean setClipEnabled(EditorScene scene, UUID takeId, boolean enabled) {
        boolean found = false;
        for (KeyframeTrack track : scene.keyframeTracks) {
            if (track.keyframeType != OverdubKeyframeType.INSTANCE) continue;
            for (var keyframe : track.keyframesByTick.values()) {
                if (keyframe instanceof OverdubKeyframe clip && takeId.equals(clip.takeId)) {
                    track.enabled = enabled;
                    found = true;
                    break;
                }
            }
        }
        return found;
    }

    /** Client thread, outside any editor lock: older takes that never had a clip get one, once. */
    public static void ensureClips(EditorState editor) {
        if (editor.overdubTakes == null) return;
        boolean missing = false;
        for (OverdubTake.Reference reference : editor.overdubTakes) {
            if (reference != null && reference.id != null && reference.sceneId == null && !reference.onTimeline && reference.enabled) missing = true;
        }
        if (!missing) return;
        long stamp = editor.acquireWrite();
        try {
            EditorScene scene = editor.getCurrentScene(stamp);
            for (OverdubTake.Reference reference : editor.overdubTakes) {
                // Switched-off earlier attempts stay in the list of the overdub window until they are switched on
                if (reference == null || reference.id == null || reference.sceneId != null || reference.onTimeline || !reference.enabled) continue;
                addClip(scene, reference, null);
            }
            editor.markDirty();
        } finally {
            editor.release(stamp);
        }
    }

    /**
     * An empty clip from {@code tick} on a track of its own, set up and recorded from its Inspector. One undo step.
     * Not while holding the editor lock.
     */
    public static void addEmpty(EditorState editor, int tick) {
        OverdubKeyframe clip = new OverdubKeyframe();
        // Placed like an actor, where the camera aims: the take has a marker in the world to fly to from the start
        var camera = net.minecraft.client.Minecraft.getInstance().getCameraEntity();
        if (camera != null) {
            var at = aimedPlace(camera);
            clip.hasStart = true;
            clip.startX = at.x;
            clip.startY = at.y;
            clip.startZ = at.z;
            clip.startYaw = net.minecraft.util.Mth.wrapDegrees(camera.getYRot());
        }
        long stamp = editor.acquireWrite();
        try {
            EditorScene scene = editor.getCurrentScene(stamp);
            clip.name = nextTakeName(editor, stamp);
            int index = scene.keyframeTracks.size();
            scene.push(new EditorSceneHistoryEntry(
                List.of(new EditorSceneHistoryAction.RemoveTrack(OverdubKeyframeType.INSTANCE, index)),
                List.of(new EditorSceneHistoryAction.AddTrack(OverdubKeyframeType.INSTANCE, index),
                    new EditorSceneHistoryAction.SetKeyframe(OverdubKeyframeType.INSTANCE, index, Math.max(0, tick), clip)),
                net.minecraft.client.resources.language.I18n.get("flashback.overdub.clip.added")));
            editor.markDirty();
        } finally {
            editor.release(stamp);
        }
    }

    /** What is in an element, for its Inspector. {@code text} is null without one. */
    public record Contents(boolean things, boolean particles, @Nullable String text) {}

    private static final Map<UUID, java.util.concurrent.CompletableFuture<Contents>> CONTENTS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Read from the take in the background the first time; null until then. */
    public static @Nullable Contents contents(OverdubKeyframe clip) {
        var replay = Flashback.getReplayServer();
        if (clip.takeId == null || replay == null) return null;
        UUID replayId = replay.getMetadata().replayIdentifier, takeId = clip.takeId;
        return CONTENTS.computeIfAbsent(takeId, ignored -> java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            boolean things = false, particles = false;
            String text = null;
            try {
                for (OverdubTake.Frame frame : OverdubStore.load(replayId, takeId).frames()) {
                    for (OverdubTake.EntityFrame entity : frame.entities()) {
                        if (!entity.data().getStringOr("id", "").endsWith("marker")) things = true;
                        if (entity.data().contains("text")) text = OverdubTweak.plain(entity.data().get("text"));
                        for (var effect : entity.data().getListOrEmpty(OverdubEffects.KEY)) {
                            if (effect instanceof net.minecraft.nbt.CompoundTag tag && OverdubEffects.PARTICLES.equals(tag.getStringOr("kind", ""))) particles = true;
                        }
                    }
                }
            } catch (java.io.IOException | RuntimeException exception) {
                Flashback.LOGGER.warn("Unable to look into the take {}", takeId, exception);
            }
            return new Contents(things, particles, text);
        })).getNow(null);
    }

    /** Whether the clip plays a recorded element without a character: things, blocks, effects. Any lock state. */
    public static boolean isElement(EditorState editor, OverdubKeyframe clip) {
        if (clip.takeId == null || editor.overdubTakes == null) return false;
        for (OverdubTake.Reference reference : List.copyOf(editor.overdubTakes)) {
            if (reference != null && clip.takeId.equals(reference.id)) return reference.actorUuid == null;
        }
        return false;
    }

    /** The character of the attempt this clip plays; null for an empty clip. Any lock state. */
    public static @Nullable UUID actorOf(EditorState editor, OverdubKeyframe clip) {
        if (clip.takeId == null || editor.overdubTakes == null) return null;
        for (OverdubTake.Reference reference : List.copyOf(editor.overdubTakes)) {
            if (reference != null && clip.takeId.equals(reference.id)) return reference.actorUuid;
        }
        return null;
    }

    /**
     * A skin chosen on a recorded take shows right away: the character of every attempt recorded for the clip with
     * this slot wears the skin source (a player of the recording, a library skin, null: the person recording).
     * Takes the editor lock, so never while holding it.
     */
    public static void applySkin(EditorState editor, UUID slot, @Nullable UUID source) {
        var minecraft = net.minecraft.client.Minecraft.getInstance();
        com.moulberry.flashback.FilePlayerSkin file = com.moulberry.flashback.skins.SkinLibrary.bySource(source);
        com.mojang.authlib.GameProfile look = null;
        if (file == null) {
            if (source == null) {
                look = minecraft.getGameProfile();
            } else if (minecraft.level != null && minecraft.level.getEntities().get(source) instanceof net.minecraft.world.entity.player.Player player) {
                look = editor.skinOverride.getOrDefault(source, player.getGameProfile());
                file = editor.skinOverrideFromFile.get(source);
            } else {
                // That player isn't in the world at this moment: the next recording puts the skin on
                return;
            }
        }
        com.moulberry.flashback.FilePlayerSkin fileSkin = file;
        com.mojang.authlib.GameProfile profile = look;
        long stamp = editor.acquireWrite();
        try {
            for (OverdubTake.Reference take : editor.overdubTakes) {
                if (take == null || take.actorUuid == null || !slot.equals(take.slot)) continue;
                if (profile != null) editor.skinOverride.put(take.actorUuid, profile);
                else editor.skinOverride.remove(take.actorUuid);
                if (fileSkin != null) editor.skinOverrideFromFile.put(take.actorUuid, fileSkin);
                else editor.skinOverrideFromFile.remove(take.actorUuid);
            }
            editor.markDirty();
        } finally {
            editor.release(stamp);
        }
    }

    /** A place of a take in the world and the way its character faces there. */
    public record Spot(double x, double y, double z, float yaw) {}

    /**
     * Where the take's clip is in the world: its recorded character where it is now, the taken-over player, or the
     * start set for a new character; null without any of them. Reads the client level; any lock state.
     */
    public static @Nullable Spot spot(EditorState editor, OverdubKeyframe clip) {
        var level = net.minecraft.client.Minecraft.getInstance().level;
        if (level != null) {
            UUID actor = null;
            if (clip.takeId != null && editor.overdubTakes != null) {
                for (OverdubTake.Reference reference : List.copyOf(editor.overdubTakes)) {
                    if (reference != null && clip.takeId.equals(reference.id)) actor = reference.actorUuid;
                }
            }
            for (UUID id : new UUID[]{actor, clip.replacedPlayer}) {
                var entity = id == null ? null : level.getEntities().get(id);
                if (entity != null && !entity.isRemoved()) return new Spot(entity.getX(), entity.getY(), entity.getZ(), entity.getYRot());
            }
        }
        if (clip.hasStart && clip.replacedPlayer == null) return new Spot(clip.startX, clip.startY, clip.startZ, clip.startYaw);
        return null;
    }

    /** The clip of a take track the playhead is in (or the last before it, or the first one). */
    public static @Nullable OverdubKeyframe clipAt(KeyframeTrack track, int tick) {
        var entry = track.keyframesByTick.floorEntry(tick);
        if (entry == null) entry = track.keyframesByTick.firstEntry();
        return entry != null && entry.getValue() instanceof OverdubKeyframe clip ? clip : null;
    }

    /** As {@link #spot(EditorState, OverdubKeyframe)} for the clip of this track at the playhead. Caller holds the editor lock. */
    public static @Nullable Spot spot(EditorState editor, KeyframeTrack track) {
        var replay = Flashback.getReplayServer();
        OverdubKeyframe clip = clipAt(track, replay == null ? 0 : replay.getReplayTick());
        return clip == null ? null : spot(editor, clip);
    }

    /** The camera flies to the place, facing the way the character does. */
    public static void teleport(Spot spot) {
        var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
        if (connection == null) return;
        connection.sendCommand(String.format(java.util.Locale.ROOT, "teleport @s %.3f %.3f %.3f %.1f 0", spot.x(), spot.y(), spot.z(), spot.yaw()));
    }

    /** The point the camera looks at (a block within reach of the eye), or the camera itself. */
    private static net.minecraft.world.phys.Vec3 aimedPlace(net.minecraft.world.entity.Entity camera) {
        var hit = camera.pick(64, 1, false);
        return hit.getType() == net.minecraft.world.phys.HitResult.Type.MISS ? camera.position() : hit.getLocation();
    }

    /** Caller holds the write lock. Adds a track with one clip for this take. */
    public static void addClip(EditorScene scene, OverdubTake.Reference reference, @Nullable UUID slot) {
        OverdubKeyframe clip = new OverdubKeyframe();
        if (slot != null) clip.slot = slot;
        clip.takeId = reference.id;
        clip.name = reference.name == null ? "" : reference.name;
        clip.durationTicks = Math.max(1, reference.durationTicks);
        clip.recordedTicks = clip.durationTicks;
        clip.replacedPlayer = reference.replacedPlayer;
        reference.slot = clip.slot;
        reference.onTimeline = true;
        int index = scene.keyframeTracks.size();
        scene.push(new EditorSceneHistoryEntry(
            List.of(new EditorSceneHistoryAction.RemoveTrack(OverdubKeyframeType.INSTANCE, index)),
            List.of(new EditorSceneHistoryAction.AddTrack(OverdubKeyframeType.INSTANCE, index),
                new EditorSceneHistoryAction.SetKeyframe(OverdubKeyframeType.INSTANCE, index, Math.max(0, reference.startTick), clip)),
            "Overdub take"));
    }

    /**
     * Caller holds the write lock. Puts a finished recording into the clip it was recorded for; without such a
     * clip (the take was started from the overdub window) it gets a new track.
     */
    public static void placeRecording(EditorState editor, long stamp, OverdubTake.Reference reference, @Nullable UUID slot) {
        reference.onTimeline = true;
        if (slot != null) {
            reference.slot = slot;
            for (EditorScene scene : editor.getScenes(stamp)) {
                for (KeyframeTrack track : scene.keyframeTracks) {
                    if (track.keyframeType != OverdubKeyframeType.INSTANCE) continue;
                    for (var entry : track.keyframesByTick.entrySet()) {
                        if (entry.getValue() instanceof OverdubKeyframe clip && slot.equals(clip.slot)) {
                            clip.takeId = reference.id;
                            // The timeline says which attempt plays
                            if (reference.name != null && !reference.name.isBlank()) clip.name = reference.name;
                            clip.durationTicks = Math.max(1, reference.durationTicks);
                            clip.recordedTicks = clip.durationTicks;
                            clip.trimStartTicks = 0;
                            reference.startTick = entry.getKey();
                            track.enabled = true;
                            return;
                        }
                    }
                }
            }
        }
        addClip(editor.getCurrentScene(stamp), reference, slot);
    }

    /** The options shared by the Properties of a clip and the overdub window. */
    public static void renderRecordingOptions() {
        var config = Flashback.getConfig().internal;
        int[] speed = {Math.clamp(config.overdubSpeedPercent, 10, 100)};
        ImGui.setNextItemWidth(UiKit.s(160));
        if (ImGui.sliderInt(I18n.get("flashback.overdub.speed") + "##OverdubSpeed", speed, 10, 100, "%d%%")) {
            config.overdubSpeedPercent = Math.clamp(speed[0], 10, 100);
            Flashback.getConfig().delayedSaveToDefaultFolder();
        }
        if (ImGui.isItemHovered()) ImGui.setTooltip(I18n.get("flashback.overdub.speed_tooltip"));
        if (UiKit.checkbox(I18n.get("flashback.overdub.ghosts"), config.overdubShowGhosts)) {
            config.overdubShowGhosts = !config.overdubShowGhosts;
            Flashback.getConfig().delayedSaveToDefaultFolder();
        }
        if (ImGui.isItemHovered()) ImGui.setTooltip(I18n.get("flashback.overdub.ghosts_tooltip"));
        int[] countdown = {config.overdubCountdownSeconds};
        ImGui.setNextItemWidth(UiKit.s(160));
        if (ImGui.sliderInt(I18n.get("flashback.overdub.countdown") + "##OverdubCountdown", countdown, 0, 5,
                countdown[0] == 0 ? I18n.get("flashback.overdub.countdown_off") : "%d s")) {
            config.overdubCountdownSeconds = Math.clamp(countdown[0], 0, 5);
            Flashback.getConfig().delayedSaveToDefaultFolder();
        }
        int[] rewind = {Math.clamp(config.overdubRewindSeconds, 1, 30)};
        ImGui.setNextItemWidth(UiKit.s(160));
        if (ImGui.sliderInt(I18n.get("flashback.overdub.rewind") + "##OverdubRewind", rewind, 1, 10, "%d s")) {
            config.overdubRewindSeconds = Math.clamp(rewind[0], 1, 30);
            Flashback.getConfig().delayedSaveToDefaultFolder();
        }
        if (ImGui.isItemHovered()) ImGui.setTooltip(I18n.get("flashback.overdub.rewind_tooltip",
            Flashback.rewindOverdubKeyBind.getTranslatedKeyMessage().getString()));
    }
}
