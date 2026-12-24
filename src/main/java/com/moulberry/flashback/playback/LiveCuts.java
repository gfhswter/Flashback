package com.moulberry.flashback.playback;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.interpolation.InterpolationType;
import com.moulberry.flashback.keyframe.types.CameraKeyframeType;
import com.moulberry.flashback.keyframe.types.CameraOrbitKeyframeType;
import com.moulberry.flashback.keyframe.types.SpectateKeyframeType;
import com.moulberry.flashback.keyframe.types.TrackEntityKeyframeType;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.KeyframeTrack;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Keeps a cut of the camera and the change of the world together during live playback. The camera moves with the clock,
 * between two ticks; the world arrives in whole ticks, a moment earlier or later. Without this the old shot is
 * drawn for a few more frames with the characters of the new one, so they seem to vanish just before the cut.
 */
public final class LiveCuts {

    private static final Queue<Integer> SENT = new ConcurrentLinkedQueue<>();
    private static volatile int shown = -1;
    private static Object viewer;
    /** On a slow computer the world comes many ticks late: the old shot stays until then, for ten seconds at most. */
    public static final int MOST_BEHIND = 200;

    private LiveCuts() {
    }

    /** Server thread: everything of this tick was sent, the marker packet comes right after it. */
    static void sent(Object toViewer, int tick) {
        if (viewer != toViewer) {
            viewer = toViewer;
            shown = -1;
            SENT.clear();
        }
        SENT.add(tick);
    }

    /** Render thread: the client has the world of the next tick that was sent. */
    public static void received() {
        Integer tick = SENT.poll();
        if (tick != null) {
            shown = tick;
        }
    }

    /** The tick the keyframes are read at, so that the picture never shows the world of one shot from another. */
    public static double keyframeTick(ReplayServer server, EditorState editorState, double tick) {
        int world = shown;
        if (server.replayPaused || Flashback.EXPORT_JOB != null || world < 0 || editorState == null) {
            return tick;
        }
        if (world > tick + 2) {
            // A jump over something trimmed away: the world is there already, the clock is not
            return world == server.getReplayTick() ? world : tick;
        }
        if (world < tick - MOST_BEHIND) {
            return tick;
        }
        int from = Math.min(world, (int) Math.floor(tick)) + 1, to = Math.max(world, (int) Math.floor(tick));
        if (from > to) {
            return tick;
        }
        long stamp = editorState.acquireRead();
        try {
            if (world > tick) {
                for (int cut = to; cut >= from; cut--) {
                    if (cut > tick && isCut(editorState, stamp, cut)) return cut;
                }
            } else {
                for (int cut = from; cut <= to; cut++) {
                    if (isCut(editorState, stamp, cut)) return cut - 0.001;
                }
            }
        } finally {
            editorState.release(stamp);
        }
        return tick;
    }

    /** The ticks at which another shot begins, in the scene that is open. */
    public static java.util.List<Integer> cuts(EditorState editorState) {
        java.util.TreeSet<Integer> ticks = new java.util.TreeSet<>();
        long stamp = editorState.acquireRead();
        try {
            for (KeyframeTrack track : editorState.playedTracks(editorState.getCurrentScene(stamp))) {
                for (int tick : track.keyframesByTick.keySet()) {
                    if (!ticks.contains(tick) && isCut(editorState, stamp, tick)) ticks.add(tick);
                }
            }
        } finally {
            editorState.release(stamp);
        }
        return new java.util.ArrayList<>(ticks);
    }

    private static boolean isCut(EditorState editorState, long stamp, int tick) {
        for (KeyframeTrack track : editorState.playedTracks(editorState.getCurrentScene(stamp))) {
            if (!track.enabled || !track.keyframesByTick.containsKey(tick)) continue;
            KeyframeType<?> type = track.keyframeType;
            if (type == SpectateKeyframeType.INSTANCE) return true;
            if (type != CameraKeyframeType.INSTANCE && type != CameraOrbitKeyframeType.INSTANCE && type != TrackEntityKeyframeType.INSTANCE) continue;
            Map.Entry<Integer, Keyframe> before = track.keyframesByTick.lowerEntry(tick);
            if (before == null || before.getValue().interpolationType() == InterpolationType.HOLD) return true;
        }
        return false;
    }
}
