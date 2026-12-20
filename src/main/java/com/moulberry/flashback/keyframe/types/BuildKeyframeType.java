package com.moulberry.flashback.keyframe.types;

import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.impl.BuildKeyframe;
import net.minecraft.client.resources.language.I18n;

/** A track of what was built in the replay's world: shown by the build layer, not by keyframe changes. */
public final class BuildKeyframeType implements KeyframeType<BuildKeyframe> {
    public static final BuildKeyframeType INSTANCE = new BuildKeyframeType();
    private BuildKeyframeType() {}
    @Override public String name() { return I18n.get("flashback.build.track"); }
    @Override public String id() { return "WORLD_BUILD"; }
    @Override public String icon() { return "\uea44"; }
    @Override public Class<? extends KeyframeChange> keyframeChangeType() { return null; }
    @Override public boolean allowChangingInterpolationType() { return false; }
    @Override public boolean cullKeyframesInTimelineToTheLeft() { return false; }
    @Override public boolean canBeCreatedNormally() { return false; }
    @Override public BuildKeyframe createDirect() { return null; }
    @Override public KeyframeCreatePopup<BuildKeyframe> createPopup() { return null; }
}
