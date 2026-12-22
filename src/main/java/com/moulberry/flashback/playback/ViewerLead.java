package com.moulberry.flashback.playback;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.DualCamera;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.change.KeyframeChangeCameraPosition;
import com.moulberry.flashback.keyframe.change.KeyframeChangeCameraPositionOrbit;
import com.moulberry.flashback.keyframe.change.KeyframeChangeSpectate;
import com.moulberry.flashback.keyframe.change.KeyframeChangeTrackEntity;
import com.moulberry.flashback.keyframe.handler.KeyframeHandler;
import com.moulberry.flashback.state.EditorState;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.joml.Vector3d;

import java.util.Set;
import java.util.UUID;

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

    /** @return if a viewer was moved */
    public static boolean apply(ReplayServer server, EditorState editorState, int tick) {
        if (Flashback.EXPORT_JOB == null && (server.replayPaused || DualCamera.isActive())) {
            return false;
        }
        Capture capture = new Capture();
        editorState.applyKeyframes(capture, tick);
        Vector3d position = capture.position;
        if (position == null && capture.spectateTarget != null) {
            Entity target = findEntity(server, capture.spectateTarget);
            if (target != null) {
                position = new Vector3d(target.getX(), target.getY(), target.getZ());
            }
        }
        if (position == null) {
            return false;
        }
        boolean moved = false;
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
            moved = true;
        }
        return moved;
    }

    private static Entity findEntity(ReplayServer server, UUID uuid) {
        for (ServerLevel level : server.getAllLevels()) {
            Entity entity = level.getEntity(uuid);
            if (entity != null) {
                return entity;
            }
        }
        return null;
    }

    /**
     * A spectate or track-entity keyframe takes the camera from the camera path the same way it does on the client.
     * Without them here the last camera keyframe of a shot before was held, and the viewer was pulled there every tick
     * of a shot through a character's eyes: characters and terrain of that shot were gone while playing and exporting.
     * A track-entity camera needs the client to work out, so it only stops the old path; the client leads it.
     */
    private static final class Capture implements KeyframeHandler {
        private static final Set<Class<? extends KeyframeChange>> SUPPORTED = Set.of(
            KeyframeChangeCameraPosition.class, KeyframeChangeCameraPositionOrbit.class,
            KeyframeChangeSpectate.class, KeyframeChangeTrackEntity.class
        );

        Vector3d position;
        UUID spectateTarget;

        @Override
        public void applySpectateTarget(UUID target) {
            this.spectateTarget = target;
        }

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
