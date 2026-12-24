package com.moulberry.flashback.state;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Keeps the camera of one shot out of the next one. After a cut the timeline shows another place, but the keyframes know
 * nothing of cuts: one left over from the shot before makes the camera fly in, or shows the shot from the eyes of a
 * character for a moment, and one that belongs to the next shot pulls the camera away before this one is over.
 * <p>
 * Works out what is really used, the keyframes on the timeline stay as they are. Knows nothing of the game.
 */
public final class SceneCamera {

    public enum Kind { CAMERA, SPECTATE, OTHER, FOV }

    /** @param value the field of view, for {@link Kind#FOV} */
    public record Key(double x, double y, double z, float yaw, float pitch, float value, boolean hold) {
        double distance(Key other) {
            double dx = this.x - other.x, dy = this.y - other.y, dz = this.z - other.z;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }

        double angle(Key other) {
            double yaw = Math.abs((this.yaw - other.yaw) % 360);
            return Math.max(Math.min(yaw, 360 - yaw), Math.abs(this.pitch - other.pitch));
        }
    }

    public record Track(Kind kind, NavigableMap<Integer, Key> keys) {}

    /** A keyframe that is used: the one of the timeline at {@code from}, held until the next one or as it is. */
    public record Used(int from, boolean held) {}

    /** A part that is played in one go. {@code to} is the first tick after it. */
    public record Scene(int from, int to, int recording) {}

    /** So close to a cut, a keyframe is taken for one that was meant to be right at it. */
    private static final int LEFT_OVER = 4;
    /** Closer than this, in blocks, the camera didn't go to another place. */
    private static final double SAME_PLACE = 4.0;
    /** In blocks per tick. Nothing that is filmed moves like that. */
    private static final double FLIES = 3.0;

    private final List<Track> tracks;
    private final List<Scene> scenes;
    private final List<TreeMap<Integer, Used>> used = new ArrayList<>();

    private SceneCamera(List<Track> tracks, List<Scene> scenes) {
        this.tracks = tracks;
        this.scenes = scenes;
        for (Track track : tracks) {
            TreeMap<Integer, Used> own = new TreeMap<>();
            track.keys.forEach((tick, key) -> own.put(tick, new Used(tick, key.hold)));
            this.used.add(own);
        }
    }

    /** @return for each track what is used of it, or null when that is just what is on the timeline */
    public static List<NavigableMap<Integer, Used>> plan(List<Track> tracks, List<Scene> scenes) {
        SceneCamera plan = new SceneCamera(tracks, scenes);
        for (int i = 1; i < scenes.size(); i++) plan.startsWithRecording(scenes.get(i), scenes.get(i - 1));
        for (int i = 0; i < scenes.size(); i++) {
            if (i > 0) plan.start(scenes.get(i), scenes.get(i - 1));
            if (i + 1 < scenes.size()) plan.end(scenes.get(i), scenes.get(i + 1));
        }
        List<NavigableMap<Integer, Used>> result = new ArrayList<>();
        for (int i = 0; i < tracks.size(); i++) {
            TreeMap<Integer, Used> own = plan.used.get(i);
            boolean same = own.size() == tracks.get(i).keys.size();
            if (same) {
                for (Map.Entry<Integer, Key> entry : tracks.get(i).keys.entrySet()) {
                    Used use = own.get(entry.getKey());
                    if (use == null || use.from != entry.getKey() || use.held != entry.getValue().hold) {
                        same = false;
                        break;
                    }
                }
            }
            result.add(same ? null : own);
        }
        return result;
    }

    private static int window(Scene scene) {
        return Math.min(LEFT_OVER, (scene.to - scene.from) / 3);
    }

    private Key key(int track, Used use) {
        return this.tracks.get(track).keys.get(use.from);
    }

    /**
     * A recording starts at a tick that still shows the one before it, see {@link #scenes}. Who puts a keyframe at the
     * start of a recording means that recording, so it counts there too.
     */
    private void startsWithRecording(Scene scene, Scene before) {
        if (before.recording == scene.recording || before.to != scene.from) return;
        for (TreeMap<Integer, Used> own : this.used) {
            Used use = own.get(scene.from - 1);
            if (use != null) own.putIfAbsent(scene.from, use);
        }
    }

