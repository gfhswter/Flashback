package com.moulberry.flashback.visuals;

import com.mojang.blaze3d.PrimitiveTopology;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.moulberry.flashback.Utils;
import com.moulberry.flashback.combo_options.Sizing;
import com.moulberry.flashback.editor.ui.windows.TimelineWindow;
import com.moulberry.flashback.keyframe.change.*;
import com.moulberry.flashback.keyframe.handler.KeyframeHandler;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.state.KeyframeTrack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;

public class CameraPath {

    private static FlashbackDrawBuffer cameraPathVertexBuffer = null;
    private static CameraPathArgs lastCameraPathArgs = null;
    private static Vector3d basePosition = null;
    private static int lastEditorStateModCount = 0;
    private static int lastCursorTick = 0;

    public static void renderCameraPath(PoseStack poseStack, CameraRenderState camera, ReplayServer replayServer) {
        RenderSystem.assertOnRenderThread();

        if (Minecraft.getInstance().gui.hud.isHidden()) {
            return;
        }

        EditorState state = replayServer.getEditorState();
        int replayTick = TimelineWindow.getCursorTick();

        // Flashback 3.0: a track-entity camera is drawn relative to where its entity is right now, so the path has
        // to be rebuilt whenever that entity moves, not only when the keyframes or the cursor change
        long anchorSignature;
        {
            long stamp = state.acquireRead();
            try {
                anchorSignature = computeAnchorSignature(state.getCurrentScene(stamp));
            } finally {
                state.release(stamp);
            }
        }

        long visibleRange = ((long) com.moulberry.flashback.editor.ui.PathEditor.visibleRangeStart << 32) | (com.moulberry.flashback.editor.ui.PathEditor.visibleRangeEnd & 0xFFFFFFFFL);
        if (lastEditorStateModCount != state.modCount || lastCursorTick != replayTick || anchorSignature != lastAnchorSignature
                || visibleRange != lastVisibleRange) {
            CameraPathArgs cameraPathArgs;

            long stamp = state.acquireRead();
            try {
                cameraPathArgs = createCameraPathArgs(state.getCurrentScene(stamp), replayTick);
            } finally {
                state.release(stamp);
            }

            if (lastEditorStateModCount != state.modCount || !cameraPathArgs.equals(lastCameraPathArgs) || visibleRange != lastVisibleRange
                    || anchorSignature != lastAnchorSignature) {
                lastCameraPathArgs = cameraPathArgs;
                lastVisibleRange = visibleRange;
                lastAnchorSignature = anchorSignature;

                try (ByteBufferBuilder byteBufferBuilder = new ByteBufferBuilder(1024)) {
                    BufferBuilder bufferBuilder = new BufferBuilder(byteBufferBuilder, PrimitiveTopology.LINES, DefaultVertexFormat.POSITION_COLOR_NORMAL_LINE_WIDTH);
                    Vector3d basePosition = new Vector3d(camera.pos.x, camera.pos.y, camera.pos.z);
                    buildCameraPath(state, basePosition.mul(-1, new Vector3d()), cameraPathArgs, bufferBuilder);

                    if (cameraPathVertexBuffer != null) {
                        cameraPathVertexBuffer.close();
                        cameraPathVertexBuffer = null;
                    }

                    MeshData meshData = bufferBuilder.build();
                    if (meshData != null) {
                        CameraPath.basePosition = basePosition;
                        cameraPathVertexBuffer = new FlashbackDrawBuffer(GpuBuffer.USAGE_MAP_WRITE);
                        cameraPathVertexBuffer.upload(meshData);
                    }
                }
            }

            lastEditorStateModCount = state.modCount;
            lastCursorTick = replayTick;
        }

        if (cameraPathVertexBuffer == null) {
            return;
        }

        var oldFog = RenderSystem.getShaderFog();
        RenderSystem.setShaderFog(Minecraft.getInstance().gameRenderer.fogRenderer.getBuffer(FogRenderer.FogMode.NONE));

        poseStack.pushPose();
        poseStack.translate(basePosition.x-camera.pos.x,
            basePosition.y-camera.pos.y+1.62f, basePosition.z-camera.pos.z);

        var stack = RenderSystem.getModelViewStack();
        stack.pushMatrix();
        stack.set(poseStack.last().pose());

        cameraPathVertexBuffer.draw();

        if (replayServer.replayPaused) {
            var handler = new CapturingKeyframeHandler();
            var fovHandler = new FovCapturingKeyframeHandler();

            fovHandler.fov = Minecraft.getInstance().options.fov().get();
            handler.position = null;
            state.applyKeyframes(handler, replayTick);
            state.applyKeyframes(fovHandler, replayTick);
            if (handler.position != null) {
                try (ByteBufferBuilder byteBufferBuilder = new ByteBufferBuilder(1024)) {
                    BufferBuilder bufferBuilder = new BufferBuilder(byteBufferBuilder, PrimitiveTopology.LINES, DefaultVertexFormat.POSITION_COLOR_NORMAL_LINE_WIDTH);
                    renderCamera(bufferBuilder, handler.position.sub(basePosition, new Vector3d()), handler.angle, fovHandler.fov,
                        getCameraColour(false, true), 1.0f);

                    try (FlashbackDrawBuffer drawBuffer = new FlashbackDrawBuffer(GpuBuffer.USAGE_MAP_WRITE)) {
                        drawBuffer.upload(bufferBuilder.buildOrThrow());
                        drawBuffer.drawRenderType(RenderTypes.LINES.prepare());
                    }
                }
            }
        }

        stack.popMatrix();

        poseStack.popPose();

        RenderSystem.setShaderFog(oldFog);
    }

