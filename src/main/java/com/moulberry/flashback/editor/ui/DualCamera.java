package com.moulberry.flashback.editor.ui;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.FramebufferUtils;
import com.moulberry.flashback.editor.ui.windows.RenderCameraWindow;
import com.moulberry.flashback.editor.ui.windows.TimelineWindow;
import com.moulberry.flashback.ext.WindowExt;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.change.KeyframeChangeCameraPosition;
import com.moulberry.flashback.keyframe.change.KeyframeChangeCameraPositionOrbit;
import com.moulberry.flashback.keyframe.change.KeyframeChangeCameraShake;
import com.moulberry.flashback.keyframe.change.KeyframeChangeFov;
import com.moulberry.flashback.keyframe.change.KeyframeChangeTrackEntity;
import com.moulberry.flashback.keyframe.handler.KeyframeHandler;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.visuals.FilmTerrain;
import com.moulberry.flashback.visuals.ReplayVisuals;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.Set;

/**
 * Flashback 3.0: Blender-style dual camera.
 * <p>
 * The free camera is the spectator player that the user flies around with. The render camera is what keyframes
 * describe (and what gets exported). While dual camera mode is on, keyframes no longer drag the free camera along;
 * instead every frame the world is rendered a second time from the render camera into {@link #renderTarget},
 * which the "Render" window shows.
 */
public class DualCamera {

    /** Dual camera mode on/off. When off, Flashback behaves exactly like upstream (one camera). */
    public static boolean enabled = true;
    /** Whether to actually render the render-camera preview every frame (costs a second world render). */
    public static boolean livePreview = true;

    /** Pixels drawn for one pixel of the preview window, in each direction. Scaled down smoothly, so edges are clean. */
    private static final int SUPERSAMPLING = 2;
    private static final int MAX_PIXELS = 1920 * 1080;

    // Where the render camera view is drawn, instead of the targets of the free view. Their own, so neither is resized every frame.
    private static RenderTarget previewMain = null;
    private static RenderTarget previewOutline = null;

    private static RenderTarget renderTarget = null;
    private static boolean renderTargetValid = false;
    private static boolean renderingSecondary = false;
    /** The last picture stays while the terrain of the next one is not built yet, so long at most. */
    private static final long MOST_HELD_NANOS = 1_500_000_000L;
    private static long heldSince = 0L;

    // Last captured render camera state
    private static final RenderCameraCapture capture = new RenderCameraCapture();

    /**
     * Dual camera is in effect: the editor UI is open, we're not exporting and the mode is enabled.
     */
    public static boolean isActive() {
        return enabled && ReplayUI.isActive() && !Flashback.isExporting() && Flashback.getReplayServer() != null;
    }

    /**
     * True while the secondary (render camera) pass is being drawn. Editor-only overlays (camera path, selection
     * outlines, markers) should not be drawn into the render view.
     */
    public static boolean isRenderingSecondary() {
        return renderingSecondary;
    }

    @Nullable
    public static RenderTarget getRenderTarget() {
        return renderTargetValid ? renderTarget : null;
    }

    public static boolean hasRenderCameraPose() {
        return capture.position != null;
    }

    /**
     * Evaluates the camera keyframes at the timeline cursor (when paused) or at the current playback tick.
     */
    private static boolean captureRenderCamera() {
        capture.reset();

        ReplayServer replayServer = Flashback.getReplayServer();
        EditorState editorState = EditorStateManager.getCurrent();
        if (replayServer == null || editorState == null) {
            return false;
        }

        float tick = replayServer.replayPaused ? TimelineWindow.getCursorTick()
            : (float) com.moulberry.flashback.playback.LiveCuts.keyframeTick(replayServer, editorState, replayServer.getPartialReplayTick());
        editorState.applyKeyframes(capture, tick);
        com.moulberry.flashback.visuals.SpectateCamera.setHiddenInRenderView(capture.hiddenEntity);
        com.moulberry.flashback.visuals.SpectateCamera.setHandInRenderView(capture.shownHand);
        return capture.position != null;
    }

