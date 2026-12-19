package com.moulberry.flashback.keyframe.types;

import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.impl.OverdubKeyframe;
import net.minecraft.client.resources.language.I18n;

/** A track of retakes: every keyframe is one clip, played by the overdub layer and not by keyframe changes. */
public final class OverdubKeyframeType implements KeyframeType<OverdubKeyframe> {
    public static final OverdubKeyframeType INSTANCE = new OverdubKeyframeType();
    private OverdubKeyframeType() {}
    @Override public String name() { return I18n.get("flashback.overdub.track"); }
    @Override public String id() { return "OVERDUB"; }
    @Override public String icon() { return ""; }
    @Override public Class<? extends KeyframeChange> keyframeChangeType() { return null; }
    @Override public boolean allowChangingInterpolationType() { return false; }
    @Override public boolean cullKeyframesInTimelineToTheLeft() { return false; }
    @Override public OverdubKeyframe createDirect() {
        OverdubKeyframe keyframe = new OverdubKeyframe();
        keyframe.name = I18n.get("flashback.overdub.clip.unnamed");
        return keyframe;
    }
    @Override public KeyframeCreatePopup<OverdubKeyframe> createPopup() { return null; }
}
