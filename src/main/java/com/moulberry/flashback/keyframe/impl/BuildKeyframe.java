package com.moulberry.flashback.keyframe.impl;

import com.google.gson.*;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.worldbuild.BuildBlocks;
import com.moulberry.flashback.worldbuild.BuildTimeline;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.editor.ui.UiKit;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.interpolation.InterpolationType;
import com.moulberry.flashback.keyframe.types.BuildKeyframeType;
import com.moulberry.flashback.playback.ReplayServer;
import imgui.moulberry90.ImDrawList;
import imgui.moulberry90.ImGui;
import net.minecraft.client.resources.language.I18n;

import java.lang.reflect.Type;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;

/** Blocks built in the replay's world, as a clip: they stand from the clip's start to its end. */
public final class BuildKeyframe extends Keyframe {
    /** The clip itself, wherever it is moved. */
    public UUID id = UUID.randomUUID();
    public String name = "";
    /** 0: until the end of the film. */
    public int durationTicks;
    public BuildBlocks blocks = BuildBlocks.EMPTY;
    /** Set by the Inspector and the timeline right before {@link #renderEditKeyframe}: the tick this clip starts at. */
    public transient int editTick = -1;

    public BuildKeyframe() {
        this.interpolationType(InterpolationType.HOLD);
    }

    @Override public KeyframeType<?> keyframeType() { return BuildKeyframeType.INSTANCE; }

    @Override
    public Keyframe copy() {
        BuildKeyframe copy = new BuildKeyframe();
        copy.id = this.id;
        copy.name = this.name;
        copy.durationTicks = this.durationTicks;
        copy.blocks = this.blocks;
        return copy;
    }

    @Override public KeyframeChange createChange() { return null; }
    @Override public KeyframeChange createSmoothInterpolatedChange(Keyframe p1, Keyframe p2, Keyframe p3, float t0, float t1, float t2, float t3, float amount) { return null; }
    @Override public KeyframeChange createHermiteInterpolatedChange(Map<Float, Keyframe> keyframes, float tick) { return null; }

    public boolean covers(int start, int tick) {
        return tick >= start && (this.durationTicks <= 0 || tick < start + this.durationTicks);
    }

    /** How long the clip is when it starts at {@code start}; one that stays until the end goes to the end of the film. */
    public int lengthFrom(int start) {
        if (this.durationTicks > 0) return this.durationTicks;
        ReplayServer server = Flashback.getReplayServer();
        return server == null ? 1 : Math.max(1, server.getTotalReplayTicks() - start);
    }

    @Override
    public float getCustomWidthInTicks() {
        return this.durationTicks > 0 ? this.durationTicks : lengthFrom(Math.max(0, this.editTick));
    }

    private String label() {
        return (this.name == null || this.name.isBlank() ? I18n.get("flashback.build.clip") : this.name) + " (" + this.blocks.count() + ")";
    }

    @Override
    public void drawOnTimeline(ImDrawList drawList, int keyframeSize, float x, float y, int colour,
                               float timelineScale, float minTimelineX, float maxTimelineX, int tick, TreeMap<Integer, Keyframe> keyframeTimes) {
        this.editTick = tick;
        float full = x + Math.max(keyframeSize * 2, lengthFrom(tick) / timelineScale);
        float right = full;
        var next = keyframeTimes.ceilingEntry(tick + 1);
        if (next != null) right = Math.min(right, x + Math.max(keyframeSize, (next.getKey() - tick) / timelineScale));
        int alpha = colour & 0xFF000000;
        if (full > right) {
            // The blocks go on under the next clip
            drawList.addRectFilled(right, y + keyframeSize - 3, Math.min(full, maxTimelineX), y + keyframeSize, alpha | 0x4FA04F);
        }
        drawList.addRectFilled(x, y - keyframeSize, Math.min(right, maxTimelineX), y + keyframeSize, alpha | 0x3C7A3C, 3);
        drawList.addRect(x, y - keyframeSize, Math.min(right, maxTimelineX), y + keyframeSize, (colour & 0xFFFFFF) == 0xFFFFFF ? alpha | 0x6FC86F : colour, 3);
        float textLeft = Math.max(x, minTimelineX) + 4;
        if (right - textLeft > 12) {
            drawList.pushClipRect(Math.max(x, minTimelineX), y - keyframeSize, Math.min(right, maxTimelineX), y + keyframeSize, true);
            drawList.addText(textLeft, y - ImGui.getTextLineHeight() / 2, alpha | 0xFFFFFF, label());
            drawList.popClipRect();
        }
    }

