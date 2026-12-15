package com.moulberry.flashback.keyframe.impl;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.change.KeyframeChangeSpectate;
import com.moulberry.flashback.keyframe.interpolation.InterpolationType;
import com.moulberry.flashback.keyframe.types.SpectateKeyframeType;
import imgui.moulberry90.ImGui;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.world.entity.Entity;

import java.lang.reflect.Type;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Flashback 3.0: "spectate this entity from here on". Lasts until the next camera or spectate keyframe.
 */
public class SpectateKeyframe extends Keyframe {

    public static final float DEFAULT_DISTANCE = 4.0f;
    public static final float DEFAULT_PITCH = 20.0f;

    public UUID target;
    public boolean thirdPerson;
    public float distance;
    public float yawOffset;
    public float pitchAngle;

    public SpectateKeyframe(UUID target, boolean thirdPerson, float distance, float yawOffset, float pitchAngle) {
        this(target, thirdPerson, distance, yawOffset, pitchAngle, InterpolationType.HOLD);
    }

    public SpectateKeyframe(UUID target, boolean thirdPerson, float distance, float yawOffset, float pitchAngle, InterpolationType interpolationType) {
        this.target = target;
        this.thirdPerson = thirdPerson;
        this.distance = distance;
        this.yawOffset = yawOffset;
        this.pitchAngle = pitchAngle;
        this.interpolationType(interpolationType);
    }

    @Override
    public KeyframeType<?> keyframeType() {
        return SpectateKeyframeType.INSTANCE;
    }

    @Override
    public Keyframe copy() {
        return new SpectateKeyframe(this.target, this.thirdPerson, this.distance, this.yawOffset, this.pitchAngle, this.interpolationType());
    }

    @Override
    public void renderEditKeyframe(Consumer<Consumer<Keyframe>> update) {
        String name = this.target.toString();
        ClientLevel level = Minecraft.getInstance().level;
        if (level != null) {
            Entity entity = level.getEntities().get(this.target);
            if (entity != null) {
                name = entity.getName().getString();
            }
        }
        ImGui.textUnformatted(I18n.get("flashback.spectate_keyframe.target", name));

        if (ImGui.radioButton(I18n.get("flashback.spectate_keyframe.first_person"), !this.thirdPerson) && this.thirdPerson) {
            update.accept(keyframe -> ((SpectateKeyframe) keyframe).thirdPerson = false);
        }
        ImGui.sameLine();
        if (ImGui.radioButton(I18n.get("flashback.spectate_keyframe.third_person"), this.thirdPerson) && !this.thirdPerson) {
            update.accept(keyframe -> ((SpectateKeyframe) keyframe).thirdPerson = true);
        }

        if (this.thirdPerson) {
            float[] input = new float[]{this.distance};
            ImGui.setNextItemWidth(160);
            if (ImGui.sliderFloat(I18n.get("flashback.spectate_keyframe.distance"), input, 1.0f, 20.0f, "%.1f") && input[0] != this.distance) {
                update.accept(keyframe -> ((SpectateKeyframe) keyframe).distance = input[0]);
            }
            input[0] = this.yawOffset;
            ImGui.setNextItemWidth(160);
            if (ImGui.sliderFloat(I18n.get("flashback.spectate_keyframe.yaw_offset"), input, -180.0f, 180.0f, "%.0f°") && input[0] != this.yawOffset) {
                update.accept(keyframe -> ((SpectateKeyframe) keyframe).yawOffset = input[0]);
            }
            input[0] = this.pitchAngle;
            ImGui.setNextItemWidth(160);
            if (ImGui.sliderFloat(I18n.get("flashback.spectate_keyframe.pitch"), input, -89.0f, 89.0f, "%.0f°") && input[0] != this.pitchAngle) {
                update.accept(keyframe -> ((SpectateKeyframe) keyframe).pitchAngle = input[0]);
            }
        }
    }

    @Override
    public KeyframeChange createChange() {
        return new KeyframeChangeSpectate(this.target, this.thirdPerson, this.distance, this.yawOffset, this.pitchAngle);
    }

    @Override
    public KeyframeChange createSmoothInterpolatedChange(Keyframe p1, Keyframe p2, Keyframe p3, float t0, float t1, float t2, float t3, float amount) {
        return this.createChange();
    }

    @Override
    public KeyframeChange createHermiteInterpolatedChange(Map<Float, Keyframe> keyframes, float amount) {
        return this.createChange();
    }

    public static class TypeAdapter implements JsonSerializer<SpectateKeyframe>, JsonDeserializer<SpectateKeyframe> {
        @Override
        public SpectateKeyframe deserialize(JsonElement json, Type typeOfT, JsonDeserializationContext context) throws JsonParseException {
            JsonObject jsonObject = json.getAsJsonObject();
            UUID target = UUID.fromString(jsonObject.get("target").getAsString());
            boolean thirdPerson = jsonObject.has("third_person") && jsonObject.get("third_person").getAsBoolean();
            float distance = jsonObject.has("distance") ? jsonObject.get("distance").getAsFloat() : DEFAULT_DISTANCE;
            float yawOffset = jsonObject.has("yaw_offset") ? jsonObject.get("yaw_offset").getAsFloat() : 0.0f;
            float pitchAngle = jsonObject.has("pitch") ? jsonObject.get("pitch").getAsFloat() : DEFAULT_PITCH;
            return new SpectateKeyframe(target, thirdPerson, distance, yawOffset, pitchAngle, InterpolationType.HOLD);
        }

        @Override
        public JsonElement serialize(SpectateKeyframe src, Type typeOfSrc, JsonSerializationContext context) {
            JsonObject jsonObject = new JsonObject();
            jsonObject.addProperty("target", src.target.toString());
            jsonObject.addProperty("third_person", src.thirdPerson);
            jsonObject.addProperty("distance", src.distance);
            jsonObject.addProperty("yaw_offset", src.yawOffset);
            jsonObject.addProperty("pitch", src.pitchAngle);
            jsonObject.addProperty("type", "spectate");
            jsonObject.add("interpolation_type", context.serialize(src.interpolationType()));
            return jsonObject;
        }
    }

}
