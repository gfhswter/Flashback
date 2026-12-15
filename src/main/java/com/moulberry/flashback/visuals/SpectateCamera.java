package com.moulberry.flashback.visuals;

import com.moulberry.flashback.editor.ui.DualCamera;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.editor.ui.windows.TimelineWindow;
import com.moulberry.flashback.keyframe.impl.SpectateKeyframe;
import com.moulberry.flashback.keyframe.types.SpectateKeyframeType;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorSceneHistoryAction;
import com.moulberry.flashback.state.EditorSceneHistoryEntry;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.state.KeyframeTrack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Flashback 3.0: shared state for spectate keyframes.
 *
 * <ul>
 *     <li>The last pose seen for each spectated entity, so the camera holds still if the entity disappears.</li>
 *     <li>Which entity the camera is "inside" in first person. That entity is not drawn, so its head and body
 *     don't block the view. The main view and the render camera view each have their own.</li>
 * </ul>
 */
public class SpectateCamera {

    public record Pose(Vec3 eye, float yaw, float pitch) {}

    private record PoseKey(UUID target, boolean thirdPerson) {}

    private static final Map<PoseKey, Pose> lastPoses = new HashMap<>();

    private static volatile UUID hiddenInMainView = null;
    private static volatile UUID hiddenInRenderView = null;

    public static void rememberPose(UUID target, boolean thirdPerson, Pose pose) {
        if (lastPoses.size() > 256) {
            lastPoses.clear();
        }
        lastPoses.put(new PoseKey(target, thirdPerson), pose);
    }

    @Nullable
    public static Pose lastPose(UUID target, boolean thirdPerson) {
        return lastPoses.get(new PoseKey(target, thirdPerson));
    }

    public static void setHiddenInMainView(@Nullable UUID uuid) {
        hiddenInMainView = uuid;
    }

    public static void setHiddenInRenderView(@Nullable UUID uuid) {
        hiddenInRenderView = uuid;
    }

    public static boolean hasHiddenEntity() {
        return hiddenInMainView != null || hiddenInRenderView != null;
    }

    public static boolean isHidden(Entity entity) {
        UUID hidden = DualCamera.isRenderingSecondary() ? hiddenInRenderView : hiddenInMainView;
        if (hidden == null || !hidden.equals(entity.getUUID())) {
            return false;
        }

        // Only while the camera really is at the entity's eyes, so flying away in the free camera shows it again
        Minecraft minecraft = Minecraft.getInstance();
        Entity camera = minecraft.getCameraEntity();
        if (camera == null) {
            return false;
        }
        float partialTick = minecraft.deltaTracker.getGameTimeDeltaPartialTick(true);
        return camera.getEyePosition(partialTick).distanceToSqr(entity.getEyePosition(partialTick)) < 1.0;
    }

    /**
     * Adds a spectate keyframe for the entity at the timeline cursor, creating a "Spectate" track if there isn't one.
     */
    public static void insertKeyframe(Entity entity, boolean thirdPerson) {
        EditorState editorState = EditorStateManager.getCurrent();
        if (editorState == null) {
            return;
        }

        int tick = TimelineWindow.getCursorTick();
        SpectateKeyframe keyframe = new SpectateKeyframe(entity.getUUID(), thirdPerson,
            SpectateKeyframe.DEFAULT_DISTANCE, 0.0f, SpectateKeyframe.DEFAULT_PITCH);

        long stamp = editorState.acquireWrite();
        try {
            EditorScene scene = editorState.getCurrentScene(stamp);

            int trackIndex = -1;
            int disabledIndex = -1;
            List<KeyframeTrack> tracks = scene.keyframeTracks;
            for (int i = 0; i < tracks.size(); i++) {
                if (tracks.get(i).keyframeType == SpectateKeyframeType.INSTANCE) {
                    if (tracks.get(i).enabled) {
                        trackIndex = i;
                        break;
                    } else if (disabledIndex < 0) {
                        disabledIndex = i;
                    }
                }
            }
            if (trackIndex < 0) {
                trackIndex = disabledIndex;
            }
            if (trackIndex < 0) {
                trackIndex = tracks.size();
                scene.push(new EditorSceneHistoryEntry(
                    List.of(new EditorSceneHistoryAction.RemoveTrack(SpectateKeyframeType.INSTANCE, trackIndex)),
                    List.of(new EditorSceneHistoryAction.AddTrack(SpectateKeyframeType.INSTANCE, trackIndex)),
                    I18n.get("flashback.create_named_track", SpectateKeyframeType.INSTANCE.name())));
            }

            scene.setKeyframe(trackIndex, tick, keyframe);
            editorState.markDirty();
            TimelineWindow.setSelectedTrackIndex(trackIndex);
        } finally {
            editorState.release(stamp);
        }

        ReplayUI.setInfoOverlayShort(I18n.get(thirdPerson ? "flashback.spectate_keyframe.added_third" : "flashback.spectate_keyframe.added_first",
            entity.getName().getString(), tick));
    }

}
