package com.moulberry.flashback.keyframe.impl;

import com.google.common.collect.Maps;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;
import com.moulberry.flashback.combo_options.TrackingBodyPart;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.change.KeyframeChangeTrackEntity;
import com.moulberry.flashback.keyframe.interpolation.InterpolationType;
import com.moulberry.flashback.keyframe.types.TrackEntityKeyframeType;
import com.moulberry.flashback.spline.CatmullRom;
import com.moulberry.flashback.spline.Hermite;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.type.ImString;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.lang.reflect.Type;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

public class TrackEntityKeyframe extends Keyframe {

    public UUID target;
    public TrackingBodyPart trackingBodyPart;
    public float yawOffset;
    public float pitchOffset;
    public final Vector3d positionOffset;
    public final Vector3d viewOffset;
    public float roll;
    /**
     * Flashback 3.0: when true the keyframe is a camera shot stored in the entity's frame, see
     * {@link KeyframeChangeTrackEntity}. Old replays don't have the field and load as false (upstream behaviour).
     */
    public boolean attached;

    public TrackEntityKeyframe(UUID target, TrackingBodyPart trackingBodyPart, float yawOffset, float pitchOffset, Vector3d positionOffset, Vector3d viewOffset, float roll) {
        this(target, trackingBodyPart, yawOffset, pitchOffset, positionOffset, viewOffset, roll, false, InterpolationType.getDefault());
    }

    public TrackEntityKeyframe(UUID target, TrackingBodyPart trackingBodyPart, float yawOffset, float pitchOffset, Vector3d positionOffset, Vector3d viewOffset, float roll, InterpolationType interpolationType) {
        this(target, trackingBodyPart, yawOffset, pitchOffset, positionOffset, viewOffset, roll, false, interpolationType);
    }

    public TrackEntityKeyframe(UUID target, TrackingBodyPart trackingBodyPart, float yawOffset, float pitchOffset, Vector3d positionOffset, Vector3d viewOffset, float roll, boolean attached, InterpolationType interpolationType) {
        this.target = target;
        this.trackingBodyPart = trackingBodyPart == null ? TrackingBodyPart.BODY : trackingBodyPart;
        this.yawOffset = yawOffset;
        this.pitchOffset = pitchOffset;
        this.positionOffset = positionOffset;
        this.viewOffset = viewOffset;
        this.roll = roll;
        this.attached = attached;
        this.interpolationType(interpolationType);
    }

    @Override
    public KeyframeType<?> keyframeType() {
        return TrackEntityKeyframeType.INSTANCE;
    }

    @Override
    public Keyframe copy() {
        return new TrackEntityKeyframe(this.target, this.trackingBodyPart, this.yawOffset, this.pitchOffset,
            new Vector3d(this.positionOffset), new Vector3d(this.viewOffset), this.roll, this.attached, this.interpolationType());
    }

    /** Copies everything except the interpolation type. */
    public void copyValuesFrom(TrackEntityKeyframe other) {
        this.target = other.target;
        this.trackingBodyPart = other.trackingBodyPart;
        this.yawOffset = other.yawOffset;
        this.pitchOffset = other.pitchOffset;
        this.positionOffset.set(other.positionOffset);
        this.viewOffset.set(other.viewOffset);
        this.roll = other.roll;
        this.attached = other.attached;
    }

    // ---------------------------------------------------------------------------------------------------------
    // World <-> entity relative

    public @Nullable KeyframeChangeTrackEntity.Anchor resolveAnchor() {
        return KeyframeChangeTrackEntity.resolveAnchor(this.target, this.trackingBodyPart);
    }

    /** Where this keyframe puts the camera in the world, for the given entity pose. */
    public KeyframeChangeTrackEntity.Pose worldPose(KeyframeChangeTrackEntity.Anchor anchor) {
        return KeyframeChangeTrackEntity.computePose(anchor, this.attached, this.yawOffset, this.pitchOffset,
            this.positionOffset, this.viewOffset, this.roll);
    }

    /**
     * Stores a camera given in world space as offsets relative to the entity pose. Works for both the attached and
     * the legacy representation. The yaw offset stays within half a turn of its previous value, so interpolation
     * between neighbouring keyframes goes the short way round.
     */
    public void setFromWorld(KeyframeChangeTrackEntity.Anchor anchor, Vector3d eye, float yaw, float pitch, float roll) {
        this.setFromWorld(anchor, eye, yaw, pitch, roll, this.yawOffset);
    }