    private void start(Scene scene, Scene before) {
        int begin = scene.from, near = begin + window(scene);
        // Who has the camera once the first moment is over: a character's eyes or a camera
        int lastSpectate = Integer.MIN_VALUE, lastCamera = Integer.MIN_VALUE, spectateAtStart = Integer.MIN_VALUE;
        for (int i = 0; i < this.tracks.size(); i++) {
            Kind kind = this.tracks.get(i).kind;
            if (kind == Kind.FOV) continue;
            Integer floor = this.used.get(i).floorKey(near);
            if (floor == null) continue;
            if (kind == Kind.SPECTATE) {
                lastSpectate = Math.max(lastSpectate, floor);
                Integer first = this.used.get(i).floorKey(begin);
                if (first != null) spectateAtStart = Math.max(spectateAtStart, first);
            } else {
                lastCamera = Math.max(lastCamera, floor);
            }
        }
        boolean spectates = lastSpectate != Integer.MIN_VALUE && lastSpectate >= lastCamera;
        boolean cameraTakesOver = !spectates && lastCamera > begin && spectateAtStart != Integer.MIN_VALUE;
        if (cameraTakesOver) {
            // Only when the eyes really had the picture at the start
            for (int i = 0; i < this.tracks.size(); i++) {
                Kind kind = this.tracks.get(i).kind;
                if (kind == Kind.FOV || kind == Kind.SPECTATE) continue;
                Integer floor = this.used.get(i).floorKey(begin);
                if (floor != null && floor > spectateAtStart) cameraTakesOver = false;
            }
        }
        for (int i = 0; i < this.tracks.size(); i++) {
            Kind kind = this.tracks.get(i).kind;
            TreeMap<Integer, Used> own = this.used.get(i);
            if (kind == Kind.FOV) {
                this.startFov(i, scene, near);
                continue;
            }
            if (spectates != (kind == Kind.SPECTATE)) {
                if (spectates ? lastSpectate > begin : cameraTakesOver) {
                    own.subMap(begin, true, near, true).clear();
                }
                continue;
            }
            boolean takesOver = spectates ? lastSpectate > begin : cameraTakesOver;
            boolean dropped = false;
            if (kind == Kind.CAMERA) {
                for (Integer first = own.ceilingKey(begin); first != null && first <= near; first = own.ceilingKey(begin)) {
                    Integer next = own.higherKey(first);
                    if (next == null || next > near || !this.jumps(i, first, next) || !this.calmAfter(i, first, next, scene)) break;
                    own.remove(first);
                    dropped = true;
                }
            }
            Integer first = own.ceilingKey(begin);
            if (first == null || first == begin || first >= scene.to) continue;
            Map.Entry<Integer, Used> previous = own.lowerEntry(begin);
            if (kind != Kind.CAMERA) {
                if (first <= near && (takesOver || previous != null && previous.getKey() < before.to)) own.put(begin, new Used(own.get(first).from, true));
                continue;
            }
            boolean fromElsewhere = previous == null || previous.getValue().held
                || this.strays(i, previous.getKey(), first, previous.getKey() < before.to && before.recording != scene.recording);
            if (first <= near ? dropped || takesOver || fromElsewhere
                    : previous != null && !previous.getValue().held && previous.getKey() < before.to && fromElsewhere) {
                own.put(begin, new Used(own.get(first).from, true));
            }
        }
    }

    private void startFov(int track, Scene scene, int near) {
        TreeMap<Integer, Used> own = this.used.get(track);
        Integer first = own.ceilingKey(scene.from);
        if (first != null && first > scene.from && first <= near) {
            own.put(scene.from, new Used(own.get(first).from, true));
        }
    }