    private record CameraPathArgs(int lastLastCameraTick, int lastCameraTick, int nextCameraTick, int nextNextCameraTick) {}

    private static CameraPathArgs createCameraPathArgs(EditorScene scene, int replayTick) {
        int lastCameraTick = -1;
        int nextCameraTick = -1;

        for (int trackIndex = 0; trackIndex < scene.keyframeTracks.size(); trackIndex++) {
            KeyframeTrack keyframeTrack = scene.keyframeTracks.get(trackIndex);
            if (keyframeTrack.enabled && isChangeCameraKeyframeType(keyframeTrack.keyframeType.keyframeChangeType()) && !keyframeTrack.keyframesByTick.isEmpty()) {
                var lastEntry = keyframeTrack.keyframesByTick.floorEntry(replayTick);
                var nextEntry = keyframeTrack.keyframesByTick.ceilingEntry(replayTick + 1);

                if (lastEntry != null && (lastCameraTick == -1 || lastEntry.getKey() > lastCameraTick)) {
                    lastCameraTick = lastEntry.getKey();
                }
                if (nextEntry != null && (nextCameraTick == -1 || nextEntry.getKey() < nextCameraTick)) {
                    nextCameraTick = nextEntry.getKey();
                }

                if (lastEntry != null && nextEntry != null) {
                    break;
                }
            }
        }

        int lastLastCameraTick = -1;
        int nextNextCameraTick = -1;

        for (int trackIndex = 0; trackIndex < scene.keyframeTracks.size(); trackIndex++) {
            KeyframeTrack keyframeTrack = scene.keyframeTracks.get(trackIndex);
            if (keyframeTrack.enabled && isChangeCameraKeyframeType(keyframeTrack.keyframeType.keyframeChangeType()) && !keyframeTrack.keyframesByTick.isEmpty()) {
                var lastLastEntry = lastCameraTick == -1 ? null : keyframeTrack.keyframesByTick.floorEntry(lastCameraTick - 1);
                var nextNextEntry = nextCameraTick == -1 ? null : keyframeTrack.keyframesByTick.ceilingEntry(nextCameraTick + 1);

                if (lastLastEntry != null && lastLastCameraTick == -1) {
                    lastLastCameraTick = lastLastEntry.getKey();
                }
                if (nextNextEntry != null && nextNextCameraTick == -1) {
                    nextNextCameraTick = nextNextEntry.getKey();
                }
            }
        }

        return new CameraPathArgs(lastLastCameraTick, lastCameraTick, nextCameraTick, nextNextCameraTick);
    }

