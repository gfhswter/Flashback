package com.moulberry.flashback.state;

import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.impl.CameraKeyframe;
import com.moulberry.flashback.keyframe.impl.FOVKeyframe;
import com.moulberry.flashback.keyframe.interpolation.InterpolationType;
import com.moulberry.flashback.keyframe.types.CameraKeyframeType;
import com.moulberry.flashback.keyframe.types.CameraOrbitKeyframeType;
import com.moulberry.flashback.keyframe.types.FOVKeyframeType;
import com.moulberry.flashback.keyframe.types.SpectateKeyframeType;
import com.moulberry.flashback.keyframe.types.TrackEntityKeyframeType;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.project.PlaybackSource;
import com.moulberry.flashback.project.TimelineCuts;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;

/** The tracks of a scene as they are played, see {@link SceneCamera}. */
record SceneCameraTracks(EditorScene scene, int modCount, KeyframeTrack[] order, TimelineCuts cuts, List<KeyframeTrack> tracks) {

    boolean isOf(EditorScene scene, int modCount, @Nullable ReplayServer server) {
        if (this.scene != scene || this.modCount != modCount || this.order.length != scene.keyframeTracks.size()
                || this.cuts != (server == null ? null : server.getCuts())) {
            return false;
        }
        // Dragging a track to another place doesn't count as a modification
        for (int i = 0; i < this.order.length; i++) {
            if (this.order[i] != scene.keyframeTracks.get(i)) return false;
        }
        return true;
    }

    /** The caller holds the lock of the scene. */
    static SceneCameraTracks of(EditorScene scene, int modCount, @Nullable ReplayServer server) {
        TimelineCuts cuts = server == null ? null : server.getCuts();
        List<KeyframeTrack> tracks = scene.keyframeTracks;
        if (server != null && (server.getSegments().size() > 1 || !cuts.isEmpty())) {
            tracks = played(tracks, scenes(server, cuts));
        }
        return new SceneCameraTracks(scene, modCount, scene.keyframeTracks.toArray(new KeyframeTrack[0]), cuts, tracks);
    }

    private static List<SceneCamera.Scene> scenes(ReplayServer server, TimelineCuts cuts) {
        List<PlaybackSource.Segment> segments = server.getSegments();
        int[] starts = new int[segments.size()];
        for (int i = 0; i < starts.length; i++) {
            starts[i] = segments.get(i).startTick();
        }
        int[] bounds = new int[cuts.count() * 2];
        for (int i = 0; i < cuts.count(); i++) {
            bounds[i * 2] = cuts.from(i);
            bounds[i * 2 + 1] = cuts.to(i);
        }
        return SceneCamera.scenes(starts, server.getTotalReplayTicks(), bounds);
    }

    private static List<KeyframeTrack> played(List<KeyframeTrack> tracks, List<SceneCamera.Scene> scenes) {
        List<SceneCamera.Track> cameras = new ArrayList<>();
        List<Integer> indices = new ArrayList<>();
        for (int i = 0; i < tracks.size(); i++) {
            KeyframeTrack track = tracks.get(i);
            SceneCamera.Kind kind = kind(track.keyframeType);
            if (kind == null || !track.enabled || track.keyframesByTick.isEmpty()) continue;
            TreeMap<Integer, SceneCamera.Key> keys = new TreeMap<>();
            track.keyframesByTick.forEach((tick, keyframe) -> keys.put(tick, key(kind, keyframe)));
            cameras.add(new SceneCamera.Track(kind, keys));
            indices.add(i);
        }
        List<NavigableMap<Integer, SceneCamera.Used>> plan = SceneCamera.plan(cameras, scenes);
        List<KeyframeTrack> played = new ArrayList<>(tracks);
        for (int i = 0; i < plan.size(); i++) {
            NavigableMap<Integer, SceneCamera.Used> used = plan.get(i);
            if (used == null) continue;
            KeyframeTrack track = tracks.get(indices.get(i));
            KeyframeTrack copy = new KeyframeTrack(track.keyframeType);
            used.forEach((tick, use) -> {
                Keyframe keyframe = track.keyframesByTick.get(use.from());
                if (use.held() != (keyframe.interpolationType() == InterpolationType.HOLD)) {
                    keyframe = keyframe.copy();
                    keyframe.interpolationType(use.held() ? InterpolationType.HOLD : InterpolationType.LINEAR);
                }
                copy.keyframesByTick.put(tick, keyframe);
            });
            played.set(indices.get(i), copy);
        }
        return played;
    }

    @Nullable
    private static SceneCamera.Kind kind(KeyframeType<?> type) {
        if (type == CameraKeyframeType.INSTANCE) return SceneCamera.Kind.CAMERA;
        if (type == SpectateKeyframeType.INSTANCE) return SceneCamera.Kind.SPECTATE;
        if (type == CameraOrbitKeyframeType.INSTANCE || type == TrackEntityKeyframeType.INSTANCE) return SceneCamera.Kind.OTHER;
        if (type == FOVKeyframeType.INSTANCE) return SceneCamera.Kind.FOV;
        return null;
    }

    private static SceneCamera.Key key(SceneCamera.Kind kind, Keyframe keyframe) {
        boolean hold = keyframe.interpolationType() == InterpolationType.HOLD;
        if (keyframe instanceof CameraKeyframe camera) {
            return new SceneCamera.Key(camera.position.x, camera.position.y, camera.position.z, camera.yaw, camera.pitch, 0, hold);
        }
        if (keyframe instanceof FOVKeyframe fov) {
            return new SceneCamera.Key(0, 0, 0, 0, 0, fov.fov, hold);
        }
        return new SceneCamera.Key(0, 0, 0, 0, 0, 0, hold);
    }

}
