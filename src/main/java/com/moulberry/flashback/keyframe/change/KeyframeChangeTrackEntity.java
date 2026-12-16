package com.moulberry.flashback.keyframe.change;

import com.moulberry.flashback.Interpolation;
import com.moulberry.flashback.combo_options.TrackingBodyPart;
import com.moulberry.flashback.keyframe.handler.KeyframeHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A camera that follows an entity.
 * <p>
 * Two ways of storing the shot:
 * <ul>
 *     <li>legacy (upstream, {@code attached == false}): the camera looks along entity yaw/pitch + offsets and sits at
 *     {@code positionOffset} (world axes) + {@code viewOffset} (rotated by the camera's own yaw/pitch).</li>
 *     <li>Flashback 3.0 attached ({@code attached == true}): {@code positionOffset} is the camera eye in the entity's
 *     frame (x = left, y = up, z = forward, rotated by the entity's yaw only), {@code yawOffset} is the camera yaw
 *     relative to the entity's yaw, {@code pitchOffset} is the camera pitch itself. {@code viewOffset} is unused.
 *     This is an ordinary camera shot that rides along with the entity.</li>
 * </ul>
 */
public record KeyframeChangeTrackEntity(UUID target, TrackingBodyPart trackingBodyPart, float yawOffset, float pitchOffset,
                                        Vector3d positionOffset, Vector3d viewOffset, float roll, boolean attached) implements KeyframeChange {

    public KeyframeChangeTrackEntity(UUID target, TrackingBodyPart trackingBodyPart, float yawOffset, float pitchOffset,
                                     Vector3d positionOffset, Vector3d viewOffset, float roll) {
        this(target, trackingBodyPart, yawOffset, pitchOffset, positionOffset, viewOffset, roll, false);
    }

    /** Where the tracked body part is and which way it faces. */
    public record Anchor(Vector3d position, float yaw, float pitch) {}

    /** A camera in the world: eye position and angles. */
    public record Pose(Vector3d eye, float yaw, float pitch, float roll) {}

    private record AnchorKey(UUID target, TrackingBodyPart trackingBodyPart) {}

    // The entity can be missing for a moment (not spawned yet, out of range): keep using where it was last seen
    private static final Map<AnchorKey, Anchor> lastKnownAnchors = new ConcurrentHashMap<>();
    private static WeakReference<ClientLevel> lastKnownLevel = new WeakReference<>(null);

    /**
     * The pose of the tracked body part right now (interpolated with the current partial tick).
     * Falls back to the last known pose when the entity isn't in the world; null if it has never been seen.
     */
    public static @Nullable Anchor resolveAnchor(@Nullable UUID target, @Nullable TrackingBodyPart trackingBodyPart) {
        if (target == null) {
            return null;
        }
        if (trackingBodyPart == null) {
            trackingBodyPart = TrackingBodyPart.BODY;
        }

        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) {
            return null;
        }
        if (lastKnownLevel.get() != level) {
            lastKnownAnchors.clear();
            lastKnownLevel = new WeakReference<>(level);
        }

        AnchorKey key = new AnchorKey(target, trackingBodyPart);

        Entity entity = level.getEntities().get(target);
        if (entity == null) {
            return lastKnownAnchors.get(key);
        }

        float partialTick = com.moulberry.flashback.visuals.SpectateCamera.partialTick(entity);

        Vec3 limbPosition;
        float yaw;
        float pitch;
        switch (trackingBodyPart) {
            case HEAD -> {
                limbPosition = entity.getEyePosition(partialTick);
                if (entity instanceof LivingEntity livingEntity) {
                    yaw = Mth.rotLerp(partialTick, livingEntity.yHeadRotO, livingEntity.yHeadRot);
                    pitch = livingEntity.getViewXRot(partialTick);
                } else {
                    yaw = entity.getYHeadRot();
                    pitch = entity.getXRot();
                }
            }
            case BODY -> {
                limbPosition = entity.getPosition(partialTick).add(0, entity.getBbHeight() * 0.5f, 0);
                if (entity instanceof LivingEntity livingEntity) {
                    yaw = Mth.rotLerp(partialTick, livingEntity.yBodyRotO, livingEntity.yBodyRot);
                } else {
                    yaw = entity.getYRot();
                }
                pitch = 0.0f;
            }
            case ROOT -> {
                limbPosition = entity.getPosition(partialTick);
                yaw = 0.0f;
                pitch = 0.0f;
            }
            default -> throw new UnsupportedOperationException();
        }

        Anchor anchor = new Anchor(new Vector3d(limbPosition.x, limbPosition.y, limbPosition.z), yaw, pitch);
        lastKnownAnchors.put(key, anchor);
        return anchor;
    }

    /**
     * Turns stored offsets into a camera in the world, relative to the given anchor.
     */
    public static Pose computePose(Anchor anchor, boolean attached, float yawOffset, float pitchOffset,
                                   Vector3d positionOffset, Vector3d viewOffset, float roll) {
        if (attached) {
            Vector3d offset = new Vector3d(positionOffset).rotateY(Math.toRadians(-anchor.yaw()));
            Vector3d eye = new Vector3d(anchor.position()).add(offset);
            return new Pose(eye, anchor.yaw() + yawOffset, pitchOffset, roll);
        }

        float pitch = anchor.pitch() * (float) Math.cos(Math.toRadians(yawOffset));
        float yaw = anchor.yaw() + yawOffset;
        pitch += pitchOffset;

        Vector3d offset = new Vector3d(viewOffset);
        offset.rotateX(Math.toRadians(-pitch));
        offset.rotateY(Math.toRadians(180-yaw));

        Vector3d eye = new Vector3d(
            anchor.position().x + positionOffset.x + offset.x,
            anchor.position().y + positionOffset.y + offset.y,
            anchor.position().z + positionOffset.z + offset.z
        );
        return new Pose(eye, yaw, pitch, roll);
    }

    public @Nullable Pose computePose() {
        Anchor anchor = resolveAnchor(this.target, this.trackingBodyPart);
        if (anchor == null) {
            return null;
        }
        return computePose(anchor, this.attached, this.yawOffset, this.pitchOffset, this.positionOffset, this.viewOffset, this.roll);
    }

    @Override
    public void apply(KeyframeHandler keyframeHandler) {
        Minecraft minecraft = keyframeHandler.getMinecraft();
        if (minecraft == null) {
            return;
        }

        Pose pose = this.computePose();
        if (pose == null) {
            return;
        }

        Vector3d position = new Vector3d(pose.eye());
        LocalPlayer player = minecraft.player;
        if (player != null) {
            position.y -= player.getEyeHeight();
        }
        keyframeHandler.applyCameraPosition(position, pose.yaw(), pose.pitch(), pose.roll());
    }

    @Override
    public KeyframeChange interpolate(KeyframeChange to, double amount) {
        KeyframeChangeTrackEntity other = (KeyframeChangeTrackEntity) to;
        return new KeyframeChangeTrackEntity(
            amount < 0.5 ? this.target : other.target,
            amount < 0.5 ? this.trackingBodyPart : other.trackingBodyPart,
            (float) Interpolation.linear(this.yawOffset, other.yawOffset, amount),
            (float) Interpolation.linear(this.pitchOffset, other.pitchOffset, amount),
            this.positionOffset.lerp(other.positionOffset, amount, new Vector3d()),
            this.viewOffset.lerp(other.viewOffset, amount, new Vector3d()),
            (float) Interpolation.linearAngle(this.roll, other.roll, amount),
            amount < 0.5 ? this.attached : other.attached
        );
    }
}