    private static long lastVisibleRange = Long.MIN_VALUE;
    private static long lastAnchorSignature = 0;

    /**
     * A number that changes whenever an entity followed by a track-entity camera moves or turns. 0 when the scene
     * has no such camera.
     */
    private static long computeAnchorSignature(EditorScene scene) {
        long signature = 0;
        boolean found = false;
        for (KeyframeTrack keyframeTrack : scene.keyframeTracks) {
            if (!keyframeTrack.enabled || keyframeTrack.keyframeType != com.moulberry.flashback.keyframe.types.TrackEntityKeyframeType.INSTANCE) {
                continue;
            }
            java.util.UUID lastTarget = null;
            com.moulberry.flashback.combo_options.TrackingBodyPart lastPart = null;
            for (com.moulberry.flashback.keyframe.Keyframe keyframe : keyframeTrack.keyframesByTick.values()) {
                if (!(keyframe instanceof com.moulberry.flashback.keyframe.impl.TrackEntityKeyframe trackEntityKeyframe)) {
                    continue;
                }
                found = true;
                if (trackEntityKeyframe.target.equals(lastTarget) && trackEntityKeyframe.trackingBodyPart == lastPart) {
                    continue;
                }
                lastTarget = trackEntityKeyframe.target;
                lastPart = trackEntityKeyframe.trackingBodyPart;

                KeyframeChangeTrackEntity.Anchor anchor = trackEntityKeyframe.resolveAnchor();
                if (anchor != null) {
                    signature = signature * 31 + Double.doubleToLongBits(anchor.position().x);
                    signature = signature * 31 + Double.doubleToLongBits(anchor.position().y);
                    signature = signature * 31 + Double.doubleToLongBits(anchor.position().z);
                    signature = signature * 31 + Float.floatToIntBits(anchor.yaw());
                    signature = signature * 31 + Float.floatToIntBits(anchor.pitch());
                }
            }
        }
        return found ? (signature == 0 ? 1 : signature) : 0;
    }

    /**
     * Evaluates the camera at a tick. Returns false when nothing produced a camera there (for example a track-entity
     * keyframe whose entity has never been in the world).
     */
    private static boolean capture(EditorState state, CapturingKeyframeHandler handler, FovCapturingKeyframeHandler fovHandler, float defaultFov, int tick) {
        handler.position = null;
        handler.angle = null;
        fovHandler.fov = defaultFov;
        state.applyKeyframes(handler, tick);
        state.applyKeyframes(fovHandler, tick);
        return handler.position != null && handler.angle != null;
    }