    public void setFromWorld(KeyframeChangeTrackEntity.Anchor anchor, Vector3d eye, float yaw, float pitch, float roll, float referenceYawOffset) {
        float newYawOffset = referenceYawOffset + Mth.wrapDegrees((yaw - anchor.yaw()) - referenceYawOffset);
        this.yawOffset = newYawOffset;
        this.roll = roll;

        if (this.attached) {
            this.pitchOffset = pitch;
            this.positionOffset.set(eye).sub(anchor.position()).rotateY(Math.toRadians(anchor.yaw()));
            this.viewOffset.set(0, 0, 0);
        } else {
            this.pitchOffset = pitch - anchor.pitch() * (float) Math.cos(Math.toRadians(newYawOffset));
            // Inverse of KeyframeChangeTrackEntity#computePose: the world axis offset is kept, the rest goes into viewOffset
            Vector3d view = new Vector3d(eye).sub(anchor.position()).sub(this.positionOffset);
            view.rotateY(Math.toRadians(yaw - 180));
            view.rotateX(Math.toRadians(pitch));
            this.viewOffset.set(view);
        }
    }

    /** Switches between the attached and the legacy representation, keeping the camera where it is if possible. */
    public void setAttached(boolean attached) {
        if (this.attached == attached) {
            return;
        }
        KeyframeChangeTrackEntity.Anchor anchor = this.resolveAnchor();
        if (anchor == null) {
            this.attached = attached;
            return;
        }
        KeyframeChangeTrackEntity.Pose pose = this.worldPose(anchor);
        this.attached = attached;
        if (!attached) {
            this.positionOffset.set(0, 0, 0);
        }
        this.setFromWorld(anchor, pose.eye(), pose.yaw(), pose.pitch(), pose.roll());
    }

    // ---------------------------------------------------------------------------------------------------------

    @Override
    public void renderEditKeyframe(Consumer<Consumer<Keyframe>> update) {
        ImString target = new ImString(this.target.toString());
        target.inputData.isResizable = true;
        if (ImGui.inputText(I18n.get("flashback.entity_uuid"), target)) {
            try {
                String uuidStr = ImGuiHelper.getString(target);
                UUID uuid = UUID.fromString(uuidStr);

                ClientLevel level = Minecraft.getInstance().level;
                if (level != null) {
                    Entity entity = level.getEntities().get(uuid);
                    if (entity != null && entity != Minecraft.getInstance().player) {
                        update.accept(keyframe -> ((TrackEntityKeyframe)keyframe).target = uuid);
                    }
                }
            } catch (Exception ignored) {}
        }

        ClientLevel level = Minecraft.getInstance().level;
        Entity targetEntity = level == null ? null : level.getEntities().get(this.target);
        if (targetEntity != null) {
            ImGui.textDisabled(I18n.get("flashback.track_entity.entity_name", targetEntity.getName().getString()));
        } else {
            ImGui.textDisabled(I18n.get("flashback.track_entity.entity_missing"));
        }

        if (ImGui.button(I18n.get("flashback.track_entity.pick_looked_at") + "##PickLookedAt")) {
            Entity picked = TrackEntityKeyframeType.findEntityInFrontOfCamera();
            if (picked != null) {
                UUID uuid = picked.getUUID();
                update.accept(keyframe -> ((TrackEntityKeyframe)keyframe).target = uuid);
            }
        }
        ImGuiHelper.tooltip(I18n.get("flashback.track_entity.pick_looked_at_tooltip"));

        TrackingBodyPart trackingBodyPart = ImGuiHelper.enumCombo(I18n.get("flashback.body_part"), this.trackingBodyPart);
        if (trackingBodyPart != this.trackingBodyPart) {
            update.accept(keyframe -> ((TrackEntityKeyframe)keyframe).trackingBodyPart = trackingBodyPart);
        }

        if (ImGui.checkbox(I18n.get("flashback.track_entity.attached") + "##Attached", this.attached)) {
            boolean newAttached = !this.attached;
            update.accept(keyframe -> ((TrackEntityKeyframe)keyframe).setAttached(newAttached));
        }
        ImGuiHelper.tooltip(I18n.get("flashback.track_entity.attached_tooltip"));

        if (ImGui.button(I18n.get("flashback.track_entity.set_from_camera") + "##SetFromCamera")) {
            KeyframeChangeTrackEntity.Pose camera = TrackEntityKeyframeType.currentCameraPose();
            if (camera != null) {
                update.accept(keyframe -> {
                    TrackEntityKeyframe trackEntityKeyframe = (TrackEntityKeyframe) keyframe;
                    KeyframeChangeTrackEntity.Anchor anchor = trackEntityKeyframe.resolveAnchor();
                    if (anchor != null) {
                        trackEntityKeyframe.setFromWorld(anchor, camera.eye(), camera.yaw(), camera.pitch(), camera.roll());
                    }
                });
            }
        }
        ImGuiHelper.tooltip(I18n.get("flashback.track_entity.set_from_camera_tooltip"));

        float[] input = new float[]{this.yawOffset};
        if (ImGuiHelper.inputFloat(I18n.get(this.attached ? "flashback.track_entity.yaw" : "flashback.yaw_offset"), input)) {
            if (input[0] != this.yawOffset) {
                update.accept(keyframe -> ((TrackEntityKeyframe)keyframe).yawOffset = input[0]);
            }
        }
        input[0] = this.pitchOffset;
        if (ImGuiHelper.inputFloat(I18n.get(this.attached ? "flashback.pitch" : "flashback.pitch_offset"), input)) {
            if (input[0] != this.pitchOffset) {
                update.accept(keyframe -> ((TrackEntityKeyframe)keyframe).pitchOffset = input[0]);
            }
        }
        float[] positionOffset = new float[]{(float) this.positionOffset.x, (float) this.positionOffset.y, (float) this.positionOffset.z};
        if (ImGuiHelper.inputFloat(I18n.get(this.attached ? "flashback.track_entity.offset" : "flashback.position_offset"), positionOffset)) {
            if (positionOffset[0] != (float) this.positionOffset.x) {
                update.accept(keyframe -> ((TrackEntityKeyframe)keyframe).positionOffset.x = positionOffset[0]);
            }
            if (positionOffset[1] != (float) this.positionOffset.y) {
                update.accept(keyframe -> ((TrackEntityKeyframe)keyframe).positionOffset.y = positionOffset[1]);
            }
            if (positionOffset[2] != (float) this.positionOffset.z) {
                update.accept(keyframe -> ((TrackEntityKeyframe)keyframe).positionOffset.z = positionOffset[2]);
            }
        }
        if (!this.attached) {
            float[] viewOffset = new float[]{(float) this.viewOffset.x, (float) this.viewOffset.y, (float) this.viewOffset.z};
            if (ImGuiHelper.inputFloat(I18n.get("flashback.view_offset"), viewOffset)) {
                if (viewOffset[0] != (float) this.viewOffset.x) {
                    update.accept(keyframe -> ((TrackEntityKeyframe)keyframe).viewOffset.x = viewOffset[0]);
                }
                if (viewOffset[1] != (float) this.viewOffset.y) {
                    update.accept(keyframe -> ((TrackEntityKeyframe)keyframe).viewOffset.y = viewOffset[1]);
                }
                if (viewOffset[2] != (float) this.viewOffset.z) {
                    update.accept(keyframe -> ((TrackEntityKeyframe)keyframe).viewOffset.z = viewOffset[2]);
                }
            }
        }
        input[0] = this.roll;
        if (ImGuiHelper.inputFloat(I18n.get("flashback.roll"), input)) {
            if (input[0] != this.roll) {
                update.accept(keyframe -> ((TrackEntityKeyframe)keyframe).roll = input[0]);
            }
        }
    }

