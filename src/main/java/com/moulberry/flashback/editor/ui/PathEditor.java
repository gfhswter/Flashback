package com.moulberry.flashback.editor.ui;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.SelectedKeyframes;
import com.moulberry.flashback.editor.ui.windows.TimelineWindow;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.change.KeyframeChangeCameraPosition;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.change.KeyframeChangeCameraPositionOrbit;
import com.moulberry.flashback.keyframe.change.KeyframeChangeTrackEntity;
import com.moulberry.flashback.keyframe.handler.KeyframeHandler;
import com.moulberry.flashback.keyframe.impl.CameraKeyframe;
import com.moulberry.flashback.keyframe.impl.TrackEntityKeyframe;
import com.moulberry.flashback.keyframe.types.CameraKeyframeType;
import com.moulberry.flashback.keyframe.types.TrackEntityKeyframeType;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorSceneHistoryAction;
import com.moulberry.flashback.state.EditorSceneHistoryEntry;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.state.KeyframeTrack;
import imgui.moulberry90.ImDrawList;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.ImGuiIO;
import imgui.moulberry90.flag.ImGuiKey;
import imgui.moulberry90.flag.ImGuiMouseButton;
import imgui.moulberry90.flag.ImGuiPopupFlags;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Flashback 3.0: Blender-style editing of the render camera path, drawn over the free camera view.
 *
 * <ul>
 *     <li>The whole path of the render camera is drawn, with a point for every camera keyframe.</li>
 *     <li>Click a point to select it, Shift+click to add/remove, Shift+drag on empty space for box select,
 *     Alt+A to deselect everything. The selection is the same one the timeline uses.</li>
 *     <li>G moves the selection, R rotates it around its centre (positions and camera angles).
 *     While moving/rotating: X/Y/Z lock to an axis, Ctrl snaps, left click/Enter confirms, right click/Esc cancels.</li>
 *     <li>A gizmo with X/Y/Z arrows sits on the selection: drag an arrow to move along that axis.</li>
 * </ul>
 *
 * Everything is drawn with ImGui on top of the game image, so it needs no extra world rendering.
 */
public class PathEditor {

    public static boolean enabled = true;

    // Camera keyframes store the player's feet position; the camera sits at spectator eye height above it
    private static final double EYE_HEIGHT = 1.62;

    private static final int COLOUR_PATH = 0xC020E0FF;
    private static final int COLOUR_POINT = 0xFF30F0FF;
    private static final int COLOUR_POINT_SELECTED = 0xFF0090FF;
    private static final int COLOUR_OUTLINE = 0xFF000000;
    private static final int COLOUR_HOVER = 0xFFFFFFFF;
    private static final int[] AXIS_COLOURS = {0xFF4040FF, 0xFF40E040, 0xFFFF7040};
    private static final String[] AXIS_NAMES = {"X", "Y", "Z"};

    private enum Mode { NONE, BOX_SELECT, GRAB, ROTATE, AXIS_DRAG, DRAG_MOVE }

    // A click on a camera point that may turn into a drag (move the point by dragging it with the mouse)
    private static boolean pendingDrag = false;
    private static float pendingDragX;
    private static float pendingDragY;

    // keyframe is a CameraKeyframe or a TrackEntityKeyframe. For a track-entity keyframe the eye is where the camera
    // would be relative to its entity as the entity stands right now (the replay doesn't know where the entity will
    // be at the keyframe's own tick without seeking there), so those points ride along with the entity.
    private record Point(int trackIndex, int tick, KeyframeType<?> type, Keyframe keyframe, Vector3d eye) {}
    private record Editing(int trackIndex, int tick, KeyframeType<?> type, Keyframe live, Keyframe original) {}

    private static Mode mode = Mode.NONE;
    private static int axisConstraint = -1;
    private static float startMouseX;
    private static float startMouseY;
    private static float lastRotateAngle;
    private static double rotateAccumulated;
    private static final Vector3d pivot = new Vector3d();
    private static final List<Editing> editing = new ArrayList<>();
    private static EditorState editingState = null;
    private static boolean consumedMouse = false;

    private static final List<Point> points = new ArrayList<>();
    private static float[] pointScreen = new float[0];
    private static boolean[] pointVisible = new boolean[0];

    private static final List<Vector3d> pathSamples = new ArrayList<>();
    private static EditorState samplesState = null;
    private static int samplesModCount = 0;
    private static int samplesSceneIndex = -1;
    // Changes when an entity followed by a track-entity camera moves, so the path gets rebuilt around it
    private static long anchorSignature = 0;
    private static long samplesAnchorSignature = 0;
    private static int samplesRangeStart = -1;
    private static int samplesRangeEnd = -1;

    // Projection of the last rendered main frame
    private static Matrix4f projection;
    private static Quaternionf view;
    private static Quaternionf viewInverse;
    private static Vec3 cameraPos;
    private static float frameLeft;
    private static float frameTop;

    /**
     * True when the path editor used the mouse this frame, so the viewport must not start looking around
     * or open the entity menu.
     */
    /**
     * Visible range picked on the bar above the timeline. Only the camera keyframes and the part of the path inside it
     * are shown in the 3D view, so a busy path stays usable. -1 = no range, everything is visible.
     */
    public static int visibleRangeStart = -1;
    public static int visibleRangeEnd = -1;