    /** Shape of the render camera view: the chosen one (e.g. 9:16), or the one of the free view. */
    private static float getAspectRatio(EditorState editorState, float freeViewAspectRatio) {
        if (editorState.replayVisuals.sizing == com.moulberry.flashback.combo_options.Sizing.CHANGE_ASPECT_RATIO) {
            return editorState.replayVisuals.changeAspectRatio.aspectRatio();
        }
        return freeViewAspectRatio;
    }

    /**
     * Moves the free camera to where the render camera currently is.
     */
    public static void syncFreeCameraToRenderCamera() {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }

        if (!captureRenderCamera()) {
            ReplayUI.setInfoOverlayShort("No render camera keyframes yet");
            return;
        }

        if (minecraft.getCameraEntity() != player && minecraft.getConnection() != null) {
            minecraft.getConnection().sendCommand("spectate");
        }

        player.snapTo(capture.position.x, capture.position.y, capture.position.z, (float) capture.yaw, (float) capture.pitch);
        player.getInterpolation().cancel();
        player.setDeltaMovement(Vec3.ZERO);

        EditorState editorState = EditorStateManager.getCurrent();
        if (editorState != null) {
            ReplayVisuals visuals = editorState.replayVisuals;
            visuals.overrideRoll = Math.abs(capture.roll) >= 0.01;
            visuals.overrideRollAmount = visuals.overrideRoll ? (float) capture.roll : 0.0f;
            if (capture.fov != null) {
                visuals.setFov(capture.fov);
            }
            editorState.markDirty();
        }

