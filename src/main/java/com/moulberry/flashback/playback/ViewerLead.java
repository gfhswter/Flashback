package com.moulberry.flashback.playback;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.DualCamera;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.change.KeyframeChangeCameraPosition;
import com.moulberry.flashback.keyframe.change.KeyframeChangeCameraPositionOrbit;
import com.moulberry.flashback.keyframe.handler.KeyframeHandler;
import com.moulberry.flashback.state.EditorState;
import org.joml.Vector3d;

import java.util.Set;

/**
 * The viewer on the server stands where the camera of this tick is, before the tick runs.
 * <p>
 * The server learns where the camera is from the client, one tick late. At a cut to another place the characters there
 * were sent to the client only in the tick after, and the new shot began without them for a few frames. Here the
 * server takes the camera from the keyframes itself, so whoever is in the shot comes with its first frame.
 */
public final class ViewerLead {

    /** Further than this is a cut. Closer, the client tells the server soon enough. */
    private static final double JUMP = 8.0;

    private ViewerLead() {
    }

    public static void apply(ReplayServer server, EditorState editorState, int tick) {
        if (Flashback.EXPORT_JOB == null && (server.replayPaused || DualCamera.isActive())) {
            return;
        }
        Capture capture = new Capture();
        editorState.applyKeyframes(capture, tick);
        Vector3d position = capture.position;
        if (position == null) {
            return;
        }
        for (ReplayPlayer viewer : server.getReplayViewers()) {
            if (viewer.spectatingUuid != null || viewer.isRemoved()) {
                continue;
            }
            double dx = viewer.getX() - position.x;
            double dy = viewer.getY() - position.y;
            double dz = viewer.getZ() - position.z;
            if (dx * dx + dy * dy + dz * dz < JUMP * JUMP) {
                continue;
            }
            viewer.absSnapTo(position.x, position.y, position.z);
            viewer.level().getChunkSource().move(viewer);
        }
    }

    private static final class Capture implements KeyframeHandler {
        private static final Set<Class<? extends KeyframeChange>> SUPPORTED = Set.of(
            KeyframeChangeCameraPosition.class, KeyframeChangeCameraPositionOrbit.class
        );

        Vector3d position;

        @Override
        public boolean supportsKeyframeChange(Class<? extends KeyframeChange> clazz) {
            return SUPPORTED.contains(clazz);
        }

        @Override
        public boolean alwaysApplyLastKeyframe() {
            return true;
        }

        @Override
        public void applyCameraPosition(Vector3d position, double yaw, double pitch, double roll) {
            this.position = new Vector3d(position);
        }
    }
}
