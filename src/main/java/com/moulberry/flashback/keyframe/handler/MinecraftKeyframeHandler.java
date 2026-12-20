package com.moulberry.flashback.keyframe.handler;

import com.moulberry.flashback.keyframe.change.*;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

import java.util.Set;

/**
 * @param renderCameraOnly when true (dual camera mode), keyframes that belong to the render camera
 *                         (position, FOV, shake) are NOT applied to the free camera. The render camera
 *                         reads them itself, see {@link com.moulberry.flashback.editor.ui.DualCamera}.
 */
public record MinecraftKeyframeHandler(Minecraft minecraft, boolean renderCameraOnly) implements KeyframeHandler {

    private static final Set<Class<? extends KeyframeChange>> supportedChanges = Set.of(
            KeyframeChangeCameraPosition.class, KeyframeChangeCameraPositionOrbit.class, KeyframeChangeTrackEntity.class, KeyframeChangeSpectate.class,
            KeyframeChangeFov.class, KeyframeChangeTimeOfDay.class, KeyframeChangeCameraShake.class
    );

    public MinecraftKeyframeHandler(Minecraft minecraft) {
        this(minecraft, false);
    }

    @Override
    public Minecraft getMinecraft() {
        return this.minecraft;
    }

    @Override
    public boolean supportsKeyframeChange(Class<? extends KeyframeChange> clazz) {
        return supportedChanges.contains(clazz);
    }

    @Override
    public void applyCameraPosition(Vector3d position, double yaw, double pitch, double roll) {
        if (this.renderCameraOnly) {
            return;
        }

        com.moulberry.flashback.visuals.SpectateCamera.setHiddenInMainView(null);

        LocalPlayer player = this.minecraft.player;
        if (player != null) {
            if (this.minecraft.getCameraEntity() != this.minecraft.player) {
                Minecraft.getInstance().getConnection().sendCommand("spectate");
            }

            player.snapTo(position.x, position.y, position.z, (float) yaw, (float) pitch);
            player.getInterpolation().cancel();

            EditorState editorState = EditorStateManager.getCurrent();
            if (editorState != null) {
                if (roll > -0.01 && roll < 0.01) {
                    editorState.replayVisuals.overrideRoll = false;
                    editorState.replayVisuals.overrideRollAmount = 0.0f;
                } else {
                    editorState.replayVisuals.overrideRoll = true;
                    editorState.replayVisuals.overrideRollAmount = (float) roll;
                }
            }

            player.setDeltaMovement(Vec3.ZERO);
        }
    }

    @Override
    public void applyShownHand(java.util.UUID entity) {
        if (!this.renderCameraOnly) {
            com.moulberry.flashback.visuals.SpectateCamera.setHandInMainView(entity);
        }
    }

    @Override
    public void applyHiddenCameraEntity(java.util.UUID entity) {
        if (!this.renderCameraOnly) {
            com.moulberry.flashback.visuals.SpectateCamera.setHiddenInMainView(entity);
        }
    }

    @Override
    public void applyFov(float fov) {
        // Flashback 3.0: FOV keyframes also show in the free view in dual camera mode, otherwise changing FOV
        // looks like it does nothing

        EditorState editorState = EditorStateManager.getCurrent();
        if (editorState != null) {
            editorState.replayVisuals.setFov(fov);
        }
    }

    @Override
    public void applyTimeOfDay(int timeOfDay) {
        EditorState editorState = EditorStateManager.getCurrent();
        if (editorState != null) {
            editorState.replayVisuals.overrideTimeOfDay = timeOfDay;
        }
    }

    @Override
    public void applyCameraShake(float frequencyX, float amplitudeX, float frequencyY, float amplitudeY) {
        if (this.renderCameraOnly) {
            return;
        }

        EditorState editorState = EditorStateManager.getCurrent();
        if (editorState != null) {
            editorState.replayVisuals.setCameraShake(frequencyX, amplitudeX, frequencyY, amplitudeY);
        }
    }
}