    private static void buildCameraPath(EditorState state, Vector3d offset, CameraPathArgs args, BufferBuilder bufferBuilder) {
        var handler = new CapturingKeyframeHandler();
        var fovHandler = new FovCapturingKeyframeHandler();
        float defaultFov = Minecraft.getInstance().options.fov().get();

        if (args.lastCameraTick != -1) {
            if (capture(state, handler, fovHandler, defaultFov, args.lastCameraTick)
                    && com.moulberry.flashback.editor.ui.PathEditor.isTickInVisibleRange(args.lastCameraTick)) {
                renderCamera(bufferBuilder, handler.position.add(offset, new Vector3d()), handler.angle, fovHandler.fov,
                    getCameraColour(false, false), 1.0f);
            }

            if (args.lastLastCameraTick != -1) {
                if (capture(state, handler, fovHandler, defaultFov, args.lastLastCameraTick)
                        && com.moulberry.flashback.editor.ui.PathEditor.isTickInVisibleRange(args.lastLastCameraTick)) {
                    renderCamera(bufferBuilder, handler.position.add(offset, new Vector3d()), handler.angle, fovHandler.fov,
                        getCameraColour(false, false), 0.6f);
                }
                renderPath(bufferBuilder, args.lastLastCameraTick, args.lastCameraTick, state, offset, handler, 0.6f);
            }
        }

        if (args.nextCameraTick != -1) {
            if (capture(state, handler, fovHandler, defaultFov, args.nextCameraTick)
                    && com.moulberry.flashback.editor.ui.PathEditor.isTickInVisibleRange(args.nextCameraTick)) {
                renderCamera(bufferBuilder, handler.position.add(offset, new Vector3d()), handler.angle, fovHandler.fov,
                    getCameraColour(false, false), 1.0f);
            }

            if (args.nextNextCameraTick != -1) {
                if (capture(state, handler, fovHandler, defaultFov, args.nextNextCameraTick)
                        && com.moulberry.flashback.editor.ui.PathEditor.isTickInVisibleRange(args.nextNextCameraTick)) {
                    renderCamera(bufferBuilder, handler.position.add(offset, new Vector3d()), handler.angle, fovHandler.fov,
                        getCameraColour(false, false), 0.6f);
                }
                renderPath(bufferBuilder, args.nextCameraTick, args.nextNextCameraTick, state, offset, handler, 0.6f);
            }
        }

        if (args.lastCameraTick != -1 && args.nextCameraTick != -1) {
            renderPath(bufferBuilder, args.lastCameraTick, args.nextCameraTick, state, offset, handler, 1.0f);
        }
    }

    private static int getCameraColour(boolean selected, boolean current) {
        if (current) {
            return 0x20FF20;
        } else if (selected) {
            return 0xFF2020;
        } else {
            return 0xFFFF20;
        }
    }

    private static void renderPath(BufferBuilder bufferBuilder, int fromTick, int toTick,
            EditorState editorState, Vector3d offset, CapturingKeyframeHandler handler, float opacity) {
        // Only the part of the path inside the range picked above the timeline is drawn
        if (com.moulberry.flashback.editor.ui.PathEditor.hasVisibleRange()) {
            fromTick = Math.max(fromTick, com.moulberry.flashback.editor.ui.PathEditor.visibleRangeStart);
            toTick = Math.min(toTick, com.moulberry.flashback.editor.ui.PathEditor.visibleRangeEnd);
            if (fromTick >= toTick) {
                return;
            }
        }

        Vector3d lastPosition = null;

        int step = (toTick - fromTick) / 2000 + 1;

        for (int tick = fromTick; tick <= toTick; tick += step) {
            handler.position = null;
            editorState.applyKeyframes(handler, tick);
            if (handler.position == null) {
                lastPosition = null;
                continue;
            }
            Vector3d position = handler.position.add(offset, new Vector3d());

            if (lastPosition != null) {
                double dx = position.x - lastPosition.x;
                double dy = position.y - lastPosition.y;
                double dz = position.z - lastPosition.z;
                double distanceSq = dx*dx + dy*dy + dz*dz;
                if (distanceSq < 1e-12) {
                    continue;
                }
                float distanceInv = 1f / (float) Math.sqrt(distanceSq);
                dx *= distanceInv;
                dy *= distanceInv;
                dz *= distanceInv;

                bufferBuilder.addVertex((float) lastPosition.x, (float) lastPosition.y, (float) lastPosition.z).setColor(1.0f, 1.0f, 0.1f, 0.0f)
                             .setNormal((float) dx, (float) dy, (float) dz)
                             .setLineWidth(2f);
                bufferBuilder.addVertex((float) position.x, (float) position.y, (float) position.z).setColor(1.0f, 1.0f, 0.1f, opacity)
                             .setNormal((float) dx, (float) dy, (float) dz)
                             .setLineWidth(2f);
            }

            lastPosition = position;
        }
    }