        ReplayUI.setInfoOverlayShort("Free camera synced to render camera");
    }

    /**
     * Called from Minecraft#renderFrame right before the normal (free camera) frame is updated, extracted and
     * rendered. Renders the world once from the render camera and keeps a copy of the result.
     */
    public static void renderSecondaryPass(Minecraft minecraft, DeltaTracker deltaTracker) {
        renderTargetValid = false;

        if (!isActive() || !livePreview || renderingSecondary || !RenderCameraWindow.isVisible()) {
            return;
        }

        LocalPlayer player = minecraft.player;
        EditorState editorState = EditorStateManager.getCurrent();
        if (player == null || editorState == null || minecraft.level == null || minecraft.getCameraEntity() != player) {
            return;
        }

        if (!captureRenderCamera()) {
            // No camera keyframes: the export would just use the free camera, so the render view mirrors it
            return;
        }

        ReplayServer replayServer = Flashback.getReplayServer();
        if (mayBringFreeCamera(minecraft, replayServer) && !FilmTerrain.isWorldThere(minecraft, capture.position.x, capture.position.z)) {
            // The world is only loaded around the free camera. From too far away the film would play in an empty sky
            player.snapTo(capture.position.x, capture.position.y, capture.position.z, player.getYRot(), player.getXRot());
            player.getInterpolation().cancel();
            player.setDeltaMovement(Vec3.ZERO);
        }

        RenderTarget freeMain = minecraft.gameRenderer.mainRenderTarget();
        RenderTarget freeOutline = minecraft.levelRenderer.entityOutlineTarget;

        // As many pixels as the preview shows, whatever the size of the free view next to it
        float aspect = getAspectRatio(editorState, (float) freeMain.width / Math.max(1, freeMain.height));
        float previewHeight = RenderCameraWindow.getImageHeight() > 0 ? RenderCameraWindow.getImageHeight() : freeMain.height;
        double scale = Math.min(SUPERSAMPLING, Math.sqrt(MAX_PIXELS / Math.max(1.0, (double) previewHeight * previewHeight * aspect)));
        int width = Math.max(16, (int) Math.round(previewHeight * aspect * scale));
        int height = Math.max(16, (int) Math.round(previewHeight * scale));
        WindowExt window = (WindowExt) (Object) minecraft.getWindow();

        // Save free camera state
        double x = player.getX(), y = player.getY(), z = player.getZ();
        double xo = player.xo, yo = player.yo, zo = player.zo;
        double xOld = player.xOld, yOld = player.yOld, zOld = player.zOld;
        float yRot = player.getYRot(), xRot = player.getXRot();
        float yRotO = player.yRotO, xRotO = player.xRotO;

        ReplayVisuals visuals = editorState.replayVisuals;
        boolean overrideFov = visuals.overrideFov;
        float overrideFovAmount = visuals.overrideFovAmount;
        boolean overrideRoll = visuals.overrideRoll;
        float overrideRollAmount = visuals.overrideRollAmount;
        boolean overrideShake = visuals.overrideCameraShake;
        boolean shakeSplit = visuals.cameraShakeSplitParams;
        float shakeXF = visuals.cameraShakeXFrequency, shakeXA = visuals.cameraShakeXAmplitude;
        float shakeYF = visuals.cameraShakeYFrequency, shakeYA = visuals.cameraShakeYAmplitude;

        boolean hadPicture = renderTarget != null && renderTarget.width == width && renderTarget.height == height;
        if (!FilmTerrain.enter(minecraft)) {
            renderTargetValid = hadPicture;
            return;
        }

        renderingSecondary = true;
        try {
            previewMain = FramebufferUtils.resizeOrCreateFramebuffer(previewMain, width, height, true);
            previewOutline = FramebufferUtils.resizeOrCreateFramebuffer(previewOutline, width, height, true);
            minecraft.gameRenderer.mainRenderTarget = previewMain;
            minecraft.levelRenderer.entityOutlineTarget = previewOutline;
            window.flashback$setPreviewSize(width, height);

            // Move to the render camera
            player.snapTo(capture.position.x, capture.position.y, capture.position.z, (float) capture.yaw, (float) capture.pitch);
            player.setOldPosAndRot();

            visuals.overrideRoll = Math.abs(capture.roll) >= 0.01;
            visuals.overrideRollAmount = visuals.overrideRoll ? (float) capture.roll : 0.0f;
            if (capture.fov != null) {
                visuals.setFov(capture.fov);
            }
            if (capture.hasShake) {
                visuals.setCameraShake(capture.shakeXFrequency, capture.shakeXAmplitude, capture.shakeYFrequency, capture.shakeYAmplitude);
            } else {
                visuals.overrideCameraShake = false;
            }

            minecraft.gameRenderer.update(deltaTracker);
            minecraft.gameRenderer.extract(deltaTracker, true);
            RenderSystem.executePendingTasks();
            minecraft.gameRenderer.render(deltaTracker, true);

            long now = System.nanoTime();
            if (FilmTerrain.isComplete() || !hadPicture || heldSince > 0L && now - heldSince > MOST_HELD_NANOS) {
                renderTarget = FramebufferUtils.resizeOrCreateFramebuffer(renderTarget, width, height, false);
                FramebufferUtils.copyOpaque(previewMain.getColorTextureView(), renderTarget);
                if (FilmTerrain.isComplete()) {
                    heldSince = 0L;
                }
            } else if (heldSince <= 0L) {
                heldSince = now;
            }
            renderTargetValid = true;
        } catch (Throwable t) {
            Flashback.LOGGER.error("Dual camera: failed to render the render camera view, turning live preview off", t);
            livePreview = false;
        } finally {
            renderingSecondary = false;
            FilmTerrain.leave(minecraft);
            minecraft.gameRenderer.mainRenderTarget = freeMain;
            minecraft.levelRenderer.entityOutlineTarget = freeOutline;
            window.flashback$setPreviewSize(-1, -1);

            // Restore free camera state
            player.setPos(x, y, z);
            player.xo = xo; player.yo = yo; player.zo = zo;
            player.xOld = xOld; player.yOld = yOld; player.zOld = zOld;
            player.setYRot(yRot); player.setXRot(xRot);
            player.yRotO = yRotO; player.xRotO = xRotO;

            visuals.overrideFov = overrideFov;
            visuals.overrideFovAmount = overrideFovAmount;
            visuals.overrideRoll = overrideRoll;
            visuals.overrideRollAmount = overrideRollAmount;
            visuals.overrideCameraShake = overrideShake;
            visuals.cameraShakeSplitParams = shakeSplit;
            visuals.cameraShakeXFrequency = shakeXF;
            visuals.cameraShakeXAmplitude = shakeXA;
            visuals.cameraShakeYFrequency = shakeYF;
            visuals.cameraShakeYAmplitude = shakeYA;
        }
    }

    // Paused, the free camera is brought to the shot once for each place on the timeline
    private static int broughtAtTick = -1;
    private static java.lang.ref.WeakReference<net.minecraft.client.multiplayer.ClientLevel> broughtInLevel = new java.lang.ref.WeakReference<>(null);

    /**
     * Whether the free camera may be taken to the render camera, when that one is somewhere the client has no world.
     * While the film plays always. When it is paused only right after a jump: the shot would have no terrain and no
     * characters, but then the user can fly wherever they like.
     */
    private static boolean mayBringFreeCamera(Minecraft minecraft, ReplayServer replayServer) {
        if (!replayServer.replayPaused) {
            broughtAtTick = -1;
            return true;
        }
        int tick = TimelineWindow.getCursorTick();
        if (replayServer.getReplayTick() != tick || broughtAtTick == tick && broughtInLevel.get() == minecraft.level) {
            return false;
        }
        broughtAtTick = tick;
        broughtInLevel = new java.lang.ref.WeakReference<>(minecraft.level);
        return true;
    }

    private static class RenderCameraCapture implements KeyframeHandler {
        private static final Set<Class<? extends KeyframeChange>> SUPPORTED = Set.of(
            KeyframeChangeCameraPosition.class, KeyframeChangeCameraPositionOrbit.class, KeyframeChangeTrackEntity.class,
            KeyframeChangeFov.class, KeyframeChangeCameraShake.class, com.moulberry.flashback.keyframe.change.KeyframeChangeSpectate.class
        );

        Vector3d position;
        double yaw, pitch, roll;
        Float fov;
        java.util.UUID hiddenEntity;
        java.util.UUID shownHand;
        boolean hasShake;
        float shakeXFrequency, shakeXAmplitude, shakeYFrequency, shakeYAmplitude;

        void reset() {
            this.position = null;
            this.yaw = this.pitch = this.roll = 0;
            this.fov = null;
            this.hiddenEntity = null;
            this.shownHand = null;
            this.hasShake = false;
        }

        @Override
        public Minecraft getMinecraft() {
            return Minecraft.getInstance();
        }

        @Override
        public boolean supportsKeyframeChange(Class<? extends KeyframeChange> clazz) {
            return SUPPORTED.contains(clazz);
        }

        @Override
        public boolean alwaysApplyLastKeyframe() {
            // Hold the last keyframe after the camera path ends, like the camera does while playing/exporting
            return true;
        }

        @Override
        public void applyCameraPosition(Vector3d position, double yaw, double pitch, double roll) {
            this.position = new Vector3d(position);
            this.yaw = yaw;
            this.pitch = pitch;
            this.roll = roll;
            this.hiddenEntity = null;
            this.shownHand = null;
        }

        @Override
        public void applyShownHand(java.util.UUID entity) {
            this.shownHand = entity;
        }

        @Override
        public void applyHiddenCameraEntity(java.util.UUID entity) {
            this.hiddenEntity = entity;
        }

        @Override
        public void applyFov(float fov) {
            this.fov = fov;
        }

        @Override
        public void applyCameraShake(float frequencyX, float amplitudeX, float frequencyY, float amplitudeY) {
            this.hasShake = true;
            this.shakeXFrequency = frequencyX;
            this.shakeXAmplitude = amplitudeX;
            this.shakeYFrequency = frequencyY;
            this.shakeYAmplitude = amplitudeY;
        }
    }

}
