package com.moulberry.flashback.keyframe.impl;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonSerializationContext;
import com.google.gson.JsonSerializer;
import com.moulberry.flashback.combo_options.SpectateFollow;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.editor.ui.SpectateEntityPicker;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.change.KeyframeChangeSpectate;
import com.moulberry.flashback.keyframe.interpolation.InterpolationType;
import com.moulberry.flashback.keyframe.types.SpectateKeyframeType;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.flag.ImGuiSliderFlags;
import net.minecraft.client.resources.language.I18n;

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
    public static final float MIN_DISTANCE = 0.5f;
    public static final float MAX_DISTANCE = 50.0f;

    public UUID target;
    public boolean thirdPerson;
    public float distance;
    public float yawOffset;
    public float pitchAngle;
    /** What the third person camera turns with. */
    public SpectateFollow follow;
    /** In first person: the arm and what the entity holds are drawn, like the player sees them. */
    public boolean showHand;

    public SpectateKeyframe(UUID target, boolean thirdPerson, float distance, float yawOffset, float pitchAngle, SpectateFollow follow) {
        this(target, thirdPerson, distance, yawOffset, pitchAngle, follow, InterpolationType.HOLD);
    }

    public SpectateKeyframe(UUID target, boolean thirdPerson, float distance, float yawOffset, float pitchAngle, SpectateFollow follow, InterpolationType interpolationType) {
        this.target = target;
        this.thirdPerson = thirdPerson;
        this.distance = distance;
        this.yawOffset = yawOffset;
        this.pitchAngle = pitchAngle;
        this.follow = follow == null ? SpectateFollow.HEAD : follow;
        this.interpolationType(interpolationType);
    }

    @Override
    public KeyframeType<?> keyframeType() {
        return SpectateKeyframeType.INSTANCE;
    }

    @Override
    public Keyframe copy() {
        SpectateKeyframe copy = new SpectateKeyframe(this.target, this.thirdPerson, this.distance, this.yawOffset, this.pitchAngle, this.follow, this.interpolationType());
        copy.showHand = this.showHand;
        return copy;
    }

    @Override
    public void renderEditKeyframe(Consumer<Consumer<Keyframe>> update) {
        UUID picked = SpectateEntityPicker.render(this.target);
        if (picked != null && !picked.equals(this.target)) {
            update.accept(keyframe -> ((SpectateKeyframe) keyframe).target = picked);
        }

        if (ImGui.radioButton(I18n.get("flashback.spectate_keyframe.first_person"), !this.thirdPerson) && this.thirdPerson) {
            update.accept(keyframe -> ((SpectateKeyframe) keyframe).thirdPerson = false);
        }
        ImGui.sameLine();
        if (ImGui.radioButton(I18n.get("flashback.spectate_keyframe.third_person"), this.thirdPerson) && !this.thirdPerson) {
            update.accept(keyframe -> ((SpectateKeyframe) keyframe).thirdPerson = true);
        }

        if (!this.thirdPerson) {
            if (ImGui.checkbox(I18n.get("flashback.spectate_keyframe.show_hand"), this.showHand)) {
                boolean show = !this.showHand;
                update.accept(keyframe -> ((SpectateKeyframe) keyframe).showHand = show);
            }
            ImGuiHelper.tooltip(I18n.get("flashback.spectate_keyframe.show_hand_tooltip"));
        }

        if (this.thirdPerson) {
            // One click angles, the sliders below fine tune them
            this.renderAnglePreset(update, "flashback.spectate_keyframe.preset.back", 0.0f, DEFAULT_PITCH);
            ImGui.sameLine();
            this.renderAnglePreset(update, "flashback.spectate_keyframe.preset.front", 180.0f, DEFAULT_PITCH);
            ImGui.sameLine();
            this.renderAnglePreset(update, "flashback.spectate_keyframe.preset.side", 90.0f, 10.0f);
            ImGui.sameLine();
            this.renderAnglePreset(update, "flashback.spectate_keyframe.preset.top", 0.0f, 85.0f);

            float[] input = new float[]{this.distance};
            ImGui.setNextItemWidth(160);
            if (ImGui.sliderFloat(I18n.get("flashback.spectate_keyframe.distance"), input, MIN_DISTANCE, MAX_DISTANCE, "%.1f", ImGuiSliderFlags.Logarithmic) && input[0] != this.distance) {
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

            ImGui.setNextItemWidth(160);
            SpectateFollow newFollow = ImGuiHelper.enumCombo(I18n.get("flashback.spectate_keyframe.follow"), this.follow);
            if (newFollow != this.follow) {
                update.accept(keyframe -> ((SpectateKeyframe) keyframe).follow = newFollow);
            }
            ImGuiHelper.tooltip(I18n.get("flashback.spectate_keyframe.follow_tooltip"));
        }
    }

    private void renderAnglePreset(Consumer<Consumer<Keyframe>> update, String key, float yawOffset, float pitchAngle) {
        if (ImGui.smallButton(I18n.get(key) + "##" + key)) {
            update.accept(keyframe -> {
                ((SpectateKeyframe) keyframe).yawOffset = yawOffset;
                ((SpectateKeyframe) keyframe).pitchAngle = pitchAngle;
            });
        }
    }

    @Override
    public KeyframeChange createChange() {
        return new KeyframeChangeSpectate(this.target, this.thirdPerson, this.distance, this.yawOffset, this.pitchAngle, this.follow, this.showHand);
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
            // Missing in keyframes saved before this option existed: those turned with the head
            SpectateFollow follow = SpectateFollow.HEAD;
            if (jsonObject.has("follow")) {
                try {
                    follow = SpectateFollow.valueOf(jsonObject.get("follow").getAsString());
                } catch (IllegalArgumentException ignored) {}
            }
            SpectateKeyframe keyframe = new SpectateKeyframe(target, thirdPerson, distance, yawOffset, pitchAngle, follow, InterpolationType.HOLD);
            // Keyframes saved before this option existed stay as they were
            keyframe.showHand = jsonObject.has("show_hand") && jsonObject.get("show_hand").getAsBoolean();
            return keyframe;
        }

        @Override
        public JsonElement serialize(SpectateKeyframe src, Type typeOfSrc, JsonSerializationContext context) {
            JsonObject jsonObject = new JsonObject();
            jsonObject.addProperty("target", src.target.toString());
            jsonObject.addProperty("third_person", src.thirdPerson);
            jsonObject.addProperty("distance", src.distance);
            jsonObject.addProperty("yaw_offset", src.yawOffset);
            jsonObject.addProperty("pitch", src.pitchAngle);
            jsonObject.addProperty("follow", src.follow.name());
            if (src.showHand) jsonObject.addProperty("show_hand", true);
            jsonObject.addProperty("type", "spectate");
            jsonObject.add("interpolation_type", context.serialize(src.interpolationType()));
            return jsonObject;
        }
    }

}