    private static final PoseStack cameraPoseStack = new PoseStack();
    private static void renderCamera(BufferBuilder bufferBuilder, Vector3d position, Quaterniond angle, float fov, int rgb, float opacity) {
        cameraPoseStack.pushPose();
        cameraPoseStack.translate(position.x, position.y, position.z);
        cameraPoseStack.mulPose(new Quaternionf(angle));

        PoseStack.Pose pose = cameraPoseStack.last();

        EditorState editorState = EditorStateManager.getCurrent();

        float aspectRatio;
        if (editorState != null && editorState.replayVisuals.sizing == Sizing.CHANGE_ASPECT_RATIO) {
            aspectRatio = editorState.replayVisuals.changeAspectRatio.aspectRatio();
        } else {
            Window window = Minecraft.getInstance().getWindow();
            aspectRatio = (float) window.getWidth() / window.getHeight();
        }

        float focalLength = Utils.fovToFocalLength(fov);

        float targetArea = (float) Math.sqrt(aspectRatio) * 0.3f;
        float d1 = (float) Math.sqrt(targetArea / aspectRatio * (focalLength*focalLength));
        float d2 = 0.5f;
        float d = (d1 + d2)/2.0f;
        float h = d / focalLength;
        float w = h * aspectRatio;

        float red = ((rgb >> 16) & 0xFF)/255f;
        float green = ((rgb >> 8) & 0xFF)/255f;
        float blue = (rgb & 0xFF)/255f;

        Shapes.line(bufferBuilder, pose, Vec3.ZERO, new Vec3(w, h, d), red, green, blue, opacity);
        Shapes.line(bufferBuilder, pose, new Vec3(w, h, d), new Vec3(-w, h, d), red, green, blue, opacity);
        Shapes.line(bufferBuilder, pose, Vec3.ZERO, new Vec3(-w, h, d), red, green, blue, opacity);
        Shapes.line(bufferBuilder, pose, new Vec3(-w, h, d), new Vec3(-w, -h, d), red, green, blue, opacity);
        Shapes.line(bufferBuilder, pose, Vec3.ZERO, new Vec3(-w, -h, d), red, green, blue, opacity);
        Shapes.line(bufferBuilder, pose, new Vec3(-w, -h, d), new Vec3(w, -h, d), red, green, blue, opacity);
        Shapes.line(bufferBuilder, pose, Vec3.ZERO, new Vec3(w, -h, d), red, green, blue, opacity);
        Shapes.line(bufferBuilder, pose, new Vec3(w, -h, d), new Vec3(w, h, d), red, green, blue, opacity);

        cameraPoseStack.popPose();
    }

    private static boolean isChangeCameraKeyframeType(Class<? extends KeyframeChange> clazz) {
        return clazz == KeyframeChangeCameraPosition.class || clazz == KeyframeChangeCameraPositionOrbit.class
            || clazz == KeyframeChangeTrackEntity.class;
    }

    private static class CapturingKeyframeHandler implements KeyframeHandler {
        private Vector3d position;
        private Quaterniond angle;

        @Override
        public Minecraft getMinecraft() {
            // Needed by track-entity keyframes, which look up their entity in the client level
            return Minecraft.getInstance();
        }

        @Override
        public boolean supportsKeyframeChange(Class<? extends KeyframeChange> clazz) {
            return isChangeCameraKeyframeType(clazz);
        }

        @Override
        public boolean alwaysApplyLastKeyframe() {
            return true;
        }

        @Override
        public void applyCameraPosition(Vector3d position, double yaw, double pitch, double roll) {
            this.position = position;
            this.angle = new Quaterniond().rotationYXZ((float) -Math.toRadians(yaw), (float) Math.toRadians(pitch), (float) -Math.toRadians(roll));
        }
    }

    private static class FovCapturingKeyframeHandler implements KeyframeHandler {
        private float fov;

        @Override
        public boolean supportsKeyframeChange(Class<? extends KeyframeChange> clazz) {
            return clazz == KeyframeChangeFov.class;
        }

        @Override
        public boolean alwaysApplyLastKeyframe() {
            return true;
        }

        @Override
        public void applyFov(float fov) {
            this.fov = fov;
        }
    }

}