    @Override
    public void renderEditKeyframe(Consumer<Consumer<Keyframe>> update) {
        UiKit.hint(I18n.get("flashback.build.clip_hint"));
        int[] box = this.blocks.bounds();
        if (box != null) {
            ImGui.textDisabled(I18n.get("flashback.build.size", box[3] - box[0] + 1, box[4] - box[1] + 1, box[5] - box[2] + 1, this.blocks.count()));
            if (ImGui.button(I18n.get("flashback.tp") + "##BuildTeleport")) BuildTimeline.lookAt(box);
        }
        var nameField = ImGuiHelper.createResizableImString(this.name == null ? "" : this.name);
        if (ImGui.inputText(I18n.get("flashback.overdub.take_name") + "##BuildName", nameField)) {
            String value = ImGuiHelper.getString(nameField);
            update.accept(keyframe -> ((BuildKeyframe) keyframe).name = value);
        }
        boolean untilEnd = this.durationTicks <= 0;
        if (UiKit.checkbox(I18n.get("flashback.build.until_end"), untilEnd)) {
            int length = untilEnd ? Math.max(20, this.editTick < 0 ? 100 : lengthFrom(this.editTick)) : 0;
            update.accept(keyframe -> ((BuildKeyframe) keyframe).durationTicks = length);
        }
        if (!untilEnd) {
            float[] length = {this.durationTicks / 20f};
            if (UiKit.slider(I18n.get("flashback.overdub.clip.length") + "##BuildLength", length, 0.05f, 120, "%.2f s")) {
                int ticks = Math.max(1, Math.round(length[0] * 20));
                update.accept(keyframe -> ((BuildKeyframe) keyframe).durationTicks = ticks);
            }
        }
        boolean target = this.id.equals(BuildTimeline.target);
        if (UiKit.checkbox(I18n.get("flashback.build.add_here"), target)) BuildTimeline.target = target ? null : this.id;
        UiKit.hint(I18n.get("flashback.build.add_here_hint"));
    }

    public static class TypeAdapter implements JsonSerializer<BuildKeyframe>, JsonDeserializer<BuildKeyframe> {
        @Override
        public BuildKeyframe deserialize(JsonElement json, Type type, JsonDeserializationContext context) throws JsonParseException {
            JsonObject object = json.getAsJsonObject();
            BuildKeyframe keyframe = new BuildKeyframe();
            if (object.has("id")) keyframe.id = UUID.fromString(object.get("id").getAsString());
            if (object.has("name")) keyframe.name = object.get("name").getAsString();
            if (object.has("duration")) keyframe.durationTicks = Math.max(0, object.get("duration").getAsInt());
            if (object.has("dimensions")) keyframe.blocks = BuildBlocks.load(object.getAsJsonObject("dimensions"));
            return keyframe;
        }

        @Override
        public JsonElement serialize(BuildKeyframe src, Type type, JsonSerializationContext context) {
            JsonObject object = new JsonObject();
            object.addProperty("id", src.id.toString());
            object.addProperty("name", src.name == null ? "" : src.name);
            object.addProperty("duration", src.durationTicks);
            object.add("dimensions", src.blocks.save());
            object.addProperty("type", "world_build");
            return object;
        }
    }
}
