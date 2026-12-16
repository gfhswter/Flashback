package com.moulberry.flashback.keyframe.types;

import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.change.KeyframeChangeSpectate;
import com.moulberry.flashback.keyframe.impl.SpectateKeyframe;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.editor.ui.SpectateEntityPicker;
import com.moulberry.flashback.state.KeyframeTrack;
import com.moulberry.flashback.visuals.SpectateCamera;
import imgui.moulberry90.ImGui;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Flashback 3.0: spectate keyframes. Added with right click on an entity > spectate keyframe, or on a Spectate track
 * with + or the quick keyframe key. Each keyframe holds until the next one (no blending).
 */
public class SpectateKeyframeType implements KeyframeType<SpectateKeyframe> {

    public static SpectateKeyframeType INSTANCE = new SpectateKeyframeType();

    private SpectateKeyframeType() {
    }

    @Override
    public Class<? extends KeyframeChange> keyframeChangeType() {
        return KeyframeChangeSpectate.class;
    }

    @Override
    public @Nullable String icon() {
        return "";
    }

    @Override
    public String name() {
        return I18n.get("flashback.keyframe.spectate");
    }

    @Override
    public String id() {
        return "SPECTATE";
    }

    @Override
    public @Nullable SpectateKeyframe createDirect() {
        return null;
    }

    @Override
    public @Nullable KeyframeCreatePopup<SpectateKeyframe> createPopup() {
        UUID[] target = new UUID[]{null};
        return () -> {
            UUID picked = SpectateEntityPicker.render(target[0]);
            if (picked != null) {
                target[0] = picked;
            }

            ClientLevel level = Minecraft.getInstance().level;
            Entity entity = target[0] == null || level == null ? null : level.getEntities().get(target[0]);

            SpectateKeyframe created = null;
            if (entity == null) ImGui.beginDisabled();
            if (ImGui.button(I18n.get("flashback.spectate_keyframe.first_person") + "##Create1st") && entity != null) {
                created = SpectateCamera.createKeyframe(entity, SpectateCamera.View.FIRST_PERSON);
            }
            ImGui.sameLine();
            if (ImGui.button(I18n.get("flashback.spectate_keyframe.third_person") + "##Create3rd") && entity != null) {
                created = SpectateCamera.createKeyframe(entity, SpectateCamera.View.THIRD_PERSON);
            }
            ImGui.sameLine();
            if (ImGui.button(I18n.get("flashback.spectate_keyframe.front") + "##CreateFront") && entity != null) {
                created = SpectateCamera.createKeyframe(entity, SpectateCamera.View.FRONT);
            }
            if (entity == null) ImGui.endDisabled();

            ImGui.sameLine();
            if (ImGui.button(I18n.get("gui.cancel")) || ReplayUI.consumeCancel()) {
                ImGui.closeCurrentPopup();
            }
            return created;
        };
    }

    /**
     * A keyframe for the entity being spectated, or the one the camera is pointing at, or else the one the track was
     * already spectating. View settings carry over from the keyframe before it.
     *
     * @return null when there is no entity to spectate
     */
    public static @Nullable SpectateKeyframe createFromCamera(KeyframeTrack track, int tick) {
        Map.Entry<Integer, Keyframe> floor = track.keyframesByTick.floorEntry(tick);
        SpectateKeyframe previous = floor != null && floor.getValue() instanceof SpectateKeyframe keyframe ? keyframe : null;

        Minecraft minecraft = Minecraft.getInstance();
        Entity entity = minecraft.getCameraEntity();
        if (entity == null || entity == minecraft.player) {
            entity = TrackEntityKeyframeType.findEntityInFrontOfCamera();
        }

        if (entity == null || (previous != null && previous.target.equals(entity.getUUID()))) {
            return previous == null ? null : (SpectateKeyframe) previous.copy();
        }

        SpectateKeyframe created = SpectateCamera.createKeyframe(entity, SpectateCamera.View.FIRST_PERSON);
        if (previous != null) {
            created.thirdPerson = previous.thirdPerson;
            created.yawOffset = previous.yawOffset;
            created.pitchAngle = previous.pitchAngle;
        }
        return created;
    }

    @Override
    public boolean allowChangingInterpolationType() {
        return false;
    }

    @Override
    public boolean hasCustomKeyframeChangeCalculation() {
        return true;
    }

    @Override
    public KeyframeChange customKeyframeChange(TreeMap<Integer, Keyframe> keyframes, float tick) {
        Map.Entry<Integer, Keyframe> floor = keyframes.floorEntry((int) Math.floor(tick));
        if (floor == null) {
            return null;
        }
        return floor.getValue().createChange();
    }
}
