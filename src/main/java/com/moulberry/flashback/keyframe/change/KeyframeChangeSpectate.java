package com.moulberry.flashback.keyframe.change;

import com.moulberry.flashback.keyframe.handler.KeyframeHandler;
import com.moulberry.flashback.visuals.SpectateCamera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.joml.Vector3d;

import java.util.UUID;

/**
 * Flashback 3.0: the camera follows an entity, in first person (from its eyes) or third person (behind it at a
 * distance and angle). Held until the next camera or spectate keyframe. If the entity is gone, the camera keeps
 * the last pose it had.
 */
public record KeyframeChangeSpectate(UUID target, boolean thirdPerson, float distance, float yawOffset, float pitchAngle) implements KeyframeChange {

    @Override
    public void apply(KeyframeHandler keyframeHandler) {
        Minecraft minecraft = keyframeHandler.getMinecraft();
        if (minecraft == null) {
            return;
        }

        SpectateCamera.Pose pose = this.computePose(minecraft);
        if (pose == null) {
            pose = SpectateCamera.lastPose(this.target, this.thirdPerson);
        } else {
            SpectateCamera.rememberPose(this.target, this.thirdPerson, pose);
        }
        if (pose == null) {
            return;
        }

        // Camera keyframes store the feet position, the eye sits above it
        double eyeHeight = minecraft.player != null ? minecraft.player.getEyeHeight() : 1.62;
        Vector3d position = new Vector3d(pose.eye().x, pose.eye().y - eyeHeight, pose.eye().z);
        keyframeHandler.applyCameraPosition(position, pose.yaw(), pose.pitch(), 0.0);
        keyframeHandler.applyHiddenCameraEntity(this.thirdPerson ? null : this.target);
    }

    private SpectateCamera.Pose computePose(Minecraft minecraft) {
        ClientLevel level = minecraft.level;
        if (level == null) {
            return null;
        }
        Entity entity = level.getEntities().get(this.target);
        if (entity == null || entity.isRemoved()) {
            return null;
        }

        float partialTick = minecraft.deltaTracker.getGameTimeDeltaPartialTick(true);
        Vec3 eye = entity.getEyePosition(partialTick);

        float headYaw;
        float headPitch;
        if (entity instanceof LivingEntity livingEntity) {
            headYaw = Mth.rotLerp(partialTick, livingEntity.yHeadRotO, livingEntity.yHeadRot);
            headPitch = livingEntity.getViewXRot(partialTick);
        } else {
            headYaw = entity.getViewYRot(partialTick);
            headPitch = entity.getViewXRot(partialTick);
        }

        if (!this.thirdPerson) {
            return new SpectateCamera.Pose(eye, headYaw, headPitch);
        }

        float yaw = headYaw + this.yawOffset;
        float pitch = Mth.clamp(this.pitchAngle, -89.9f, 89.9f);
        Vec3 look = Vec3.directionFromRotation(pitch, yaw);

        double distance = Math.max(0.5, this.distance);
        Vec3 wanted = eye.subtract(look.scale(distance));

        // Don't go through walls, like the vanilla third person camera
        BlockHitResult hit = level.clip(new ClipContext(eye, wanted, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, CollisionContext.empty()));
        if (hit.getType() != HitResult.Type.MISS) {
            double hitDistance = Math.max(0.3, hit.getLocation().distanceTo(eye) - 0.2);
            wanted = eye.subtract(look.scale(hitDistance));
        }

        return new SpectateCamera.Pose(wanted, yaw, pitch);
    }

    @Override
    public KeyframeChange interpolate(KeyframeChange to, double amount) {
        // Spectate keyframes are cuts, never blends
        return amount < 1.0 ? this : to;
    }
}