    @Override
    public KeyframeChange createChange() {
        return new KeyframeChangeTrackEntity(this.target, this.trackingBodyPart, this.yawOffset, this.pitchOffset, this.positionOffset, this.viewOffset, this.roll, this.attached);
    }

    @Override
    public KeyframeChange createSmoothInterpolatedChange(Keyframe p1, Keyframe p2, Keyframe p3, float t0, float t1, float t2, float t3, float amount) {
        float time1 = t1 - t0;
        float time2 = t2 - t0;
        float time3 = t3 - t0;

        TrackEntityKeyframe nearest = amount < 0.5 ? (TrackEntityKeyframe) p1 : (TrackEntityKeyframe) p2;
        UUID target = nearest.target;
        TrackingBodyPart trackingBodyPart = nearest.trackingBodyPart;
        boolean attached = nearest.attached;

        // Note: we don't use CatmullRom#degrees because we want to allow multiple rotations in a single orbit
        float yawOffset = CatmullRom.value(this.yawOffset, ((TrackEntityKeyframe)p1).yawOffset, ((TrackEntityKeyframe)p2).yawOffset,
            ((TrackEntityKeyframe)p3).yawOffset, time1, time2, time3, amount);
        float pitchOffset = CatmullRom.value(this.pitchOffset, ((TrackEntityKeyframe)p1).pitchOffset, ((TrackEntityKeyframe)p2).pitchOffset,
            ((TrackEntityKeyframe)p3).pitchOffset, time1, time2, time3, amount);

        Vector3d positionOffset = CatmullRom.position(this.positionOffset,
            ((TrackEntityKeyframe)p1).positionOffset, ((TrackEntityKeyframe)p2).positionOffset,
            ((TrackEntityKeyframe)p3).positionOffset, time1, time2, time3, amount);
        Vector3d viewOffset = CatmullRom.position(this.viewOffset,
            ((TrackEntityKeyframe)p1).viewOffset, ((TrackEntityKeyframe)p2).viewOffset,
            ((TrackEntityKeyframe)p3).viewOffset, time1, time2, time3, amount);

        float roll = CatmullRom.degrees(this.roll,
            ((TrackEntityKeyframe)p1).roll, ((TrackEntityKeyframe)p2).roll,
            ((TrackEntityKeyframe)p3).roll, time1, time2, time3, amount);

        return new KeyframeChangeTrackEntity(target, trackingBodyPart, yawOffset, pitchOffset, positionOffset, viewOffset, roll, attached);
    }

