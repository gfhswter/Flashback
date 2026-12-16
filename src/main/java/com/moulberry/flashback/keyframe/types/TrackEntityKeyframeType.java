package com.moulberry.flashback.keyframe.types;

import com.moulberry.flashback.combo_options.TrackingBodyPart;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.change.KeyframeChangeTrackEntity;
import com.moulberry.flashback.keyframe.impl.TrackEntityKeyframe;
import com.moulberry.flashback.keyframe.interpolation.InterpolationType;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.state.KeyframeTrack;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.type.ImString;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public class TrackEntityKeyframeType implements KeyframeType<TrackEntityKeyframe> {

    public static TrackEntityKeyframeType INSTANCE = new TrackEntityKeyframeType();

    private TrackEntityKeyframeType() {
    }

    @Override
    public Class<? extends KeyframeChange> keyframeChangeType() {
        return KeyframeChangeTrackEntity.class;
    }

    @Override
    public @Nullable String icon() {
        return "\ue55f";
    }

    @Override
    public String name() {
        return I18n.get("flashback.keyframe.track_entity");
    }

    @Override
    public String id() {
        return "TRACK_ENTITY";
    }

    @Override
    public @Nullable TrackEntityKeyframe createDirect() {
        return null;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Flashback 3.0: keyframes captured from the free camera

    /**
     * The free camera (what the user is looking through in the editor viewport) as a world pose.
     */
    public static @Nullable KeyframeChangeTrackEntity.Pose currentCameraPose() {
        Minecraft minecraft = Minecraft.getInstance();
        Entity camera = minecraft.getCameraEntity();
        if (camera == null) {
            camera = minecraft.player;
        }
        if (camera == null) {
            return null;
        }

        float roll = 0.0f;
        EditorState editorState = EditorStateManager.getCurrent();
        if (editorState != null && editorState.replayVisuals.overrideRoll) {
            roll = editorState.replayVisuals.overrideRollAmount;
        }

        Vector3d eye = new Vector3d(camera.getX(), camera.getY() + camera.getEyeHeight(), camera.getZ());
        return new KeyframeChangeTrackEntity.Pose(eye, camera.getYRot(), camera.getXRot(), roll);
    }

    /**
     * The entity the free camera is pointing at (closest one hit by the view ray), ignoring the camera itself.
     */
    public static @Nullable Entity findEntityInFrontOfCamera() {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        Entity camera = minecraft.getCameraEntity();
        if (camera == null) {
            camera = minecraft.player;
        }
        if (level == null || camera == null) {
            return null;
        }

        Vec3 from = camera.getEyePosition();
        Vec3 to = from.add(camera.getViewVector(1.0f).scale(128.0));

        Entity best = null;
        double bestDistanceSq = Double.MAX_VALUE;
        for (Entity entity : level.entitiesForRendering()) {
            if (entity == camera || entity == minecraft.player) {
                continue;
            }
            AABB box = entity.getBoundingBox().inflate(0.3);
            if (box.contains(from)) {
                continue;
            }
            Optional<Vec3> hit = box.clip(from, to);
            if (hit.isPresent()) {
                double distanceSq = hit.get().distanceToSqr(from);
                if (distanceSq < bestDistanceSq) {
                    bestDistanceSq = distanceSq;
                    best = entity;
                }
            }
        }
        return best;
    }

    /**
     * Captures the current free camera shot as a keyframe for the given track, stored relative to the tracked entity.
     * The entity (and body part) come from the nearest keyframe already on the track; for an empty track it's the
     * entity selected in the editor, or else the one the camera is pointing at.
     *
     * @return null when there's no entity to attach to (or it has never been seen in the world)
     */
    public static @Nullable TrackEntityKeyframe createFromCamera(KeyframeTrack track, int tick) {
        KeyframeChangeTrackEntity.Pose camera = currentCameraPose();
        if (camera == null) {
            return null;
        }

        TrackEntityKeyframe reference = null;
        Map.Entry<Integer, Keyframe> entry = track.keyframesByTick.floorEntry(tick);
        if (entry == null || !(entry.getValue() instanceof TrackEntityKeyframe)) {
            entry = track.keyframesByTick.ceilingEntry(tick);
        }
        if (entry != null && entry.getValue() instanceof TrackEntityKeyframe trackEntityKeyframe) {
            reference = trackEntityKeyframe;
        }

        UUID target;
        TrackingBodyPart trackingBodyPart;
        boolean attached;
        InterpolationType interpolationType;
        if (reference != null) {
            target = reference.target;
            trackingBodyPart = reference.trackingBodyPart;
            attached = reference.attached;
            interpolationType = reference.interpolationType();
        } else {
            Minecraft minecraft = Minecraft.getInstance();
            target = ReplayUI.getSelectedEntity();
            if (target != null && (minecraft.level == null || minecraft.level.getEntities().get(target) == null
                    || (minecraft.player != null && target.equals(minecraft.player.getUUID())))) {
                target = null;
            }
            if (target == null) {
                Entity entity = findEntityInFrontOfCamera();
                if (entity != null) {
                    target = entity.getUUID();
                }
            }
            trackingBodyPart = TrackingBodyPart.BODY;
            attached = true;
            interpolationType = InterpolationType.getDefault();
        }
        if (target == null) {
            return null;
        }

        KeyframeChangeTrackEntity.Anchor anchor = KeyframeChangeTrackEntity.resolveAnchor(target, trackingBodyPart);
        if (anchor == null) {
            return null;
        }

        TrackEntityKeyframe keyframe = new TrackEntityKeyframe(target, trackingBodyPart, 0.0f, 0.0f,
            new Vector3d(), new Vector3d(), 0.0f, attached, interpolationType);
        keyframe.setFromWorld(anchor, camera.eye(), camera.yaw(), camera.pitch(), camera.roll(),
            reference != null ? reference.yawOffset : 0.0f);
        return keyframe;
    }

    // ---------------------------------------------------------------------------------------------------------

    private static class CameraTrackTargetData {
        float[] positionOffset = new float[]{0.0f, 0.0f, 0.0f};
        float[] viewOffset = new float[]{0.0f, 0.0f, 3.0f};
        float[] cameraTrackYaw = new float[]{0.0f};
        float[] cameraTrackPitch = new float[]{0.0f};
        float[] roll = new float[]{0.0f};
        TrackingBodyPart trackingBodyPart = TrackingBodyPart.BODY;
        ImString cameraTrackTarget = new ImString(64);
        UUID validEntityTarget = null;
        boolean captureCamera = true;
    }

    private static @Nullable UUID validateTarget(String uuidStr) {
        try {
            UUID uuid = UUID.fromString(uuidStr.trim());

            ClientLevel level = Minecraft.getInstance().level;
            if (level != null) {
                Entity entity = level.getEntities().get(uuid);
                if (entity != null && entity != Minecraft.getInstance().player) {
                    return uuid;
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    @Override
    public KeyframeCreatePopup<TrackEntityKeyframe> createPopup() {
        CameraTrackTargetData data = new CameraTrackTargetData();

        return () -> {
            if (ImGui.inputText(I18n.get("flashback.entity_uuid"), data.cameraTrackTarget)) {
                data.validEntityTarget = validateTarget(ImGuiHelper.getString(data.cameraTrackTarget));
            }
            if (ImGui.button(I18n.get("flashback.track_entity.pick_looked_at") + "##PickLookedAt")) {
                Entity picked = findEntityInFrontOfCamera();
                if (picked != null) {
                    data.cameraTrackTarget.set(picked.getUUID().toString());
                    data.validEntityTarget = validateTarget(picked.getUUID().toString());
                }
            }
            ImGuiHelper.tooltip(I18n.get("flashback.track_entity.pick_looked_at_tooltip"));

            data.trackingBodyPart = ImGuiHelper.enumCombo(I18n.get("flashback.body_part"), data.trackingBodyPart);

            if (ImGui.checkbox(I18n.get("flashback.track_entity.capture_camera") + "##CaptureCamera", data.captureCamera)) {
                data.captureCamera = !data.captureCamera;
            }
            ImGuiHelper.tooltip(I18n.get("flashback.track_entity.capture_camera_tooltip"));

            if (!data.captureCamera) {
                ImGuiHelper.inputFloat(I18n.get("flashback.yaw_offset"), data.cameraTrackYaw);
                ImGuiHelper.inputFloat(I18n.get("flashback.pitch_offset"), data.cameraTrackPitch);
                ImGuiHelper.inputFloat(I18n.get("flashback.position_offset"), data.positionOffset);
                ImGuiHelper.inputFloat(I18n.get("flashback.view_offset"), data.viewOffset);
                ImGuiHelper.inputFloat(I18n.get("flashback.roll"), data.roll);
            }

            if (data.validEntityTarget == null) ImGui.beginDisabled();
            if ((ImGui.button(I18n.get("flashback.add")) || ReplayUI.consumeConfirm()) && data.validEntityTarget != null) {
                if (data.captureCamera) {
                    KeyframeChangeTrackEntity.Pose camera = currentCameraPose();
                    KeyframeChangeTrackEntity.Anchor anchor = KeyframeChangeTrackEntity.resolveAnchor(data.validEntityTarget, data.trackingBodyPart);
                    if (camera != null && anchor != null) {
                        TrackEntityKeyframe keyframe = new TrackEntityKeyframe(data.validEntityTarget, data.trackingBodyPart, 0.0f, 0.0f,
                            new Vector3d(), new Vector3d(), 0.0f, true, InterpolationType.getDefault());
                        keyframe.setFromWorld(anchor, camera.eye(), camera.yaw(), camera.pitch(), camera.roll(), 0.0f);
                        return keyframe;
                    }
                }
                Vector3d positionOffset = new Vector3d(data.positionOffset[0], data.positionOffset[1], data.positionOffset[2]);
                Vector3d viewOffset = new Vector3d(data.viewOffset[0], data.viewOffset[1], data.viewOffset[2]);
                return new TrackEntityKeyframe(data.validEntityTarget, data.trackingBodyPart, data.cameraTrackYaw[0],
                    data.cameraTrackPitch[0], positionOffset, viewOffset, data.roll[0]);
            }
            if (data.validEntityTarget == null) ImGui.endDisabled();
            ImGui.sameLine();
            if (ImGui.button(I18n.get("gui.cancel")) || ReplayUI.consumeCancel()) {
                ImGui.closeCurrentPopup();
            }
            return null;
        };
    }
}