    public static boolean hasVisibleRange() {
        return visibleRangeStart >= 0 && visibleRangeEnd > visibleRangeStart;
    }

    public static boolean isTickInVisibleRange(int tick) {
        return !hasVisibleRange() || (tick >= visibleRangeStart && tick <= visibleRangeEnd);
    }

    public static boolean consumedMouse() {
        return consumedMouse;
    }

    public static boolean isBusy() {
        return mode != Mode.NONE;
    }

    public static void renderViewportOverlay(boolean mainWindowHovered) {
        consumedMouse = false;

        ReplayServer replayServer = Flashback.getReplayServer();
        EditorState state = EditorStateManager.getCurrent();
        boolean usable = enabled && replayServer != null && state != null && ReplayUI.isActive()
            && ReplayUI.lastProjectionMatrix != null && ReplayUI.lastViewQuaternion != null && ReplayUI.lastCameraPos != null
            && Minecraft.getInstance().gui.screen() == null;

        if (!usable || (editingState != null && editingState != state)) {
            cancelModal();
            pendingDrag = false;
            mode = Mode.NONE;
            if (!usable) {
                return;
            }
        }

        projection = ReplayUI.lastProjectionMatrix;
        view = ReplayUI.lastViewQuaternion;
        viewInverse = new Quaternionf(view).conjugate();
        cameraPos = ReplayUI.lastCameraPos;
        frameLeft = ImGui.getMainViewport().getPosX() + ReplayUI.frameX;
        frameTop = ImGui.getMainViewport().getPosY() + ReplayUI.frameY;

        boolean modal = mode == Mode.GRAB || mode == Mode.ROTATE || mode == Mode.AXIS_DRAG || mode == Mode.DRAG_MOVE;

        state.updateRealtimeMappingsIfNeeded();
        long stamp = state.acquireRead();
        try {
            EditorScene scene = state.getCurrentScene(stamp);
            collectPoints(scene);
            TimelineWindow.getSelectedKeyframesList().removeIf(k -> !k.checkValid(scene));

            boolean anchorMoved = samplesAnchorSignature != anchorSignature;
            if (samplesState != state || samplesModCount != state.modCount || samplesSceneIndex != state.getSceneIndex() || anchorMoved
                    || samplesRangeStart != visibleRangeStart || samplesRangeEnd != visibleRangeEnd) {
                // Fewer samples while things are changing every frame (dragging, or the tracked entity is moving)
                rebuildSamples(state, scene, stamp, modal || (anchorMoved && samplesState == state) ? 300 : 800);
                samplesState = state;
                samplesModCount = state.modCount;
                samplesSceneIndex = state.getSceneIndex();
                samplesAnchorSignature = anchorSignature;
                samplesRangeStart = visibleRangeStart;
                samplesRangeEnd = visibleRangeEnd;
            }
        } finally {
            state.release(stamp);
        }

        if (points.isEmpty() && pathSamples.isEmpty()) {
            cancelModal();
            mode = Mode.NONE;
            return;
        }

        projectPoints();

        ImGuiIO io = ReplayUI.getIO();
        float mouseX = io.getMousePosX();
        float mouseY = io.getMousePosY();
        boolean mouseInFrame = mouseX >= frameLeft && mouseX <= frameLeft + ReplayUI.frameWidth
            && mouseY >= frameTop && mouseY <= frameTop + ReplayUI.frameHeight;
        boolean canInteract = mainWindowHovered && mouseInFrame && !ReplayUI.isMovingCamera()
            && !ImGui.isPopupOpen("", ImGuiPopupFlags.AnyPopup);
        boolean canUseKeys = canInteract && !io.getWantTextInput();

        // Selection centre and gizmo
        Vector3d centre = selectionCentre();
        float[] gizmoCentre = null;
        float[][] gizmoEnds = null;
        if (centre != null) {
            float[] c = new float[2];
            if (project(centre, c)) {
                gizmoCentre = c;
                double axisLength = Math.max(0.3, centre.distance(cameraPos.x, cameraPos.y, cameraPos.z) * 0.15);
                gizmoEnds = new float[3][];
                for (int axis = 0; axis < 3; axis++) {
                    Vector3d end = new Vector3d(centre);
                    end.setComponent(axis, end.get(axis) + axisLength);
                    float[] e = new float[2];
                    if (project(end, e)) {
                        gizmoEnds[axis] = e;
                    }
                }
            }
        }

        int hoveredPoint = -1;
        int hoveredAxis = -1;
        if (mode == Mode.NONE && canInteract) {
            // The whole yellow camera frame drawn in the world can be clicked, not only the dot in its middle
            float bestScore = Float.MAX_VALUE;
            Vector3f right = cameraAxis(1, 0, 0);
            float[] edge = new float[2];
            for (int i = 0; i < points.size(); i++) {
                if (!pointVisible[i]) continue;
                float dx = pointScreen[i*2] - mouseX;
                float dy = pointScreen[i*2+1] - mouseY;
                float d = (float) Math.sqrt(dx*dx + dy*dy);
                float radius = 10f;
                Vector3d side = new Vector3d(points.get(i).eye()).add(right.x * 0.45, right.y * 0.45, right.z * 0.45);
                if (project(side, edge)) {
                    float ex = edge[0] - pointScreen[i*2];
                    float ey = edge[1] - pointScreen[i*2+1];
                    radius = Math.max(radius, Math.min(90f, (float) Math.sqrt(ex*ex + ey*ey)));
                }
                if (d <= radius) {
                    float score = d / radius;
                    if (score < bestScore) {
                        bestScore = score;
                        hoveredPoint = i;
                    }
                }
            }

            if (gizmoCentre != null) {
                float bestAxisDistance = 7f;
                for (int axis = 0; axis < 3; axis++) {
                    float[] end = gizmoEnds[axis];
                    if (end == null) continue;
                    float d = distanceToSegment(mouseX, mouseY, gizmoCentre[0], gizmoCentre[1], end[0], end[1], 0.25f);
                    if (d < bestAxisDistance) {
                        bestAxisDistance = d;
                        hoveredAxis = axis;
                    }
                }
                if (hoveredAxis >= 0) {
                    hoveredPoint = -1;
                }
            }
        }

        // Input
        if (mode == Mode.NONE) {
            if (canInteract && ImGui.isMouseClicked(ImGuiMouseButton.Left)) {
                if (hoveredAxis >= 0) {
                    startModal(Mode.AXIS_DRAG, state, mouseX, mouseY);
                    axisConstraint = hoveredAxis;
                    consumedMouse = true;
                } else if (hoveredPoint >= 0) {
                    Point clicked = points.get(hoveredPoint);
                    // Clicking an already selected point keeps the group, so the whole selection can be dragged
                    if (io.getKeyShift() || !isSelected(clicked)) {
                        select(clicked, io.getKeyShift());
                    }
                    TimelineWindow.setSelectedTrackIndex(clicked.trackIndex());
                    pendingDrag = !io.getKeyShift();
                    pendingDragX = mouseX;
                    pendingDragY = mouseY;
                    consumedMouse = true;
                } else if (io.getKeyShift()) {
                    mode = Mode.BOX_SELECT;
                    startMouseX = mouseX;
                    startMouseY = mouseY;
                    consumedMouse = true;
                }
            } else if (pendingDrag) {
                consumedMouse = true;
                if (!ImGui.isMouseDown(ImGuiMouseButton.Left)) {
                    pendingDrag = false;
                } else {
                    float mdx = mouseX - pendingDragX;
                    float mdy = mouseY - pendingDragY;
                    if (mdx*mdx + mdy*mdy > 4f*4f) {
                        pendingDrag = false;
                        startModal(Mode.DRAG_MOVE, state, pendingDragX, pendingDragY);
                    }
                }
            } else if (canUseKeys) {
                if (io.getKeyAlt() && ImGuiHelper.isGlfwBindingClicked(GLFW.GLFW_KEY_A, false)) {
                    TimelineWindow.getSelectedKeyframesList().clear();
                } else if (!io.getKeyCtrl() && !io.getKeyAlt() && ImGuiHelper.isGlfwBindingClicked(GLFW.GLFW_KEY_G, false)) {
                    if (centre == null) {
                        ReplayUI.setInfoOverlayShort(I18n.get("flashback.path_editor.select_first"));
                    } else {
                        startModal(Mode.GRAB, state, mouseX, mouseY);
                    }
                } else if (!io.getKeyCtrl() && !io.getKeyAlt() && ImGuiHelper.isGlfwBindingClicked(GLFW.GLFW_KEY_R, false)) {
                    if (centre == null) {
                        ReplayUI.setInfoOverlayShort(I18n.get("flashback.path_editor.select_first"));
                    } else {
                        startModal(Mode.ROTATE, state, mouseX, mouseY);
                    }
                }
            }
        } else if (mode == Mode.BOX_SELECT) {
            consumedMouse = true;
            if (!ImGui.isMouseDown(ImGuiMouseButton.Left)) {
                float minX = Math.min(startMouseX, mouseX);
                float maxX = Math.max(startMouseX, mouseX);
                float minY = Math.min(startMouseY, mouseY);
                float maxY = Math.max(startMouseY, mouseY);
                for (int i = 0; i < points.size(); i++) {
                    if (!pointVisible[i]) continue;
                    float px = pointScreen[i*2];
                    float py = pointScreen[i*2+1];
                    if (px >= minX && px <= maxX && py >= minY && py <= maxY) {
                        addToSelection(points.get(i));
                    }
                }
                mode = Mode.NONE;
            }
        } else {
            consumedMouse = true;
            updateModal(state, io, mouseX, mouseY);
        }

        // Drawing
        ImDrawList drawList = ImGui.getBackgroundDrawList();
        drawList.pushClipRect(frameLeft, frameTop, frameLeft + ReplayUI.frameWidth, frameTop + ReplayUI.frameHeight, true);
        try {
            // The "camera path" checkbox in the visuals window hides the line here too, the dots stay clickable
            if (state.replayVisuals.cameraPath) {
                drawPath(drawList);
            }
            drawPoints(drawList, hoveredPoint);
            if (gizmoCentre != null && (mode == Mode.NONE || mode == Mode.AXIS_DRAG)) {
                int activeAxis = mode == Mode.AXIS_DRAG ? axisConstraint : hoveredAxis;
                drawGizmo(drawList, gizmoCentre, gizmoEnds, activeAxis);
            }
            if (mode == Mode.GRAB || mode == Mode.ROTATE) {
                drawConstraintLine(drawList);
            }
            if (mode == Mode.BOX_SELECT) {
                drawList.addRectFilled(Math.min(startMouseX, mouseX), Math.min(startMouseY, mouseY),
                    Math.max(startMouseX, mouseX), Math.max(startMouseY, mouseY), 0x30FFFFFF);
                drawList.addRect(Math.min(startMouseX, mouseX), Math.min(startMouseY, mouseY),
                    Math.max(startMouseX, mouseX), Math.max(startMouseY, mouseY), 0xC0FFFFFF);
            }
            if (mode == Mode.GRAB || mode == Mode.ROTATE || mode == Mode.AXIS_DRAG || mode == Mode.DRAG_MOVE) {
                drawStatus(drawList);
            }
            if (hoveredPoint >= 0) {
                Point point = points.get(hoveredPoint);
                String label = I18n.get("flashback.path_editor.point_tooltip", point.tick());
                drawList.addText(pointScreen[hoveredPoint*2] + 10, pointScreen[hoveredPoint*2+1] - 18, COLOUR_HOVER, label);
            }
        } finally {
            drawList.popClipRect();
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Points, path and projection

    private static void collectPoints(EditorScene scene) {
        points.clear();
        long signature = 0;
        for (int trackIndex = 0; trackIndex < scene.keyframeTracks.size(); trackIndex++) {
            KeyframeTrack track = scene.keyframeTracks.get(trackIndex);
            if (!track.enabled) {
                continue;
            }
            if (track.keyframeType == CameraKeyframeType.INSTANCE) {
                for (Map.Entry<Integer, Keyframe> entry : track.keyframesByTick.entrySet()) {
                    if (!isTickInVisibleRange(entry.getKey())) {
                        continue;
                    }
                    if (entry.getValue() instanceof CameraKeyframe cameraKeyframe) {
                        Vector3d eye = new Vector3d(cameraKeyframe.position).add(0, EYE_HEIGHT, 0);
                        points.add(new Point(trackIndex, entry.getKey(), track.keyframeType, cameraKeyframe, eye));
                    }
                }
            } else if (track.keyframeType == TrackEntityKeyframeType.INSTANCE) {
                for (Map.Entry<Integer, Keyframe> entry : track.keyframesByTick.entrySet()) {
                    if (!(entry.getValue() instanceof TrackEntityKeyframe trackEntityKeyframe)) {
                        continue;
                    }
                    KeyframeChangeTrackEntity.Anchor anchor = trackEntityKeyframe.resolveAnchor();
                    if (anchor == null) {
                        continue;
                    }
                    signature = signature * 31 + Double.doubleToLongBits(anchor.position().x);
                    signature = signature * 31 + Double.doubleToLongBits(anchor.position().y);
                    signature = signature * 31 + Double.doubleToLongBits(anchor.position().z);
                    signature = signature * 31 + Float.floatToIntBits(anchor.yaw());
                    signature = signature * 31 + Float.floatToIntBits(anchor.pitch());
                    if (!isTickInVisibleRange(entry.getKey())) {
                        continue;
                    }
                    Vector3d eye = new Vector3d(trackEntityKeyframe.worldPose(anchor).eye());
                    points.add(new Point(trackIndex, entry.getKey(), track.keyframeType, trackEntityKeyframe, eye));
                }
            }
        }
        anchorSignature = signature;
    }

    /**
     * The camera a keyframe describes, in the world. Null if it can't be placed (a track-entity keyframe whose
     * entity has never been in the world).
     */
    private static KeyframeChangeTrackEntity.Pose poseOf(Keyframe keyframe) {
        if (keyframe instanceof CameraKeyframe cameraKeyframe) {
            return new KeyframeChangeTrackEntity.Pose(new Vector3d(cameraKeyframe.position).add(0, EYE_HEIGHT, 0),
                cameraKeyframe.yaw, cameraKeyframe.pitch, cameraKeyframe.roll);
        } else if (keyframe instanceof TrackEntityKeyframe trackEntityKeyframe) {
            KeyframeChangeTrackEntity.Anchor anchor = trackEntityKeyframe.resolveAnchor();
            return anchor == null ? null : trackEntityKeyframe.worldPose(anchor);
        }
        return null;
    }

    /**
     * Writes a world camera into the live keyframe of an edit. A track-entity keyframe gets it converted back into
     * offsets relative to its entity.
     */
    private static void writePose(Editing entry, Vector3d eye, float yaw, float pitch, float roll) {
        if (entry.live() instanceof CameraKeyframe live) {
            live.position.set(eye).sub(0, EYE_HEIGHT, 0);
            live.yaw = yaw;
            live.pitch = pitch;
            live.roll = roll;
        } else if (entry.live() instanceof TrackEntityKeyframe live && entry.original() instanceof TrackEntityKeyframe original) {
            KeyframeChangeTrackEntity.Anchor anchor = original.resolveAnchor();
            if (anchor == null) {
                return;
            }
            live.copyValuesFrom(original);
            live.setFromWorld(anchor, eye, yaw, pitch, roll);
        }
    }

    private static void restoreOriginal(Editing entry) {
        if (entry.live() instanceof CameraKeyframe live && entry.original() instanceof CameraKeyframe original) {
            live.position.set(original.position);
            live.yaw = original.yaw;
            live.pitch = original.pitch;
            live.roll = original.roll;
        } else if (entry.live() instanceof TrackEntityKeyframe live && entry.original() instanceof TrackEntityKeyframe original) {
            live.copyValuesFrom(original);
        }
    }

    private static boolean isCameraChange(Class<? extends KeyframeChange> clazz) {
        return clazz == KeyframeChangeCameraPosition.class || clazz == KeyframeChangeCameraPositionOrbit.class
            || clazz == KeyframeChangeTrackEntity.class;
    }

    private static void rebuildSamples(EditorState state, EditorScene scene, long stamp, int maxSamples) {
        pathSamples.clear();

        int first = Integer.MAX_VALUE;
        int last = Integer.MIN_VALUE;
        for (KeyframeTrack track : scene.keyframeTracks) {
            if (!track.enabled || track.keyframesByTick.isEmpty()) continue;
            Class<? extends KeyframeChange> changeType = track.keyframeType.keyframeChangeType();
            if (changeType == null || !isCameraChange(changeType)) continue;
            first = Math.min(first, track.keyframesByTick.firstKey());
            last = Math.max(last, track.keyframesByTick.lastKey());
        }
        if (first < last && hasVisibleRange()) {
            first = Math.max(first, visibleRangeStart);
            last = Math.min(last, visibleRangeEnd);
        }
        if (first >= last) {
            return;
        }

        PositionCapture capture = new PositionCapture();
        int span = last - first;
        int count = Math.max(1, Math.min(maxSamples, span * 4));
        for (int i = 0; i <= count; i++) {
            float tick = first + span * (float) i / count;
            capture.position = null;
            state.applyKeyframes(capture, tick, stamp);
            if (capture.position != null) {
                pathSamples.add(new Vector3d(capture.position).add(0, EYE_HEIGHT, 0));
            }
        }
    }

    private static void projectPoints() {
        if (pointScreen.length < points.size() * 2) {
            pointScreen = new float[points.size() * 2];
            pointVisible = new boolean[points.size()];
        }
        float[] out = new float[2];
        for (int i = 0; i < points.size(); i++) {
            pointVisible[i] = project(points.get(i).eye(), out);
            pointScreen[i*2] = out[0];
            pointScreen[i*2+1] = out[1];
        }
    }

    /**
     * World position to screen position (ImGui coordinates), using the last rendered main frame.
     * Returns false when the position is behind the camera or far outside the view.
     */
    private static boolean project(Vector3d world, float[] out) {
        Vector3f local = new Vector3f((float) (world.x - cameraPos.x), (float) (world.y - cameraPos.y), (float) (world.z - cameraPos.z));
        viewInverse.transform(local);
        Vector4f clip = new Vector4f(local, 1.0f);
        projection.transform(clip);
        if (clip.w <= 0.05f) {
            return false;
        }
        float ndcX = clip.x / clip.w;
        float ndcY = clip.y / clip.w;
        if (Math.abs(ndcX) > 20 || Math.abs(ndcY) > 20) {
            return false;
        }
        out[0] = frameLeft + (ndcX + 1) * 0.5f * ReplayUI.frameWidth;
        out[1] = frameTop + (1 - ndcY) * 0.5f * ReplayUI.frameHeight;
        return true;
    }

    private static Vector3f cameraAxis(float x, float y, float z) {
        return view.transform(new Vector3f(x, y, z));
    }

    private static float distanceToSegment(float px, float py, float ax, float ay, float bx, float by, float minT) {
        float abx = bx - ax;
        float aby = by - ay;
        float lengthSq = abx*abx + aby*aby;
        if (lengthSq < 1e-3f) return Float.MAX_VALUE;
        float t = ((px - ax)*abx + (py - ay)*aby) / lengthSq;
        if (t < minT) return Float.MAX_VALUE;
        t = Math.min(1.0f, t);
        float cx = ax + abx*t - px;
        float cy = ay + aby*t - py;
        return (float) Math.sqrt(cx*cx + cy*cy);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Selection

    private static boolean isSelected(Point point) {
        for (SelectedKeyframes selected : TimelineWindow.getSelectedKeyframesList()) {
            if (selected.trackIndex() == point.trackIndex() && selected.type() == point.type()) {
                return selected.keyframeTicks().contains(point.tick());
            }
        }
        return false;
    }

    private static void select(Point point, boolean toggle) {
        List<SelectedKeyframes> list = TimelineWindow.getSelectedKeyframesList();
        if (!toggle) {
            list.clear();
        }
        TimelineWindow.setSelectedTrackIndex(point.trackIndex());
        for (SelectedKeyframes selected : list) {
            if (selected.trackIndex() == point.trackIndex() && selected.type() == point.type()) {
                if (toggle && selected.keyframeTicks().contains(point.tick())) {
                    selected.keyframeTicks().remove(point.tick());
                } else {
                    selected.keyframeTicks().add(point.tick());
                }
                return;
            }
        }
        IntSet ticks = new IntOpenHashSet();
        ticks.add(point.tick());
        list.add(new SelectedKeyframes(point.type(), point.trackIndex(), ticks));
    }

    private static void addToSelection(Point point) {
        if (!isSelected(point)) {
            select(point, true);
        }
    }

    private static Vector3d selectionCentre() {
        Vector3d sum = new Vector3d();
        int count = 0;
        for (Point point : points) {
            if (isSelected(point)) {
                sum.add(point.eye());
                count += 1;
            }
        }
        return count == 0 ? null : sum.div(count);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Move / rotate

    private static void startModal(Mode newMode, EditorState state, float mouseX, float mouseY) {
        editing.clear();
        Vector3d sum = new Vector3d();
        for (Point point : points) {
            if (isSelected(point)) {
                editing.add(new Editing(point.trackIndex(), point.tick(), point.type(), point.keyframe(), point.keyframe().copy()));
                sum.add(point.eye());
            }
        }
        if (editing.isEmpty()) {
            return;
        }
        pivot.set(sum.div(editing.size()));
        mode = newMode;
        axisConstraint = -1;
        startMouseX = mouseX;
        startMouseY = mouseY;
        rotateAccumulated = 0;
        lastRotateAngle = Float.NaN;
        editingState = state;
    }

    private static void updateModal(EditorState state, ImGuiIO io, float mouseX, float mouseY) {
        if (mode != Mode.AXIS_DRAG && mode != Mode.DRAG_MOVE && !io.getWantTextInput()) {
            if (ImGuiHelper.isGlfwBindingClicked(GLFW.GLFW_KEY_X, false)) {
                axisConstraint = axisConstraint == 0 ? -1 : 0;
            } else if (ImGuiHelper.isGlfwBindingClicked(GLFW.GLFW_KEY_Y, false)) {
                axisConstraint = axisConstraint == 1 ? -1 : 1;
            } else if (ImGuiHelper.isGlfwBindingClicked(GLFW.GLFW_KEY_Z, false)) {
                axisConstraint = axisConstraint == 2 ? -1 : 2;
            }
        }

        boolean cancel = ImGui.isMouseClicked(ImGuiMouseButton.Right) || ReplayUI.consumeCancel();
        boolean confirm;
        if (mode == Mode.AXIS_DRAG || mode == Mode.DRAG_MOVE) {
            confirm = !ImGui.isMouseDown(ImGuiMouseButton.Left);
        } else {
            confirm = ImGui.isMouseClicked(ImGuiMouseButton.Left) || ImGui.isKeyPressed(ImGuiKey.Enter) || ImGui.isKeyPressed(ImGuiKey.KeypadEnter);
        }

        if (cancel) {
            cancelModal();
            mode = Mode.NONE;
            return;
        }

        boolean snap = ReplayUI.isCtrlOrCmdDown();
        if (mode == Mode.ROTATE) {
            applyRotation(state, mouseX, mouseY, snap);
        } else {
            applyTranslation(state, mouseX - startMouseX, mouseY - startMouseY, snap);
        }

        if (confirm) {
            confirmModal(state);
        }
    }

    private static Vector3d currentDelta = new Vector3d();
    private static double currentAngleDegrees = 0;

    private static void applyTranslation(EditorState state, float dx, float dy, boolean snap) {
        Vector3d delta = new Vector3d();
        if (axisConstraint < 0) {
            Vector3f forward = cameraAxis(0, 0, -1);
            Vector3f right = cameraAxis(1, 0, 0);
            Vector3f up = cameraAxis(0, 1, 0);
            double depth = (pivot.x - cameraPos.x) * forward.x + (pivot.y - cameraPos.y) * forward.y + (pivot.z - cameraPos.z) * forward.z;
            depth = Math.max(0.1, depth);
            double unitsPerPixel = 2.0 * depth / (projection.m11() * ReplayUI.frameHeight);
            delta.set(right.x, right.y, right.z).mul(dx * unitsPerPixel);
            delta.add(new Vector3d(up.x, up.y, up.z).mul(-dy * unitsPerPixel));
            if (snap) {
                delta.set(Math.round(delta.x * 2) / 2.0, Math.round(delta.y * 2) / 2.0, Math.round(delta.z * 2) / 2.0);
            }
        } else {
            float[] from = new float[2];
            float[] to = new float[2];
            Vector3d end = new Vector3d(pivot);
            end.setComponent(axisConstraint, end.get(axisConstraint) + 1.0);
            if (project(pivot, from) && project(end, to)) {
                float sx = to[0] - from[0];
                float sy = to[1] - from[1];
                float lengthSq = sx*sx + sy*sy;
                if (lengthSq > 1e-4f) {
                    double amount = (dx*sx + dy*sy) / lengthSq;
                    if (snap) {
                        amount = Math.round(amount * 2) / 2.0;
                    }
                    delta.setComponent(axisConstraint, amount);
                }
            }
        }
        currentDelta = delta;

        writeLive(state, editing -> {
            if (editing.live() instanceof CameraKeyframe live && editing.original() instanceof CameraKeyframe original) {
                live.position.set(original.position).add(delta);
                live.yaw = original.yaw;
                live.pitch = original.pitch;
                live.roll = original.roll;
            } else {
                // Track entity: move the camera in the world, then store it relative to the entity again
                KeyframeChangeTrackEntity.Pose pose = poseOf(editing.original());
                if (pose != null) {
                    writePose(editing, new Vector3d(pose.eye()).add(delta), pose.yaw(), pose.pitch(), pose.roll());
                }
            }
        });
    }

    private static void applyRotation(EditorState state, float mouseX, float mouseY, boolean snap) {
        float[] centre = new float[2];
        if (!project(pivot, centre)) {
            return;
        }
        float angleNow = (float) Math.atan2(mouseY - centre[1], mouseX - centre[0]);
        if (Float.isNaN(lastRotateAngle)) {
            lastRotateAngle = (float) Math.atan2(startMouseY - centre[1], startMouseX - centre[0]);
        }
        rotateAccumulated += Mth.wrapDegrees(Math.toDegrees(angleNow - lastRotateAngle));
        lastRotateAngle = angleNow;

        double screenDegrees = rotateAccumulated;
        if (snap) {
            screenDegrees = Math.round(screenDegrees / 15.0) * 15.0;
        }

        Vector3f forward = cameraAxis(0, 0, -1);
        Vector3d axis;
        double sign;
        if (axisConstraint < 0) {
            axis = new Vector3d(forward.x, forward.y, forward.z).normalize();
            sign = 1;
        } else {
            axis = new Vector3d();
            axis.setComponent(axisConstraint, 1.0);
            sign = forward.get(axisConstraint) >= 0 ? 1 : -1;
        }
        double degrees = screenDegrees * sign;
        currentAngleDegrees = screenDegrees;
        double radians = Math.toRadians(degrees);
        Quaterniond rotation = new Quaterniond().fromAxisAngleRad(axis.x, axis.y, axis.z, radians);
        boolean aroundVertical = axisConstraint == 1;

        writeLive(state, editing -> {
            // Works on the camera in the world; for a track-entity keyframe the result is stored relative to its entity
            KeyframeChangeTrackEntity.Pose original = poseOf(editing.original());
            if (original == null) {
                return;
            }

            Vector3d relative = new Vector3d(original.eye()).sub(pivot);
            rotation.transform(relative);
            Vector3d eye = new Vector3d(pivot).add(relative);

            if (aroundVertical) {
                writePose(editing, eye, (float) (original.yaw() - degrees), original.pitch(), original.roll());
            } else {
                Quaterniond cameraRotation = new Quaterniond().rotationYXZ(-Math.toRadians(original.yaw()),
                    Math.toRadians(original.pitch()), -Math.toRadians(original.roll()));
                Quaterniond rotated = new Quaterniond(rotation).mul(cameraRotation);
                Vector3d euler = rotated.getEulerAnglesYXZ(new Vector3d());
                float yaw = (float) -Math.toDegrees(euler.y);
                float pitch = (float) Math.toDegrees(euler.x);
                float roll = (float) -Math.toDegrees(euler.z);
                writePose(editing, eye, original.yaw() + Mth.wrapDegrees(yaw - original.yaw()), pitch,
                    original.roll() + Mth.wrapDegrees(roll - original.roll()));
            }
        });
    }

    private static void writeLive(EditorState state, java.util.function.Consumer<Editing> update) {
        long stamp = state.acquireWrite();
        try {
            EditorScene scene = state.getCurrentScene(stamp);
            if (!editingStillValid(scene)) {
                editing.clear();
                editingState = null;
                mode = Mode.NONE;
                return;
            }
            for (Editing entry : editing) {
                update.accept(entry);
            }
            state.markDirty();
        } finally {
            state.release(stamp);
        }
    }

    private static boolean editingStillValid(EditorScene scene) {
        for (Editing entry : editing) {
            if (entry.trackIndex() >= scene.keyframeTracks.size()) {
                return false;
            }
            KeyframeTrack track = scene.keyframeTracks.get(entry.trackIndex());
            if (track.keyframeType != entry.type() || track.keyframesByTick.get(entry.tick()) != entry.live()) {
                return false;
            }
        }
        return true;
    }

    private static void confirmModal(EditorState state) {
        Mode finishedMode = mode;
        long stamp = state.acquireWrite();
        try {
            EditorScene scene = state.getCurrentScene(stamp);
            if (editingStillValid(scene)) {
                List<EditorSceneHistoryAction> undo = new ArrayList<>();
                List<EditorSceneHistoryAction> redo = new ArrayList<>();
                for (Editing entry : editing) {
                    undo.add(new EditorSceneHistoryAction.SetKeyframe(entry.type(), entry.trackIndex(), entry.tick(), entry.original().copy()));
                    redo.add(new EditorSceneHistoryAction.SetKeyframe(entry.type(), entry.trackIndex(), entry.tick(), entry.live().copy()));
                }
                String description = finishedMode == Mode.ROTATE
                    ? I18n.get("flashback.path_editor.rotated_n", editing.size())
                    : I18n.get("flashback.moved_n_keyframes", editing.size());
                scene.push(new EditorSceneHistoryEntry(undo, redo, description));
                state.markDirty();
            }
        } finally {
            state.release(stamp);
        }
        editing.clear();
        editingState = null;
        mode = Mode.NONE;
    }

    private static void cancelModal() {
        if (editingState != null && !editing.isEmpty()) {
            EditorState state = editingState;
            long stamp = state.acquireWrite();
            try {
                EditorScene scene = state.getCurrentScene(stamp);
                if (editingStillValid(scene)) {
                    for (Editing entry : editing) {
                        restoreOriginal(entry);
                    }
                    state.markDirty();
                }
            } finally {
                state.release(stamp);
            }
        }
        editing.clear();
        editingState = null;
        if (mode != Mode.BOX_SELECT) {
            mode = Mode.NONE;
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Drawing

    private static void drawPath(ImDrawList drawList) {
        float[] previous = new float[2];
        float[] current = new float[2];
        boolean previousVisible = false;
        for (Vector3d sample : pathSamples) {
            boolean visible = project(sample, current);
            if (visible && previousVisible) {
                drawList.addLine(previous[0], previous[1], current[0], current[1], COLOUR_PATH, 2.0f);
            }
            previous[0] = current[0];
            previous[1] = current[1];
            previousVisible = visible;
        }
    }

    private static void drawPoints(ImDrawList drawList, int hoveredPoint) {
        for (int i = 0; i < points.size(); i++) {
            if (!pointVisible[i]) continue;
            float x = pointScreen[i*2];
            float y = pointScreen[i*2+1];
            boolean selected = isSelected(points.get(i));
            float radius = selected ? 6.5f : 5.0f;
            drawList.addCircleFilled(x, y, radius + 1.5f, COLOUR_OUTLINE);
            drawList.addCircleFilled(x, y, radius, selected ? COLOUR_POINT_SELECTED : COLOUR_POINT);
            if (i == hoveredPoint) {
                drawList.addCircle(x, y, radius + 4f, COLOUR_HOVER, 0, 2.0f);
            }
        }
    }

    private static void drawGizmo(ImDrawList drawList, float[] centre, float[][] ends, int activeAxis) {
        for (int axis = 0; axis < 3; axis++) {
            float[] end = ends[axis];
            if (end == null) continue;
            float dx = end[0] - centre[0];
            float dy = end[1] - centre[1];
            float length = (float) Math.sqrt(dx*dx + dy*dy);
            if (length < 4f) continue;
            dx /= length;
            dy /= length;

            boolean active = axis == activeAxis;
            int colour = active ? COLOUR_HOVER : AXIS_COLOURS[axis];
            drawList.addLine(centre[0], centre[1], end[0], end[1], colour, active ? 4f : 3f);
            float px = -dy * 6f;
            float py = dx * 6f;
            drawList.addTriangleFilled(end[0] + dx*12f, end[1] + dy*12f, end[0] + px, end[1] + py, end[0] - px, end[1] - py, colour);
            drawList.addText(end[0] + dx*18f - 4f, end[1] + dy*18f - 7f, colour, AXIS_NAMES[axis]);
        }
        drawList.addCircleFilled(centre[0], centre[1], 4f, COLOUR_HOVER);
    }

    private static void drawConstraintLine(ImDrawList drawList) {
        if (axisConstraint < 0) return;
        Vector3d from = new Vector3d(pivot);
        Vector3d to = new Vector3d(pivot);
        from.setComponent(axisConstraint, from.get(axisConstraint) - 1000);
        to.setComponent(axisConstraint, to.get(axisConstraint) + 1000);
        // Draw in short pieces so the part behind the camera does not break the line
        float[] a = new float[2];
        float[] b = new float[2];
        boolean previousVisible = false;
        for (int i = 0; i <= 200; i++) {
            Vector3d p = new Vector3d(from).lerp(to, i / 200.0);
            boolean visible = project(p, b);
            if (visible && previousVisible) {
                drawList.addLine(a[0], a[1], b[0], b[1], AXIS_COLOURS[axisConstraint], 1.5f);
            }
            a[0] = b[0];
            a[1] = b[1];
            previousVisible = visible;
        }
    }

    private static void drawStatus(ImDrawList drawList) {
        String axis = axisConstraint < 0 ? I18n.get("flashback.path_editor.axis_free") : AXIS_NAMES[axisConstraint];
        String text;
        if (mode == Mode.ROTATE) {
            text = I18n.get("flashback.path_editor.status_rotate", editing.size(), axis, String.format("%.1f", currentAngleDegrees));
        } else {
            text = I18n.get("flashback.path_editor.status_move", editing.size(), axis,
                String.format("%.2f, %.2f, %.2f", currentDelta.x, currentDelta.y, currentDelta.z));
        }
        String hint = I18n.get(mode == Mode.AXIS_DRAG || mode == Mode.DRAG_MOVE ? "flashback.path_editor.hint_axis_drag" : "flashback.path_editor.hint_modal");

        float x = frameLeft + 10;
        float y = frameTop + 10;
        float width = Math.max(ImGui.calcTextSize(text).x, ImGui.calcTextSize(hint).x) + 16;
        float height = ImGui.getTextLineHeight() * 2 + 14;
        drawList.addRectFilled(x, y, x + width, y + height, 0xC0000000, 4f);
        drawList.addText(x + 8, y + 5, COLOUR_HOVER, text);
        drawList.addText(x + 8, y + 9 + ImGui.getTextLineHeight(), 0xFFB0B0B0, hint);
    }

    private static class PositionCapture implements KeyframeHandler {
        private Vector3d position;

        @Override
        public Minecraft getMinecraft() {
            // Needed by track-entity keyframes, which look up their entity in the client level
            return Minecraft.getInstance();
        }

        @Override
        public boolean supportsKeyframeChange(Class<? extends KeyframeChange> clazz) {
            return isCameraChange(clazz);
        }

        @Override
        public boolean alwaysApplyLastKeyframe() {
            return true;
        }

        @Override
        public void applyCameraPosition(Vector3d position, double yaw, double pitch, double roll) {
            this.position = new Vector3d(position);
        }
    }

}
