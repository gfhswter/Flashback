package com.moulberry.flashback.keyframe.types;

import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.change.KeyframeChangeSpectate;
import com.moulberry.flashback.keyframe.impl.SpectateKeyframe;
import net.minecraft.client.resources.language.I18n;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.TreeMap;

/**
 * Flashback 3.0: spectate keyframes. Added with right click on an entity > spectate keyframe, not from the track
 * menu, because they need an entity. Each keyframe holds until the next one (no blending).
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
        return null;
    }

    @Override
    public boolean canBeCreatedNormally() {
        return false;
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
