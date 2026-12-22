package com.moulberry.flashback.keyframe.change;

import com.moulberry.flashback.combo_options.SpectateFollow;
import com.moulberry.flashback.keyframe.handler.KeyframeHandler;
import com.moulberry.flashback.visuals.SpectateCamera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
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
public record KeyframeChangeSpectate(UUID target, boolean thirdPerson, float distance, float yawOffset, float pitchAngle,
                                     SpectateFollow follow, boolean showHand) implements KeyframeChange {

    @Override
    public void apply(KeyframeHandler keyframeHandler) {
        keyframeHandler.applySpectateTarget(this.target);
        Minecraft minecraft = keyframeHandler.getMinecraft();
        if (minecraft == null) {
            return;
        }

        SpectateCamera.Anchor anchor = SpectateCamera.resolveAnchor(this.target);
        if (anchor == null) {
            return;
        }

        Vec3 eye = anchor.eye();
        float yaw = anchor.headYaw();
        float pitch = anchor.headPitch();

        if (this.thirdPerson) {
            yaw = this.yawOffset + switch (this.follow) {
                case HEAD -> anchor.headYaw();
                case BODY -> anchor.bodyYaw();
                case WORLD -> 0.0f;
            };
            pitch = Mth.clamp(this.pitchAngle, -89.9f, 89.9f);
            eye = thirdPersonEye(minecraft.level, eye, yaw, pitch, Math.max(0.5, this.distance));
        }

        // Camera keyframes store the feet position, the eye sits above it
        double eyeHeight = minecraft.player != null ? minecraft.player.getEyeHeight() : 1.62;
        Vector3d position = new Vector3d(eye.x, eye.y - eyeHeight, eye.z);
        keyframeHandler.applyCameraPosition(position, yaw, pitch, 0.0);
        keyframeHandler.applyHiddenCameraEntity(this.thirdPerson ? null : this.target);
        keyframeHandler.applyShownHand(this.thirdPerson || !this.showHand ? null : this.target);
    }

    private static Vec3 thirdPersonEye(ClientLevel level, Vec3 eye, float yaw, float pitch, double distance) {
        Vec3 look = Vec3.directionFromRotation(pitch, yaw);
        Vec3 wanted = eye.subtract(look.scale(distance));
        if (level == null) {
            return wanted;
        }

        // Don't go through walls, like the vanilla third person camera
        BlockHitResult hit = level.clip(new ClipContext(eye, wanted, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, CollisionContext.empty()));
        if (hit.getType() != HitResult.Type.MISS) {
            double hitDistance = Math.max(0.3, hit.getLocation().distanceTo(eye) - 0.2);
            return eye.subtract(look.scale(hitDistance));
        }
        return wanted;
    }

    @Override
    public KeyframeChange interpolate(KeyframeChange to, double amount) {
        // Spectate keyframes are cuts, never blends
        return amount < 1.0 ? this : to;
    }
}