    @Override
    public KeyframeChange createHermiteInterpolatedChange(Map<Float, Keyframe> keyframes, float amount) {
        float lowestTickDelta = Float.MAX_VALUE;
        UUID target = null;
        TrackingBodyPart trackingBodyPart = null;
        boolean attached = false;
        for (Map.Entry<Float, Keyframe> entry : keyframes.entrySet()) {
            float tickDelta = Math.abs(entry.getKey() - amount);
            if (tickDelta < lowestTickDelta) {
                lowestTickDelta = tickDelta;
                target = ((TrackEntityKeyframe)entry.getValue()).target;
                trackingBodyPart = ((TrackEntityKeyframe)entry.getValue()).trackingBodyPart;
                attached = ((TrackEntityKeyframe)entry.getValue()).attached;
            }
        }


        // Note: we don't use Hermite#degrees because we want to allow multiple rotations in a single orbit
        float yawOffset = (float) Hermite.value(Maps.transformValues(keyframes, k -> (double) ((TrackEntityKeyframe)k).yawOffset), amount);
        float pitchOffset = (float) Hermite.value(Maps.transformValues(keyframes, k -> (double) ((TrackEntityKeyframe)k).pitchOffset), amount);

        Vector3d positionOffset = Hermite.position(Maps.transformValues(keyframes, k -> ((TrackEntityKeyframe)k).positionOffset), amount);
        Vector3d viewOffset = Hermite.position(Maps.transformValues(keyframes, k -> ((TrackEntityKeyframe)k).viewOffset), amount);

        double roll = Hermite.degrees(Maps.transformValues(keyframes, k -> (double) ((TrackEntityKeyframe)k).roll), amount);

        return new KeyframeChangeTrackEntity(target, trackingBodyPart, yawOffset, pitchOffset, positionOffset, viewOffset, (float) roll, attached);
    }

    public static class TypeAdapter implements JsonSerializer<TrackEntityKeyframe>, JsonDeserializer<TrackEntityKeyframe> {
        @Override
        public TrackEntityKeyframe deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
            JsonObject jsonObject = json.getAsJsonObject();
            UUID target = context.deserialize(jsonObject.get("target"), UUID.class);
            TrackingBodyPart bodyPart = context.deserialize(jsonObject.get("bodyPart"), TrackingBodyPart.class);
            float yawOffset = jsonObject.get("yawOffset").getAsFloat();
            float pitchOffset = jsonObject.get("pitchOffset").getAsFloat();
            Vector3d positionOffset = context.deserialize(jsonObject.get("positionOffset"), Vector3d.class);
            Vector3d viewOffset = context.deserialize(jsonObject.get("viewOffset"), Vector3d.class);
            float roll = 0.0f;
            if (jsonObject.has("roll")) {
                roll = jsonObject.get("roll").getAsFloat();
            }
            // Flashback 3.0: missing in replays saved by older versions, which only know the legacy representation
            boolean attached = jsonObject.has("attached") && jsonObject.get("attached").getAsBoolean();
            InterpolationType interpolationType = context.deserialize(jsonObject.get("interpolation_type"), InterpolationType.class);
            if (positionOffset == null) positionOffset = new Vector3d();
            if (viewOffset == null) viewOffset = new Vector3d();
            return new TrackEntityKeyframe(target, bodyPart, yawOffset, pitchOffset, positionOffset, viewOffset, roll, attached, interpolationType);
        }

        @Override
        public JsonElement serialize(TrackEntityKeyframe src, Type typeOfSrc, JsonSerializationContext context) {
            JsonObject jsonObject = new JsonObject();
            jsonObject.add("target", context.serialize(src.target));
            jsonObject.add("bodyPart", context.serialize(src.trackingBodyPart));
            jsonObject.addProperty("yawOffset", src.yawOffset);
            jsonObject.addProperty("pitchOffset", src.pitchOffset);
            jsonObject.add("positionOffset", context.serialize(src.positionOffset));
            jsonObject.add("viewOffset", context.serialize(src.viewOffset));
            jsonObject.addProperty("type", "track_entity");
            jsonObject.addProperty("roll", src.roll);
            if (src.attached) {
                jsonObject.addProperty("attached", true);
            }
            jsonObject.add("interpolation_type", context.serialize(src.interpolationType()));
            return jsonObject;
        }
    }

}
