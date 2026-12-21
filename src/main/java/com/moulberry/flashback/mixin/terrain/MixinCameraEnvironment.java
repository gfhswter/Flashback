package com.moulberry.flashback.mixin.terrain;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.world.attribute.EnvironmentAttributeProbe;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The colours of the sky, the fog and the water in a frame are mixed from two samples: the tick before and this one.
 * The game takes them at a tick, where the camera was in the frame before. After a cut, or a time of day that
 * jumps, the first tick of the new shot faded from the old sky (a day sky going black in a shot set at night).
 * A frame whose camera jumped, whose recording or time of day changed, starts from what is there.
 */
@Mixin(Camera.class)
public abstract class MixinCameraEnvironment {

    /** Further in one frame than a camera moves in a shot: a cut. */
    @Unique private static final double CUT_DISTANCE = 2.0;
    /**
     * A time of day further than this from the frame before, and much further than it went in the frames before, was
     * set, not passing. In a timelapse the day goes on by about the same step in every tick: that is passing, and the
     * sky fades between the ticks as usual.
     */
    @Unique private static final long TIME_JUMP = 100;

    @Shadow private Level level;
    @Shadow private Vec3 position;
    @Shadow @Final private EnvironmentAttributeProbe attributeProbe;

    @Unique private Vec3 flashback$lastPosition;
    @Unique private Level flashback$lastLevel;
    @Unique private long flashback$lastTime;
    @Unique private int flashback$lastSegment;
    @Unique private double flashback$recentTimeStep;

    @Inject(method = "update", at = @At("TAIL"))
    private void update(DeltaTracker deltaTracker, CallbackInfo ci) {
        if (!Flashback.isInReplay() || this.level == null || this.position == null) {
            this.flashback$lastPosition = null;
            return;
        }
        EditorState editorState = EditorStateManager.getCurrent();
        long time = editorState == null ? -1 : editorState.replayVisuals.overrideTimeOfDay;
        ReplayServer replayServer = Flashback.getReplayServer();
        int segment = replayServer == null ? -1 : replayServer.getSegmentShownAt(replayServer.getReplayTick());
        long timeStep = Math.abs(time - this.flashback$lastTime) % 24000;
        timeStep = Math.min(timeStep, 24000 - timeStep);
        boolean timeSet = timeStep > TIME_JUMP && timeStep > 2 * this.flashback$recentTimeStep;
        this.flashback$recentTimeStep = Math.max(timeStep, this.flashback$recentTimeStep * 0.95);
        boolean jumped = this.flashback$lastPosition != null && (this.level != this.flashback$lastLevel
            || this.position.distanceToSqr(this.flashback$lastPosition) > CUT_DISTANCE * CUT_DISTANCE
            || timeSet || segment != this.flashback$lastSegment);
        this.flashback$lastPosition = this.position;
        this.flashback$lastLevel = this.level;
        this.flashback$lastTime = time;
        this.flashback$lastSegment = segment;
        if (jumped) {
            this.attributeProbe.reset();
            this.attributeProbe.tick(this.level, this.position);
            com.moulberry.flashback.visuals.FilmTerrain.cut();
        }
    }
}
