package com.moulberry.flashback.keyframe.handler;

import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import net.minecraft.client.Minecraft;
import org.joml.Vector3d;
import org.joml.Vector3f;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

public interface KeyframeHandler {
    boolean supportsKeyframeChange(Class<? extends KeyframeChange> clazz);

    default Minecraft getMinecraft() {
        return null;
    }

    /**
     * Who a spectate keyframe looks through, told before the camera is worked out. A handler with no client (the
     * replay server) cannot work out the camera, but can find the entity itself.
     */
    default void applySpectateTarget(UUID target) {
    }

    default boolean alwaysApplyLastKeyframe() {
        return false;
    }

    default void applyCameraPosition(Vector3d position, double yaw, double pitch, double roll) {
    }

    default void applyFov(float fov) {
    }

    default void applyTickrate(float tickrate) {
    }

    default void applyFreeze(boolean frozen, int frozenDelay) {
    }

    default void applyTimeOfDay(int timeOfDay) {
    }

    default void applyCameraShake(float frequencyX, float amplitudeX, float frequencyY, float amplitudeY) {
    }

    /** The player whose arm is drawn in first person, or null. Called after {@link #applyHiddenCameraEntity}. */
    default void applyShownHand(UUID entity) {
    }

    /**
     * Flashback 3.0: the entity the camera is inside of (first person spectate keyframe), which should not be
     * drawn. Called right after applyCameraPosition; null means none.
     */
    default void applyHiddenCameraEntity(UUID entity) {
    }


}