    private void end(Scene scene, Scene after) {
        int near = scene.to - window(scene);
        for (int i = 0; i < this.tracks.size(); i++) {
            if (this.tracks.get(i).kind != Kind.CAMERA) continue;
            TreeMap<Integer, Used> own = this.used.get(i);
            Integer last = own.lowerKey(scene.to);
            if (last == null || last < scene.from) continue;
            Integer previous = own.lowerKey(last);
            if (last >= near && previous != null && previous >= scene.from && this.jumps(i, previous, last) && this.calmBefore(i, previous, last, scene)) {
                own.subMap(near, true, scene.to, false).tailMap(last, true).clear();
                Used stays = own.get(previous);
                own.put(previous, new Used(stays.from, true));
                // Held to the end of the shot, not of the film: another track may have the camera there
                if (own.higherKey(previous) == null) own.put(scene.to - 1, new Used(stays.from, false));
                continue;
            }
            Used use = own.get(last);
            Integer next = own.higherKey(last);
            if (use.held || next == null || last == scene.to - 1) continue;
            boolean ofNext = next >= after.from;
            boolean leaves = ofNext ? this.strays(i, last, next, scene.recording != after.recording)
                : last >= near - LEFT_OVER && this.jumps(i, last, next) && this.calmBefore(i, last, next, scene);
            if (leaves) own.put(last, new Used(use.from, true));
        }
    }

    /** Whether the way between two keyframes of different shots leads through nowhere. */
    private boolean strays(int track, int tick, int next, boolean otherRecording) {
        TreeMap<Integer, Used> own = this.used.get(track);
        double distance = this.key(track, own.get(tick)).distance(this.key(track, own.get(next)));
        return distance > SAME_PLACE && (otherRecording || distance / Math.max(1, next - tick) > FLIES);
    }

    private boolean jumps(int track, int tick, int next) {
        TreeMap<Integer, Used> own = this.used.get(track);
        double distance = this.key(track, own.get(tick)).distance(this.key(track, own.get(next)));
        return distance > SAME_PLACE && (own.get(tick).held || distance / (next - tick) > FLIES);
    }

    private double speed(int track, int tick, int next) {
        TreeMap<Integer, Used> own = this.used.get(track);
        if (own.get(tick).held) return 0;
        return this.key(track, own.get(tick)).distance(this.key(track, own.get(next))) / (next - tick);
    }

    /** A camera that keeps going that fast is meant to: it follows something. */
    private boolean calmAfter(int track, int tick, int next, Scene scene) {
        Integer then = this.used.get(track).higherKey(next);
        if (then == null || then >= scene.to) return true;
        double jump = this.key(track, this.used.get(track).get(tick)).distance(this.key(track, this.used.get(track).get(next))) / (next - tick);
        return this.speed(track, next, then) <= jump / 4;
    }

    private boolean calmBefore(int track, int tick, int next, Scene scene) {
        Integer earlier = this.used.get(track).lowerKey(tick);
        if (earlier == null || earlier < scene.from) return true;
        double jump = this.key(track, this.used.get(track).get(tick)).distance(this.key(track, this.used.get(track).get(next))) / (next - tick);
        return this.speed(track, earlier, tick) <= jump / 4;
    }

    /**
     * The parts that are played, in order.
     *
     * @param starts the tick each recording starts at
     * @param cutBounds from, to, from, to, ... of what is trimmed away
     */
    public static List<Scene> scenes(int[] starts, int total, int[] cutBounds) {
        List<Scene> scenes = new ArrayList<>();
        for (int i = 0; i < starts.length; i++) {
            // The tick a recording ends at still shows it, the next one appears a tick later
            int from = i == 0 ? starts[i] : starts[i] + 1;
            int end = i + 1 < starts.length ? starts[i + 1] + 1 : total + 1;
            for (int k = 0; k + 1 < cutBounds.length; k += 2) {
                if (cutBounds[k + 1] <= from || cutBounds[k] >= end) continue;
                if (cutBounds[k] > from) scenes.add(new Scene(from, cutBounds[k], i));
                from = cutBounds[k + 1];
            }
            if (from < end) scenes.add(new Scene(from, end, i));
        }
        return scenes;
    }

    /** The ticks at which another part starts. */
    public static Collection<Integer> beginnings(List<Scene> scenes) {
        return scenes.stream().skip(1).map(Scene::from).toList();
    }
}
