package com.moulberry.flashback.editor.ui.windows;

import com.moulberry.flashback.keyframe.impl.BuildKeyframe;
import com.moulberry.flashback.keyframe.impl.OverdubKeyframe;
import com.moulberry.flashback.keyframe.types.BuildKeyframeType;
import com.moulberry.flashback.keyframe.types.OverdubKeyframeType;
import com.moulberry.flashback.overdub.OverdubClips;
import com.moulberry.flashback.keyframe.types.TrackEntityKeyframeType;
import com.moulberry.flashback.editor.ui.PathEditor;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.FlashbackGson;
import com.moulberry.flashback.Utils;
import com.moulberry.flashback.editor.CopiedKeyframes;
import com.moulberry.flashback.editor.SavedTrack;
import com.moulberry.flashback.editor.SelectedKeyframes;
import com.moulberry.flashback.editor.keybinds.Keybinds;
import com.moulberry.flashback.editor.ui.KeyframeRelativeOffsets;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.KeyframeRegistry;
import com.moulberry.flashback.keyframe.handler.MinecraftKeyframeHandler;
import com.moulberry.flashback.keyframe.impl.CameraOrbitKeyframe;
import com.moulberry.flashback.keyframe.types.CameraKeyframeType;
import com.moulberry.flashback.keyframe.types.TimelapseKeyframeType;
import com.moulberry.flashback.keyframe.types.FOVKeyframeType;
import com.moulberry.flashback.keyframe.impl.FOVKeyframe;
import com.moulberry.flashback.record.ReplayMarker;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorSceneHistoryAction;
import com.moulberry.flashback.state.EditorSceneHistoryEntry;
import com.moulberry.flashback.keyframe.impl.TimelapseKeyframe;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.impl.CameraKeyframe;
import com.moulberry.flashback.keyframe.interpolation.InterpolationType;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.record.FlashbackMeta;
import com.moulberry.flashback.state.KeyframeTrack;
import com.moulberry.flashback.visuals.ReplayVisuals;
import imgui.moulberry90.ImDrawList;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.ImVec4;
import imgui.moulberry90.flag.ImGuiCol;
import imgui.moulberry90.flag.ImGuiComboFlags;
import imgui.moulberry90.flag.ImGuiHoveredFlags;
import imgui.moulberry90.flag.ImGuiInputTextFlags;
import imgui.moulberry90.flag.ImGuiMouseButton;
import imgui.moulberry90.flag.ImGuiMouseCursor;
import imgui.moulberry90.flag.ImGuiPopupFlags;
import imgui.moulberry90.flag.ImGuiStyleVar;
import imgui.moulberry90.flag.ImGuiWindowFlags;
import imgui.moulberry90.type.ImString;
import it.unimi.dsi.fastutil.ints.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.InputQuirks;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector2f;
import org.joml.Vector3d;
import org.lwjgl.glfw.GLFW;

import java.time.Instant;
import java.util.*;

public class TimelineWindow {

    private static EditorState editorState;
    private static long editorSceneStamp;
    private static boolean editorSceneStampIsWrite;
    private static EditorScene editorScene;
    private static double zoomMinBeforeDrag = 0.0f;
    private static double zoomMaxBeforeDrag = 1.0f;
    private static boolean grabbedZoomBar = false;
    private static boolean grabbedZoomBarResizeLeft = false;
    private static boolean grabbedZoomBarResizeRight = false;
    private static boolean grabbedExportBarResizeLeft = false;
    private static boolean grabbedExportBarResizeRight = false;
    private static boolean grabbedPlayback = false;
    private static boolean grabbedKeyframe = false;
    // Flashback 3.0: the edge of an overdub clip being dragged, which trims the take
    private record ClipEdge(int trackIndex, int tick, int ticks, boolean start) {}
    private static ClipEdge grabbedClipEdge = null;
    private static float grabbedKeyframeMouseX = 0;
    private static boolean enableKeyframeMovement = false;
    private static int grabbedKeyframeTick = 0;
    private static int grabbedKeyframeTrack = 0;
    private static int draggingMouseButton = ImGuiMouseButton.Left;
    private static int repositioningKeyframeTrack = 0;
    private static float dragStartMouseX = 0;
    private static float dragStartMouseY = 0;

    private static boolean trackDisabledButtonDrag = false;
    private static boolean trackDisabledButtonDragValue = false;

    @Nullable
    private static Vector2f dragSelectOrigin = null;

    private static KeyframeType.KeyframeCreatePopup<?> createKeyframeWithPopup = null;
    private static int createKeyframeWithPopupTick = 0;
    private static ImString sceneNameString = null;
    private static boolean copyRelativeToPosition = false;
    private static boolean copyRelativeToYaw = false;
    private static boolean copyRelativeToPitch = false;

    private static float mouseX;
    // Flashback 3.0: the "visible cameras" row above the time labels
    // (0 no drag, 1 left handle, 2 right handle, 3 drawing a new range, 4 moving the whole range)
    private static int visibleRangeDrag = 0;
    private static int visibleRangeAnchor = 0;
    private static float visibleRangeClickX = 0;
    private static boolean visibleRangeMoved = false;
    private static int visibleRangeRowHeight = 0;
    private static EditorState visibleRangeOwner = null;
    private static float mouseY;
    private static int timelineOffset;
    private static int minTicks;
    private static float availableTicks;
    private static float timelineWidth;
    private static float x;
    private static float y;
    private static float width;
    private static float height;

    private static int pendingStepBackwardsTicks = 0;
    private static int cursorTicks;

    private static long lastRenderNanos = 0;
    private static long renderDeltaNanos = 0;

    private static boolean hoveredControls;
    private static boolean hoveredSkipBackwards;
    private static boolean hoveredSlowDown;
    private static boolean hoveredPause;
    private static boolean hoveredFastForwards;
    private static boolean hoveredSkipForwards;

    private static boolean zoomBarHovered;
    private static int zoomBarHeight;
    private static float zoomBarMin;
    private static float zoomBarMax;
    private static boolean zoomBarExpanded;

    private static int minorSeparatorHeight = 10;
    private static int majorSeparatorHeight = minorSeparatorHeight * 2;
    private static int timestampHeight = 20;
    private static int middleY = timestampHeight + majorSeparatorHeight;
    private static int middleX = 240;
    private static int keyframeSize = 10;

    private static final List<SelectedKeyframes> selectedKeyframesList = new ArrayList<>();
    private static int editingKeyframeTrack = 0;
    // Flashback 3.0: the track the quick keyframe key (~) inserts into
    private static int selectedTrackIndex = -1;
    private static int editingKeyframeTick = 0;

    private static int createKeyframeAtTick = 0;
    private static int openCreateKeyframeAtTickTrack = -1;

    private static final float[] replayTickSpeeds = new float[]{1.0f, 2.0f, 4.0f, 10.0f, 20.0f, 40.0f, 100.0f, 200.0f, 400.0f};

    public static int getCursorTick() {
        return cursorTicks;
    }

    /**
     * Flashback 3.0: the timeline's keyframe selection, shared with the 3D path editor so that selecting a
     * point in the viewport selects the keyframe on the timeline and the other way round.
     */
    public static List<SelectedKeyframes> getSelectedKeyframesList() {
        return selectedKeyframesList;
    }

    public static void setSelectedTrackIndex(int trackIndex) {
        selectedTrackIndex = trackIndex;
    }

    public static void render() {
        ReplayServer replayServer = Flashback.getReplayServer();
        if (replayServer == null) {
            return;
        }

        if (filmIsInGap()) {
            // The empty room between two pieces: the picture is black, as it will be in the render
            float frameLeft = ImGui.getMainViewport().getPosX() + ReplayUI.frameX;
            float frameTop = ImGui.getMainViewport().getPosY() + ReplayUI.frameY;
            ImGui.getBackgroundDrawList().addRectFilled(frameLeft, frameTop, frameLeft + ReplayUI.frameWidth, frameTop + ReplayUI.frameHeight, 0xFF000000);
        }

        String timestamp = ticksToTimestamp(cursorTicks);

        boolean hoveredBody = mouseX > x && mouseX < x + width && mouseY > y - visibleRangeRowHeight && mouseY < y + height;

        ImGuiHelper.pushStyleVar(ImGuiStyleVar.WindowPadding, 0, 0);
        int flags = ImGuiWindowFlags.NoScrollWithMouse | ImGuiWindowFlags.NoScrollbar;
        if (hoveredBody) {
            flags |= ImGuiWindowFlags.NoMove;
        }
        String timelineTitle = I18n.get("flashback.timeline_window", timestamp, cursorTicks);
        boolean timelineVisible = ImGui.begin(timelineTitle + "###Timeline", flags);
        ImGuiHelper.popStyleVar();

        cursorTicks = replayServer.getReplayTick();

        if (timelineVisible) {
            FlashbackMeta metadata = replayServer.getMetadata();
            editorState = EditorStateManager.get(metadata.replayIdentifier);

            editorSceneStamp = editorState.acquireRead();
            editorSceneStampIsWrite = false;
            try {
                editorScene = editorState.getCurrentScene(editorSceneStamp);
                renderInner(replayServer, metadata);
            } finally {
                editorState.release(editorSceneStamp);
                editorSceneStamp = 0L;
                editorSceneStampIsWrite = false;
                editorScene = null;
            }
        } else if (pendingCutAction != CUT_NONE) {
            // Asked for from the menu at the top while the timeline is folded away
            pendingCutAction = CUT_NONE;
            ReplayUI.setInfoOverlayShort(I18n.get("flashback.cut.need_timeline"));
        }
        ImGui.end();
    }

    private static void renderInner(ReplayServer replayServer, FlashbackMeta metadata) {
        ImDrawList drawList = ImGui.getWindowDrawList();

        float maxX = ImGui.getWindowContentRegionMaxX();
        float maxY = ImGui.getWindowContentRegionMaxY();
        float minX = ImGui.getWindowContentRegionMinX();
        float minY = ImGui.getWindowContentRegionMinY();

        x = ImGui.getWindowPosX() + minX;
        y = ImGui.getWindowPosY() + minY;
        width = maxX - minX;
        height = maxY - minY;

        // Flashback 3.0: reserve a row at the top for the visible camera range, everything else moves down
        visibleRangeRowHeight = ReplayUI.scaleUi(22);
        y += visibleRangeRowHeight;
        height -= visibleRangeRowHeight;

        minorSeparatorHeight = ReplayUI.scaleUi(10);
        majorSeparatorHeight = minorSeparatorHeight * 2;
        timestampHeight = ReplayUI.scaleUi(20);
        middleY = timestampHeight + majorSeparatorHeight;
        middleX = ReplayUI.scaleUi(240);
        keyframeSize = ReplayUI.scaleUi(10);

        // One row more than the tracks and the button under them: the lane with the pieces of the recordings
        float totalTrackHeight = (editorScene.keyframeTracks.size() + 2) * (ImGui.getTextLineHeightWithSpacing() + ImGui.getStyle().getItemSpacingY());
        boolean showTrackScroll = totalTrackHeight > height - middleY;

        if (showTrackScroll) {
            width -= ImGui.getStyle().getScrollbarSize() - 1;
        }

        if (width < 1 || height < 1) {
            return;
        }

        selectedKeyframesList.removeIf(k -> !k.checkValid(editorScene));

        runPendingCutAction(replayServer);
        renderCutConfirm(replayServer);
        updatePieceDrag(replayServer);
        recordLooseChanges();

        if (editingKeyframeTrack >= 0 && editingKeyframeTick >= 0) {
            for (SelectedKeyframes selectedKeyframes : selectedKeyframesList) {
                if (selectedKeyframes.trackIndex() == editingKeyframeTrack) {
                    if (!selectedKeyframes.keyframeTicks().contains(editingKeyframeTick)) {
                        editingKeyframeTrack = -1;
                        editingKeyframeTick = -1;
                    }
                    break;
                }
            }
        }

        long currentTime = System.nanoTime();
        renderDeltaNanos = Math.max(0, Math.min(1_000_000_000, currentTime - lastRenderNanos));
        lastRenderNanos = currentTime;

        mouseX = ReplayUI.getIO().getMousePosX();
        mouseY = ReplayUI.getIO().getMousePosY();

        int currentReplayTick = replayServer.getReplayTick();
        int totalTicks = replayServer.getTotalReplayTicks();

        timelineWidth = width - middleX;
        // With the cut pieces hidden the timeline is as long as the film: what is cut out takes no room on it
        int displayTicks = updateHiddenRanges(replayServer, totalTicks);
        if (draggedPieceFrom >= 0 && frozenDisplayTicks > 0) {
            // A piece is moved with the mouse: the timeline keeps its scale, so the piece stays under the mouse
            displayTicks = frozenDisplayTicks;
        }
        shownDisplayTicks = displayTicks;
        float shownTicks = Math.round((editorState.zoomMax - editorState.zoomMin) * displayTicks);

        int targetMajorSize;
        if (currentReplayTick + (int)shownTicks > 20*60*60) {
            int numHours = (currentReplayTick + (int)shownTicks) / (20*60*60);
            targetMajorSize = (int) ImGuiHelper.calcTextWidth("9".repeat((int) Math.log10(numHours)+1) + ":99:99") + 20;
        } else {
            targetMajorSize = (int) ImGuiHelper.calcTextWidth("99:99") + 20;
        }

        float targetTicksPerMajor = 1f / (timelineWidth / shownTicks / targetMajorSize);
        int minorsPerMajor;
        int ticksPerMinor;
        boolean showSubSeconds;

        if (targetTicksPerMajor < 5) {
            minorsPerMajor = 5;
            ticksPerMinor = 1;
            showSubSeconds = true;
        } else if (targetTicksPerMajor < 8) {
            minorsPerMajor = 5;
            ticksPerMinor = 2;
            showSubSeconds = true;
        } else {
            minorsPerMajor = 4;
            ticksPerMinor = (int) Math.ceil(targetTicksPerMajor / 20 ) * 20 / minorsPerMajor;
            showSubSeconds = false;
        }

        int majorSnap = ticksPerMinor * minorsPerMajor;
        minTicks = (int) Math.round(editorState.zoomMin * displayTicks / majorSnap) * majorSnap;

        float minorSeparatorWidth = (timelineWidth / shownTicks) * ticksPerMinor;
        availableTicks = timelineWidth / minorSeparatorWidth * ticksPerMinor;

        double errorTicks = editorState.zoomMin*displayTicks - minTicks;
        int errorOffset = (int)(-errorTicks/ticksPerMinor*minorSeparatorWidth);
        timelineOffset = middleX + errorOffset;

        cursorTicks = currentReplayTick;
        if (grabbedPlayback) {
            cursorTicks = timelineXToReplayTick(mouseX - x);
        } else if (replayServer.jumpToTick >= 0) {
            cursorTicks = replayServer.jumpToTick;
        } else if (pendingStepBackwardsTicks > 0) {
            cursorTicks = Math.max(0, cursorTicks - pendingStepBackwardsTicks);
        }
        // In the empty room between two pieces the head is that much in front of the piece that follows
        int cursorGapBack = 0;
        if (grabbedPlayback) {
            int display = timelineXToDisplay(mouseX - x);
            int gap = gapIndexAt(display);
            if (gap >= 0) {
                cursorGapBack = tickToDisplay(gapTicks[gap]) - display;
            }
        } else if (pendingStepBackwardsTicks <= 0 && replayServer.getGapTick() >= 0) {
            cursorTicks = replayServer.getGapTick();
            cursorGapBack = replayServer.getGapRemaining();
        }

        if (grabbedPlayback && !editorScene.keyframeTracks.isEmpty()) {
            boolean isCtrlDown = ImGui.isKeyDown(GLFW.GLFW_KEY_LEFT_CONTROL) || ImGui.isKeyDown(GLFW.GLFW_KEY_RIGHT_CONTROL);
            boolean isShiftDown = ImGui.isKeyDown(GLFW.GLFW_KEY_LEFT_SHIFT) || ImGui.isKeyDown(GLFW.GLFW_KEY_RIGHT_SHIFT);

            if (isShiftDown) {
                int closestTick = findClosestKeyframeForSnap(cursorTicks);
                if (closestTick != -1) {
                    cursorTicks = closestTick;
                }
            }
            if (isCtrlDown) {
                editorState.applyKeyframes(new MinecraftKeyframeHandler(Minecraft.getInstance()), cursorTicks, editorSceneStamp);
            }
            if (!isCtrlDown && !isShiftDown) {
                ImGuiHelper.drawTooltip(I18n.get("flashback.hold_ctrl_to_apply_keyframes"));
                ImGuiHelper.drawTooltip(I18n.get("flashback.hold_shift_to_snap_to_keyframes"));
            }
        }

        int cursorX = replayTickToTimelineX(cursorTicks) - Math.round(cursorGapBack / availableTicks * timelineWidth);

        zoomBarHeight = 6;
        float zoomBarWidth = width - (middleX+1);
        zoomBarMin = (float)(x + middleX+1 + editorState.zoomMin * zoomBarWidth);
        zoomBarMax = (float)(x + middleX+1 + editorState.zoomMax * zoomBarWidth);

        zoomBarExpanded = false;
        if (mouseY >= y + height - zoomBarHeight*2 && mouseY <= y + height || grabbedZoomBar) {
            zoomBarHeight *= 2;
            zoomBarExpanded = true;
        }
        zoomBarHovered = mouseY >= y + height - zoomBarHeight && mouseY <= y + height &&
            mouseX >= zoomBarMin && mouseX <= zoomBarMax;

        // Middle divider (x)
        drawList.addLine(x + middleX, y + timestampHeight, x + middleX, y + height, -1);

        // Middle divider (y)
        drawList.addLine(x, y + middleY, x + width - 2, y + middleY, -1);

        ImGui.dummy(0, visibleRangeRowHeight + middleY - 1);

        int timelineContentsFlags = ImGuiWindowFlags.NoScrollWithMouse;
        if (showTrackScroll) {
            timelineContentsFlags |= ImGuiWindowFlags.AlwaysVerticalScrollbar;
        } else {
            timelineContentsFlags |= ImGuiWindowFlags.NoScrollbar;
        }
        ImGui.beginChild("##TimelineContents", 0, 0, false, timelineContentsFlags);

        ImDrawList childDrawList = ImGui.getWindowDrawList();

        // The first row is for cutting: the buttons, and the recordings as pieces that can be clicked
        float pieceLaneY = y + middleY - ImGui.getScrollY();
        float pieceLaneHeight = ImGui.getTextLineHeightWithSpacing() + ImGui.getStyle().getItemSpacingY();
        float contentY = pieceLaneY + pieceLaneHeight;
        renderPieceButtons(replayServer, pieceLaneY);
        renderKeyframeElements(x, contentY, cursorTicks, middleX);

        childDrawList.pushClipRect(x + middleX + 1, y + middleY, x + width, y + height);
        renderPieces(replayServer, childDrawList, pieceLaneY, pieceLaneHeight);
        renderKeyframes(x, contentY, mouseX, minTicks, availableTicks, totalTicks);
        childDrawList.popClipRect();

        ImGui.endChild();

        drawList.pushClipRect(x + middleX, y, x + width, y + height);

        renderExportBar(drawList);
        renderSeparators(minorsPerMajor, x, middleX, minorSeparatorWidth, errorOffset, width, drawList, y, timestampHeight, middleY, minTicks, ticksPerMinor, showSubSeconds, majorSeparatorHeight, minorSeparatorHeight);
        renderCuts(replayServer, drawList);
        renderSegments(replayServer, drawList);

        // render markers
        ReplayMarker hoveredMarker = null;
        int hoveredMarkerTick = currentReplayTick;
        {
            for (int tick = firstShownTick(); tick <= lastShownTick(); tick++) {
                Map.Entry<Integer, ReplayMarker> markerEntry = metadata.replayMarkers.ceilingEntry(tick);
                if (markerEntry == null || markerEntry.getKey() > lastShownTick()) {
                    break;
                }

                int markerTick = markerEntry.getKey();
                ReplayMarker marker = markerEntry.getValue();

                float markerX = x + replayTickToTimelineX(markerTick);
                int colour = marker.colour();
                colour = ((colour >> 16) & 0xFF) | (colour & 0xFF00) | ((colour << 16) & 0xFF0000) | 0xFF000000; // change endianness
                drawList.addCircleFilled(markerX, y+middleY, ReplayUI.scaleUi(5), colour);

                if (hoveredMarker == null && Math.abs(markerX - mouseX) <= 5 && Math.abs(y+middleY - mouseY) <= 5) {
                    if (!ImGui.isAnyMouseDown() && marker.description() != null) {
                        ImGuiHelper.drawTooltip(marker.description());
                    }

                    hoveredMarker = marker;
                    hoveredMarkerTick = markerTick;
                }

                tick = markerTick + 1;
            }
        }

        renderPlaybackHead(cursorX, x, middleX, width, cursorTicks, currentReplayTick, drawList, y, middleY, timestampHeight, height, zoomBarHeight);

        if (dragSelectOrigin != null) {
            drawList.pushClipRect(x + middleX, y + middleY, x + width, y + height);
            drawList.addRectFilled(Math.min(mouseX, dragSelectOrigin.x),
                    Math.min(mouseY, dragSelectOrigin.y), Math.max(mouseX, dragSelectOrigin.x),
                    Math.max(mouseY, dragSelectOrigin.y), 0x80DD6000);
            drawList.addRect(Math.min(mouseX, dragSelectOrigin.x),
                    Math.min(mouseY, dragSelectOrigin.y), Math.max(mouseX, dragSelectOrigin.x),
                    Math.max(mouseY, dragSelectOrigin.y), 0xFFDD6000);
            drawList.popClipRect();
        }

        drawList.popClipRect();

        renderVisibleRangeRow(drawList, totalTicks);

        // Timeline end line
        if (editorState.zoomMax >= 1.0) {
            drawList.addLine(x + width - 2, y + timestampHeight, x + width - 2, y + height - zoomBarHeight, -1);
        }

        // Zoom Bar
        if (zoomBarExpanded) {
            drawList.addRectFilled(x + middleX +1, y + height - zoomBarHeight, x + width, y + height, 0xFF404040, zoomBarHeight);
        }
        if (zoomBarHovered || grabbedZoomBar) {
            drawList.addRectFilled(zoomBarMin + zoomBarHeight/2f, y + height - zoomBarHeight, zoomBarMax - zoomBarHeight/2f, y + height, -1, zoomBarHeight);

            // Left/right resize
            drawList.addCircleFilled(zoomBarMin + zoomBarHeight/2f, y + height - zoomBarHeight/2f, zoomBarHeight/2f, 0xffaaaa00);
            drawList.addCircleFilled(zoomBarMax - zoomBarHeight/2f, y + height - zoomBarHeight/2f, zoomBarHeight/2f, 0xffaaaa00);
        } else {
            drawList.addRectFilled(zoomBarMin, y + height - zoomBarHeight, zoomBarMax, y + height, -1, zoomBarHeight);
        }

        // Pause/play button
        int controlSize = ReplayUI.scaleUi(24);
        int controlsY = (int) y + middleY/2 - controlSize/2;

        float manualTickRate = replayServer.getDesiredTickRate(true);

        // Skip backwards
        int skipBackwardsX = (int) x + middleX/6 - controlSize/2;
        drawList.addTriangleFilled(skipBackwardsX + controlSize/3f, controlsY + controlSize/2f,
            skipBackwardsX + controlSize, controlsY,
            skipBackwardsX + controlSize, controlsY + controlSize, -1);
        drawList.addRectFilled(skipBackwardsX, controlsY,
            skipBackwardsX + controlSize/3f, controlsY+controlSize, -1);

        // Slow down
        int slowDownX = (int) x + middleX*2/6 - controlSize/2;
        int slowDownColor = manualTickRate < 20 ? 0xFF8080FF : -1;
        drawList.addTriangleFilled(slowDownX, controlsY + controlSize/2f,
            slowDownX + controlSize/2f, controlsY,
            slowDownX + controlSize/2f, controlsY+controlSize, slowDownColor);
        drawList.addTriangleFilled(slowDownX + controlSize/2f, controlsY + controlSize/2f,
            slowDownX + controlSize, controlsY,
            slowDownX + controlSize, controlsY + controlSize, slowDownColor);

        int pauseX = (int) x + middleX/2 - controlSize/2;
        if (replayServer.replayPaused) {
            // Play button
            drawList.addTriangleFilled(pauseX + controlSize/12f, controlsY,
                pauseX + controlSize, controlsY + controlSize/2f,
                pauseX + controlSize/12f, controlsY + controlSize,
                -1);
        } else {
            // Pause button
            drawList.addRectFilled(pauseX, controlsY,
                pauseX + controlSize/3f, controlsY + controlSize, -1);
            drawList.addRectFilled(pauseX + controlSize*2f/3f, controlsY,
                pauseX + controlSize, controlsY + controlSize, -1);
        }

        // Fast-forward
        int fastForwardsX = (int) x + middleX*4/6 - controlSize/2;
        int fastForwardsColor = manualTickRate > 20 ? 0xFF80FF80 : -1;
        drawList.addTriangleFilled(fastForwardsX, controlsY,
            fastForwardsX + controlSize/2f, controlsY + controlSize/2f,
            fastForwardsX, controlsY+controlSize, fastForwardsColor);
        drawList.addTriangleFilled(fastForwardsX + controlSize/2f, controlsY,
            fastForwardsX + controlSize, controlsY + controlSize/2f,
            fastForwardsX + controlSize/2f, controlsY + controlSize, fastForwardsColor);

        // Skip forward
        int skipForwardsX = (int) x + middleX*5/6 - controlSize/2;
        drawList.addTriangleFilled(skipForwardsX, controlsY,
            skipForwardsX + controlSize*2f/3f, controlsY + controlSize/2f,
            skipForwardsX, controlsY + controlSize, -1);
        drawList.addRectFilled(skipForwardsX + controlSize*2f/3f, controlsY,
            skipForwardsX + controlSize, controlsY+controlSize, -1);

        hoveredControls = mouseY > controlsY && mouseY < controlsY + controlSize;
        hoveredSkipBackwards = hoveredControls && mouseX >= skipBackwardsX && mouseX <= skipBackwardsX+controlSize;
        hoveredSlowDown = hoveredControls && mouseX >= slowDownX && mouseX <= slowDownX+controlSize;
        hoveredPause = hoveredControls && mouseX >= pauseX && mouseX <= pauseX+controlSize;
        hoveredFastForwards = hoveredControls && mouseX >= fastForwardsX && mouseX <= fastForwardsX+controlSize;
        hoveredSkipForwards = hoveredControls && mouseX >= skipForwardsX && mouseX <= skipForwardsX+controlSize;

        float currentTickRate = replayServer.getDesiredTickRate(true);

        if (!grabbedPlayback) {
            if (hoveredSkipBackwards) {
                ImGuiHelper.drawTooltip(I18n.get("flashback.skip_backwards"));
            } else if (hoveredSlowDown) {
                ImGuiHelper.drawTooltip(I18n.get("flashback.slow_down_with_current_speed", currentTickRate/20f));
            } else if (hoveredPause) {
                if (replayServer.replayPaused) {
                    ImGuiHelper.drawTooltip(I18n.get("flashback.start_replay"));
                } else {
                    ImGuiHelper.drawTooltip(I18n.get("flashback.pause_replay"));
                }
            } else if (hoveredFastForwards) {
                ImGuiHelper.drawTooltip(I18n.get("flashback.fast_forwards_with_current_speed", currentTickRate/20f));
            } else if (hoveredSkipForwards) {
                ImGuiHelper.drawTooltip(I18n.get("flashback.skip_forwards"));
            }
        }

        if (ImGuiHelper.beginPopup("##KeyframePopup")) {
            renderKeyframeOptionsPopup(totalTicks);
            ImGui.endPopup();
        } else {
            editingKeyframeTrack = -1;
            editingKeyframeTick = -1;
        }

        boolean shouldProcessInput = !ImGui.isPopupOpen("", ImGuiPopupFlags.AnyPopup) && !ReplayUI.getIO().getWantTextInput();
        if (shouldProcessInput) {
            int scroll = (int) Math.signum(ReplayUI.getIO().getMouseWheel());
            if (scroll != 0 && mouseX > x + middleX && mouseX < x + width && mouseY > y && mouseY < y + height) {
                // Flashback 3.0: Ctrl with the wheel always zooms in on where the mouse is, Shift with the wheel moves along
                boolean ctrlWheel = ReplayUI.isCtrlOrCmdDown() && !ReplayUI.getIO().getKeyShift() && !ReplayUI.getIO().getKeyAlt();
                boolean shiftWheel = ReplayUI.getIO().getKeyShift() && !ReplayUI.isCtrlOrCmdDown() && !ReplayUI.getIO().getKeyAlt();
                if (ctrlWheel || (!shiftWheel && Keybinds.TIMELINE_ZOOM_SCROLL.areAllModifiersDown())) {
                    double mousePercentage = (mouseX - (x + middleX)) / (width - middleX);

                    if (scroll > 0) {
                        double zoomDelta = editorState.zoomMax - editorState.zoomMin;
                        if (zoomDelta > 0.001) {
                            editorState.zoomMin += zoomDelta * 0.05 * mousePercentage;
                            editorState.zoomMax -= zoomDelta * 0.05 * (1 - mousePercentage);
                            editorState.markDirty();
                        }
                    } else if (scroll < 0) {
                        double zoomDelta = editorState.zoomMax - editorState.zoomMin;

                        editorState.zoomMin = Math.max(0, editorState.zoomMin - zoomDelta * 0.05/0.9 * mousePercentage);
                        editorState.zoomMax = Math.min(1, editorState.zoomMax + zoomDelta * 0.05/0.9 * (1 - mousePercentage));
                        editorState.markDirty();
                    }
                } else if (shiftWheel || Keybinds.TIMELINE_MOVE_SCROLL.areAllModifiersDown()) {
                    if (scroll > 0) {
                        if (editorState.zoomMax >= 0.99) {
                            editorState.zoomMin += 1.0 - editorState.zoomMax;
                            editorState.zoomMax = 1.0;
                        } else {
                            editorState.zoomMin += 0.01;
                            editorState.zoomMax += 0.01;
                        }
                    } else {
                        if (editorState.zoomMin <= 0.01) {
                            editorState.zoomMax -= editorState.zoomMin;
                            editorState.zoomMin = 0.0;
                        } else {
                            editorState.zoomMin -= 0.01;
                            editorState.zoomMax -= 0.01;
                        }
                    }
                }
            }

            handleKeyPresses(replayServer, cursorTicks, totalTicks);

            // Flashback 3.0: a click in a window lying over the timeline is not a click on the timeline
            boolean onTimeline = ImGui.isWindowHovered(ImGuiHoveredFlags.RootAndChildWindows | ImGuiHoveredFlags.AllowWhenBlockedByPopup | ImGuiHoveredFlags.AllowWhenBlockedByActiveItem);
            boolean leftClicked = onTimeline && ImGui.isMouseClicked(ImGuiMouseButton.Left);
            boolean rightClicked = onTimeline && ImGui.isMouseClicked(ImGuiMouseButton.Right);
            if (leftClicked && hoveredMarker != null) {
                replayServer.goToReplayTick(hoveredMarkerTick);
                if (hoveredMarker.position() != null) {
                    ReplayMarker.MarkerPosition position = hoveredMarker.position();
                    String dimension = Minecraft.getInstance().level.dimension().toString();
                    if (dimension.equals(position.dimension())) {
                        LocalPlayer player = Minecraft.getInstance().player;

                        Vec3 target = new Vec3(position.position());
                        Vec3 playerEyes = player.getEyePosition();
                        Vec3 delta = playerEyes.subtract(target);
                        double distance = delta.length();
                        if (distance > 3) {
                            Vec3 repositioned = delta.normalize().scale(3).add(target).subtract(0, player.getEyeHeight(), 0);
                            player.snapTo(repositioned);
                        }
                        player.lookAt(EntityAnchorArgument.Anchor.EYES, target);
                        player.setDeltaMovement(Vec3.ZERO);
                    }
                }
            } else if (mouseX < x + width - 2 && mouseY >= y && mouseY < y + height && (leftClicked || rightClicked)) {
                // Flashback 3.0: only clicks on the timeline itself, a click in the 3D view must not clear the selection
                handleClick(replayServer, totalTicks, contentY);
                if (leftClicked) {
                    draggingMouseButton = ImGuiMouseButton.Left;
                } else {
                    draggingMouseButton = ImGuiMouseButton.Right;
                }
                dragStartMouseX = mouseX;
                dragStartMouseY = mouseY;
            } else if (visibleRangeDrag == 0 && ImGui.isMouseDragging(draggingMouseButton)) {
                if (repositioningKeyframeTrack >= 0 && repositioningKeyframeTrack < editorScene.keyframeTracks.size()) {
                    float lineHeight = ImGui.getTextLineHeightWithSpacing() + ImGui.getStyle().getItemSpacingY();

                    float mouseDeltaY = mouseY - dragStartMouseY;
                    if (mouseDeltaY > lineHeight/2) {
                        if (repositioningKeyframeTrack < editorScene.keyframeTracks.size()-1) {
                            selectedKeyframesList.clear();
                            editingKeyframeTrack = -1;
                            editingKeyframeTick = -1;

                            dragStartMouseY += lineHeight;

                            upgradeToSceneWrite();

                            if (repositioningKeyframeTrack < editorScene.keyframeTracks.size()-1) {
                                var track = editorScene.keyframeTracks.remove(repositioningKeyframeTrack);
                                editorScene.keyframeTracks.get(repositioningKeyframeTrack).animatedOffsetInUi += lineHeight;
                                repositioningKeyframeTrack += 1;
                                editorScene.keyframeTracks.add(repositioningKeyframeTrack, track);
                            }
                        }
                    } else if (mouseDeltaY < -lineHeight/2) {
                        if (repositioningKeyframeTrack > 0) {
                            selectedKeyframesList.clear();
                            editingKeyframeTrack = -1;
                            editingKeyframeTick = -1;

                            dragStartMouseY -= lineHeight;

                            upgradeToSceneWrite();

                            if (repositioningKeyframeTrack > 0) {
                                var track = editorScene.keyframeTracks.remove(repositioningKeyframeTrack);
                                repositioningKeyframeTrack -= 1;
                                editorScene.keyframeTracks.get(repositioningKeyframeTrack).animatedOffsetInUi -= lineHeight;
                                editorScene.keyframeTracks.add(repositioningKeyframeTrack, track);
                            }
                        }
                    }
                }
                if (grabbedExportBarResizeLeft) {
                    ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);

                    int target = timelineXToReplayTick(mouseX - x);

                    if (ImGui.isKeyDown(GLFW.GLFW_KEY_LEFT_SHIFT) || ImGui.isKeyDown(GLFW.GLFW_KEY_RIGHT_SHIFT)) {
                        int closestTick = findClosestKeyframeForSnap(target);
                        if (closestTick != -1) {
                            target = closestTick;
                        }
                    }

                    upgradeToSceneWrite();
                    editorScene.setExportTicks(target, -1, totalTicks);
                    editorState.markDirty();
                }
                if (grabbedExportBarResizeRight) {
                    ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);

                    int target = timelineXToReplayTick(mouseX - x);

                    if (ImGui.isKeyDown(GLFW.GLFW_KEY_LEFT_SHIFT) || ImGui.isKeyDown(GLFW.GLFW_KEY_RIGHT_SHIFT)) {
                        int closestTick = findClosestKeyframeForSnap(target);
                        if (closestTick != -1) {
                            target = closestTick;
                        }
                    }

                    upgradeToSceneWrite();
                    editorScene.setExportTicks(-1, target, totalTicks);
                    editorState.markDirty();
                }
                if (zoomBarWidth > 1f && grabbedZoomBar) {
                    float dx = mouseX - dragStartMouseX;
                    float factor = dx / zoomBarWidth;

                    if (grabbedZoomBarResizeLeft) {
                        ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
                        editorState.zoomMin = Math.max(0, Math.min(editorState.zoomMax - 0.01f, zoomMinBeforeDrag + factor));
                    } else if (grabbedZoomBarResizeRight) {
                        ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
                        editorState.zoomMax = Math.max(editorState.zoomMin + 0.01f, Math.min(1, zoomMaxBeforeDrag + factor));
                    } else {
                        ImGui.setMouseCursor(ImGuiMouseCursor.Hand);

                        double zoomSize = zoomMaxBeforeDrag - zoomMinBeforeDrag;
                        if (factor < 0) {
                            editorState.zoomMin = Math.max(0, zoomMinBeforeDrag + factor);
                            editorState.zoomMax = editorState.zoomMin + zoomSize;
                        } else if (factor > 0) {
                            editorState.zoomMax = Math.min(1, zoomMaxBeforeDrag + factor);
                            editorState.zoomMin = editorState.zoomMax - zoomSize;
                        }
                    }
                    editorState.markDirty();
                }
                if (grabbedPlayback) {
                    int desiredTick = timelineXToReplayTick(mouseX - x);

                    if (ImGui.isKeyDown(GLFW.GLFW_KEY_LEFT_SHIFT) || ImGui.isKeyDown(GLFW.GLFW_KEY_RIGHT_SHIFT)) {
                        int closestTick = findClosestKeyframeForSnap(desiredTick);
                        if (closestTick != -1) {
                            desiredTick = closestTick;
                        }
                    }

                    if (desiredTick > currentReplayTick) {
                        seekToMouse(replayServer, desiredTick, desiredTick != timelineXToReplayTick(mouseX - x));
                    }

                    replayServer.replayPaused = true;
                }
            } else if (zoomBarWidth > 1f && mouseY > y + middleY && mouseY < y + height && mouseX > x + middleX && mouseX < x + width && ImGui.isMouseDown(ImGuiMouseButton.Middle)) {
                grabbedZoomBar = true;
                draggingMouseButton = ImGuiMouseButton.Middle;
                zoomMinBeforeDrag = editorState.zoomMin;
                zoomMaxBeforeDrag = editorState.zoomMax;
                dragStartMouseX = mouseX;
                dragStartMouseY = mouseY;
            } else if (!ImGui.isAnyMouseDown()) {
                releaseGrabbed(replayServer, totalTicks, contentY);
            }
        } else {
            releaseGrabbed(replayServer, totalTicks, contentY);
        }
    }

    private static void upgradeToSceneWrite() {
        if (!editorSceneStampIsWrite) {
            editorState.release(editorSceneStamp);
            editorSceneStamp = editorState.acquireWrite();
            editorSceneStampIsWrite = true;
        }
    }

    private static int findClosestKeyframeForSnap(int tick) {
        int closestTick = -1;
        for (KeyframeTrack track : editorScene.keyframeTracks) {
            Integer floor = track.keyframesByTick.floorKey(tick);
            Integer ceil = track.keyframesByTick.ceilingKey(tick);

            float floorX = floor == null ? Float.NaN : x + replayTickToTimelineX(floor);
            float ceilX = ceil == null ? Float.NaN : x + replayTickToTimelineX(ceil);

            Integer closest = Utils.chooseClosest(mouseX, floorX, floor, ceilX, ceil, keyframeSize);
            if (closest != null) {
                if (closestTick == -1) {
                    closestTick = closest;
                } else if (Math.abs(closest - tick) < Math.abs(closestTick - tick)) {
                    closestTick = closest;
                }
            }
        }
        return closestTick;
    }

    private static void handleKeyPresses(ReplayServer replayServer, int cursorTicks, int totalTicks) {
        boolean pressedIn = Keybinds.MARK_IN.isPressed(false);
        boolean pressedOut = Keybinds.MARK_OUT.isPressed(false);
        boolean pressedClearIn = Keybinds.CLEAR_IN.isPressed(false);
        boolean pressedClearOut = Keybinds.CLEAR_OUT.isPressed(false);

        boolean pressedCopy = Keybinds.COPY.isPressed(false);
        boolean pressedPaste = Keybinds.PASTE.isPressed(false);

        boolean pressedDelete = ImGui.isKeyPressed(GLFW.GLFW_KEY_DELETE, false) || ImGui.isKeyPressed(GLFW.GLFW_KEY_BACKSPACE, false);

        // Flashback 3.0: Space plays/pauses unless the camera is being flown (left mouse held), then it flies up
        boolean pressedSpace = ImGuiHelper.isGlfwBindingClicked(GLFW.GLFW_KEY_SPACE, false) && !ReplayUI.getIO().getWantTextInput()
            && !ReplayUI.isMovingCamera() && !ReplayUI.getIO().getKeyCtrl() && !ReplayUI.getIO().getKeyShift() && !ReplayUI.getIO().getKeyAlt();
        if (Keybinds.PAUSE.isPressed(false) || pressedSpace) {
            togglePaused(replayServer);
        }
        if (ImGui.isKeyPressed(GLFW.GLFW_KEY_LEFT, false)) {
            pendingStepBackwardsTicks += ReplayUI.isCtrlOrCmdDown() ? 5 : 1;
        } else if (pendingStepBackwardsTicks > 0 && !ImGui.isKeyDown(GLFW.GLFW_KEY_LEFT)) {
            replayServer.goToReplayTick(outOfHiddenCut(replayServer, Math.max(0, replayServer.getReplayTick() - pendingStepBackwardsTicks), false));
            replayServer.forceApplyKeyframes.set(true);
            pendingStepBackwardsTicks = 0;
        }
        if (ImGui.isKeyPressed(GLFW.GLFW_KEY_RIGHT, false)) {
            replayServer.goToReplayTick(outOfHiddenCut(replayServer, Math.min(totalTicks, cursorTicks + (ReplayUI.isCtrlOrCmdDown() ? 5 : 1)), true));
            replayServer.forceApplyKeyframes.set(true);
        }
        if (ImGui.isKeyPressed(GLFW.GLFW_KEY_UP, false)) {
            int nextKeyframeTick;
            if (editorScene.exportStartTicks >= 0 && editorScene.exportStartTicks > cursorTicks) {
                nextKeyframeTick = editorScene.exportStartTicks;
            } else if (editorScene.exportEndTicks >= 0 && editorScene.exportEndTicks > cursorTicks) {
                nextKeyframeTick = editorScene.exportEndTicks;
            } else {
                nextKeyframeTick = totalTicks;
            }

            FlashbackMeta meta = replayServer.getMetadata();
            Integer nextMarker = meta.replayMarkers.ceilingKey(cursorTicks + 1);
            if (nextMarker != null && nextMarker < nextKeyframeTick) {
                nextKeyframeTick = nextMarker;
            }

            for (KeyframeTrack track : editorScene.keyframeTracks) {
                Integer ceilingKey = track.keyframesByTick.ceilingKey(cursorTicks+1);
                if (ceilingKey != null && ceilingKey < nextKeyframeTick) {
                    nextKeyframeTick = ceilingKey;
                }
            }
            replayServer.goToReplayTick(nextKeyframeTick);
            replayServer.forceApplyKeyframes.set(true);
        }
        if (ImGui.isKeyPressed(GLFW.GLFW_KEY_DOWN, false)) {
            int previousKeyframeTick;
            if (editorScene.exportEndTicks >= 0 && editorScene.exportEndTicks < cursorTicks) {
                previousKeyframeTick = editorScene.exportEndTicks;
            } else if (editorScene.exportStartTicks >= 0 && editorScene.exportStartTicks < cursorTicks) {
                previousKeyframeTick = editorScene.exportStartTicks;
            } else {
                previousKeyframeTick = 0;
            }

            FlashbackMeta meta = replayServer.getMetadata();
            Integer lastMarker = meta.replayMarkers.floorKey(cursorTicks - 1);
            if (lastMarker != null && lastMarker > previousKeyframeTick) {
                previousKeyframeTick = lastMarker;
            }

            for (KeyframeTrack track : editorScene.keyframeTracks) {
                Integer floorKey = track.keyframesByTick.floorKey(cursorTicks-1);
                if (floorKey != null && floorKey > previousKeyframeTick) {
                    previousKeyframeTick = floorKey;
                }
            }
            replayServer.goToReplayTick(previousKeyframeTick);
            replayServer.forceApplyKeyframes.set(true);
        }
        if (Keybinds.UNDO.isPressed(false)) {
            upgradeToSceneWrite();
            editorScene.undo(ReplayUI::setInfoOverlayShort);
            editorState.markDirty();
        }
        // Ctrl+Shift+Z is redo too, as in most programs
        boolean pressedRedoWithShift = ReplayUI.getIO().getKeyCtrl() && ReplayUI.getIO().getKeyShift() && !ReplayUI.getIO().getKeyAlt()
            && ImGuiHelper.isGlfwBindingClicked(GLFW.GLFW_KEY_Z, false);
        if (Keybinds.REDO.isPressed(false) || pressedRedoWithShift) {
            upgradeToSceneWrite();
            editorScene.redo(ReplayUI::setInfoOverlayShort);
            editorState.markDirty();
        }

        if (pressedIn || pressedOut || pressedClearIn || pressedClearOut) {
            int start = -1;
            int end = -1;
            if (pressedIn) {
                ReplayUI.setInfoOverlayShort("Marked 'In' render point at " + cursorTicks);
                start = cursorTicks;
            }
            if (pressedOut) {
                ReplayUI.setInfoOverlayShort("Marked 'Out' render point at " + cursorTicks);
                end = cursorTicks;
            }
            if (pressedClearIn) {
                ReplayUI.setInfoOverlayShort("Cleared 'In' render point");
                start = 0;
            }
            if (pressedClearOut) {
                ReplayUI.setInfoOverlayShort("Cleared 'Out' render point");
                end = totalTicks;
            }
            upgradeToSceneWrite();
            editorScene.setExportTicks(start, end, totalTicks);
            editorState.markDirty();
        }

        if (pressedDelete && !selectedKeyframesList.isEmpty()) {
            removeAllSelectedKeyframes();
        } else if (ImGui.isKeyPressed(GLFW.GLFW_KEY_DELETE, false) && selectedPieceTick >= 0 && !ReplayUI.getIO().getWantTextInput() && !targetPieceIsCut()) {
            // The piece of a recording that was clicked. Only Delete itself, and it asks first
            removeOrRestorePiece();
        }

        if (pressedCopy && !selectedKeyframesList.isEmpty()) {
            performCopy(totalTicks, false, false, false);
        }

        if (pressedPaste) {
            try {
                String clipboard = Minecraft.getInstance().keyboardHandler.getClipboard().trim();
                if (clipboard.startsWith("{") && clipboard.endsWith("}")) {
                    CopiedKeyframes copiedKeyframes = FlashbackGson.COMPRESSED.fromJson(clipboard, CopiedKeyframes.class);

                    KeyframeRelativeOffsets offsets = new KeyframeRelativeOffsets();
                    LocalPlayer p = Minecraft.getInstance().player;
                    if (p != null) {
                        if (copiedKeyframes.relativePosition != null) {
                            offsets.oldOrigin = copiedKeyframes.relativePosition;
                            offsets.newOrigin = new Vector3d(p.getX(), p.getY(), p.getZ());
                        }
                        if (copiedKeyframes.relativeYaw != null) {
                            offsets.oldYaw = copiedKeyframes.relativeYaw;
                            offsets.newYaw = p.getViewYRot(1.0f);
                        }
                        if (copiedKeyframes.relativePitch != null) {
                            offsets.oldPitch = copiedKeyframes.relativePitch;
                            offsets.newPitch = p.getViewXRot(1.0f);
                        }
                    }

                    upgradeToSceneWrite();

                    int count = 0;
                    for (SavedTrack savedTrack : copiedKeyframes.savedTracks) {
                        count += savedTrack.applyToScene(editorScene, cursorTicks, totalTicks, offsets);
                    }

                    if (count > 0) {
                        ReplayUI.setInfoOverlay(I18n.get("flashback.pasted_n_keyframes_from_clipboard", count));
                        editorState.markDirty();
                    }
                }
            } catch (Exception ignored) {}
        }

        if (Keybinds.ZOOM_IN.isPressed(true)) {
            double zoomDelta = editorState.zoomMax - editorState.zoomMin;
            if (zoomDelta > 0.001) {
                editorState.zoomMin += zoomDelta * 0.025;
                editorState.zoomMax -= zoomDelta * 0.025;
                editorState.markDirty();
            }
        }

        if (Keybinds.ZOOM_OUT.isPressed(true)) {
            double zoomDelta = editorState.zoomMax - editorState.zoomMin;
            if (zoomDelta > 0.001 && zoomDelta < 1.0) {
                editorState.zoomMin = Math.max(0, editorState.zoomMin - zoomDelta * 0.025);
                editorState.zoomMax = Math.min(1, editorState.zoomMax + zoomDelta * 0.025);
                editorState.markDirty();
            }
        }

        float rollCw = Keybinds.ROLL_CW.isPressed(true) ? (Keybinds.ROLL_CW.isPressed(false) ? 1.0f : 3.0f) : 0.0f;
        float rollCcw = Keybinds.ROLL_CCW.isPressed(true) ? (Keybinds.ROLL_CCW.isPressed(false) ? 1.0f : 3.0f) : 0.0f;

        if (rollCw != rollCcw) {
            ReplayVisuals visuals = editorState.replayVisuals;
            visuals.overrideRoll = true;

            visuals.overrideRollAmount += rollCw - rollCcw;
            if (visuals.overrideRollAmount < -180.0f) visuals.overrideRollAmount += 360.0f;
            if (visuals.overrideRollAmount > 180.0f) visuals.overrideRollAmount -= 360.0f;

            editorState.markDirty();
        }

        if (Keybinds.QUICK_KEYFRAME.isPressed(false)) {
            insertQuickKeyframe();
        }

        if (Keybinds.ADD_CAMERA.isPressed(false)) {
            ReplayUI.setInfoOverlayShort("Added camera keyframe at tick " + cursorTicks);

            upgradeToSceneWrite();

            int trackIndex = findOrCreateCameraTrack();

            editorScene.setKeyframe(trackIndex, cursorTicks, CameraKeyframeType.INSTANCE.createDirect());
            editorState.markDirty();

            lastKeyframeTrackCameraWasAddedTo = editorScene.keyframeTracks.get(trackIndex);
        }
    }

    private static KeyframeTrack lastKeyframeTrackCameraWasAddedTo = null;

    private static int findOrCreateCameraTrack() {
        if (lastKeyframeTrackCameraWasAddedTo != null) {
            int lastCameraAddedIndex = editorScene.keyframeTracks.indexOf(lastKeyframeTrackCameraWasAddedTo);
            if (lastCameraAddedIndex >= 0) {
                return lastCameraAddedIndex;
            }
        }

        int disabledIndex = -1;

        for (int i = 0; i < editorScene.keyframeTracks.size(); i++) {
            KeyframeTrack track = editorScene.keyframeTracks.get(i);
            if (track.keyframeType == CameraKeyframeType.INSTANCE) {
                if (track.enabled) {
                    return i;
                } else {
                    disabledIndex = i;
                }
            }
        }

        if (disabledIndex >= 0) {
            return disabledIndex;
        }

        int index = editorScene.keyframeTracks.size();

        editorScene.push(new EditorSceneHistoryEntry(
            List.of(new EditorSceneHistoryAction.RemoveTrack(CameraKeyframeType.INSTANCE, index)),
            List.of(new EditorSceneHistoryAction.AddTrack(CameraKeyframeType.INSTANCE, index)),
            I18n.get("flashback.create_named_track", CameraKeyframeType.INSTANCE.name())));
        editorState.markDirty();

        return index;
    }

    private static void performCopy(int totalTicks, boolean relativePosition, boolean relativeYaw, boolean relativePitch) {
        List<SavedTrack> tracks = new ArrayList<>();

        int minTick = totalTicks;
        int keyframeCount = 0;

        for (SelectedKeyframes selectedKeyframes : selectedKeyframesList) {
            for (int keyframeTick : selectedKeyframes.keyframeTicks()) {
                minTick = Math.min(minTick, keyframeTick);
                keyframeCount += 1;
            }
        }

        for (SelectedKeyframes selectedKeyframes : selectedKeyframesList) {
            KeyframeTrack keyframeTrack = editorScene.keyframeTracks.get(selectedKeyframes.trackIndex());

            TreeMap<Integer, Keyframe> keyframes = new TreeMap<>();
            for (int tick : selectedKeyframes.keyframeTicks()) {
                Keyframe keyframe = keyframeTrack.keyframesByTick.get(tick);
                keyframes.put(tick - minTick, keyframe);
            }

            tracks.add(new SavedTrack(selectedKeyframes.type(), selectedKeyframes.trackIndex(), !keyframeTrack.enabled, keyframes));
        }

        LocalPlayer p = Minecraft.getInstance().player;
        CopiedKeyframes copiedKeyframes = new CopiedKeyframes();
        if (p != null) {
            copiedKeyframes.relativePosition = relativePosition ? new Vector3d(p.getX(), p.getY(), p.getZ()) : null;
            copiedKeyframes.relativeYaw = relativeYaw ? p.getViewYRot(1.0f) : null;
            copiedKeyframes.relativePitch = relativePitch ? p.getViewXRot(1.0f) : null;
        }
        copiedKeyframes.savedTracks = tracks;

        String serialized = FlashbackGson.COMPRESSED.toJson(copiedKeyframes);
        Minecraft.getInstance().keyboardHandler.setClipboard(serialized);

        ReplayUI.setInfoOverlay(I18n.get("flashback.copied_n_keyframes_to_clipboard", keyframeCount));
    }

    private static void removeAllSelectedKeyframes() {
        upgradeToSceneWrite();

        List<EditorSceneHistoryAction> undo = new ArrayList<>();
        List<EditorSceneHistoryAction> redo = new ArrayList<>();

        for (SelectedKeyframes selectedKeyframes : selectedKeyframesList) {
            KeyframeTrack track = editorScene.keyframeTracks.get(selectedKeyframes.trackIndex());
            for (int tick : selectedKeyframes.keyframeTicks()) {
                Keyframe keyframe = track.keyframesByTick.get(tick);

                undo.add(new EditorSceneHistoryAction.SetKeyframe(track.keyframeType, selectedKeyframes.trackIndex(), tick, keyframe.copy()));
                redo.add(new EditorSceneHistoryAction.RemoveKeyframe(track.keyframeType, selectedKeyframes.trackIndex(), tick));
            }
        }

        selectedKeyframesList.clear();
        editingKeyframeTrack = -1;
        editingKeyframeTick = -1;
        editorScene.push(new EditorSceneHistoryEntry(undo, redo, I18n.get("flashback.deleted_n_keyframes", undo.size())));
        editorState.markDirty();
    }

    private static void handleClick(ReplayServer replayServer, int totalTicks, float contentY) {
        releaseGrabbed(replayServer, totalTicks, contentY);
        List<SelectedKeyframes> oldSelectedKeyframesList = new ArrayList<>(selectedKeyframesList);
        selectedKeyframesList.clear();

        boolean leftClicked = ImGui.isMouseClicked(ImGuiMouseButton.Left);
        boolean rightClicked = ImGui.isMouseClicked(ImGuiMouseButton.Right);

        if (hoveredControls) {
            // Skip backwards
            if (hoveredSkipBackwards) {
                FlashbackMeta meta = replayServer.getMetadata();
                Integer lastMarker = meta.replayMarkers.floorKey(cursorTicks - 1);

                if (lastMarker != null) {
                    replayServer.goToReplayTick(lastMarker);
                } else {
                    replayServer.goToReplayTick(0);
                }
                return;
            }

            // Slow down
            if (hoveredSlowDown) {
                float highest = replayTickSpeeds[0];
                float currentTickRate = replayServer.getDesiredTickRate(true);

                for (float replayTickSpeed : replayTickSpeeds) {
                    if (replayTickSpeed >= currentTickRate) {
                        break;
                    }
                    highest = replayTickSpeed;
                }

                replayServer.setDesiredTickRate(highest, true);
                return;
            }

            // Pause button
            if (hoveredPause) {
                togglePaused(replayServer);
                return;
            }

            // Fast-forward
            if (hoveredFastForwards) {
                float lowest = replayTickSpeeds[replayTickSpeeds.length - 1];
                float currentTickRate = replayServer.getDesiredTickRate(true);

                for (int i = replayTickSpeeds.length - 1; i >= 0; i--) {
                    float replayTickSpeed = replayTickSpeeds[i];
                    if (replayTickSpeed <= currentTickRate) {
                        break;
                    }
                    lowest = replayTickSpeed;
                }

                replayServer.setDesiredTickRate(lowest, true);
                return;
            }

            // Skip forward
            if (hoveredSkipForwards) {
                FlashbackMeta meta = replayServer.getMetadata();
                Integer nextMarker = meta.replayMarkers.ceilingKey(cursorTicks + 1);

                if (nextMarker != null) {
                    replayServer.goToReplayTick(nextMarker);
                } else {
                    replayServer.goToReplayTick(replayServer.getTotalReplayTicks());
                }
                return;
            }
        }

        // Timeline
        if (mouseY > y && mouseY < y + middleY && mouseX > x + middleX && mouseX < x + width) {
            if (editorScene.exportStartTicks >= 0 && editorScene.exportEndTicks >= 0 && mouseY > y + timestampHeight) {
                int exportStartX = replayTickToTimelineX(editorScene.exportStartTicks);
                int exportEndX = replayTickToTimelineX(editorScene.exportEndTicks);

                Utils.ClosestElement closestElement = Utils.findClosest(mouseX, exportStartX, exportEndX, 5);

                switch (closestElement) {
                    case LEFT -> grabbedExportBarResizeLeft = leftClicked;
                    case RIGHT -> grabbedExportBarResizeRight = leftClicked;
                    case NONE -> {
                        replayServer.replayPaused = true;
                        grabbedPlayback = leftClicked;
                    }
                }
            } else {
                replayServer.replayPaused = true;
                grabbedPlayback = leftClicked;
            }
            return;
        }

        if (zoomBarHovered) {
            if (mouseX <= zoomBarMin + zoomBarHeight) {
                grabbedZoomBarResizeLeft = leftClicked;
            } else if (mouseX >= zoomBarMax - zoomBarHeight) {
                grabbedZoomBarResizeRight = leftClicked;
            }
            grabbedZoomBar = leftClicked;
            zoomMinBeforeDrag = editorState.zoomMin;
            zoomMaxBeforeDrag = editorState.zoomMax;
            return;
        } else if (zoomBarExpanded && mouseX >= x + middleX && mouseX <= x + width) {
            double zoomSize = editorState.zoomMax - editorState.zoomMin;
            float targetZoom = (mouseX - (x + middleX))/(x + width - (x + middleX));
            editorState.zoomMin = targetZoom - zoomSize/2f;
            editorState.zoomMax = targetZoom + zoomSize/2f;
            if (editorState.zoomMax > 1.0f) {
                editorState.zoomMax = 1.0f;
                editorState.zoomMin = editorState.zoomMax - zoomSize;
            } else if (editorState.zoomMin < 0.0f) {
                editorState.zoomMin = 0.0f;
                editorState.zoomMax = editorState.zoomMin + zoomSize;
            }
            editorState.markDirty();

            grabbedZoomBar = leftClicked;
            zoomMinBeforeDrag = editorState.zoomMin;
            zoomMaxBeforeDrag = editorState.zoomMax;
            return;
        }

        // Tracks
        if (mouseY > y + middleY && mouseY < y + height && mouseX > x + middleX && mouseX < x + width) {
            float lineHeight = ImGui.getTextLineHeightWithSpacing() + ImGui.getStyle().getItemSpacingY();

            int pieceBefore = selectedPieceTick;
            selectedPieceTick = -1;
            if (mouseY < contentY) {
                // The lane with the pieces of the recordings: a click picks the piece the buttons are about
                int display = timelineXToDisplay(mouseX - x);
                int tick = Math.max(0, Math.min(totalTicks, displayToTick(display)));
                int seam = hiddenPieceAt(replayServer, mouseX);
                if (seam >= 0) {
                    tick = seam;
                } else if (gapIndexAt(display) >= 0) {
                    // The empty room between two pieces
                    return;
                }
                com.moulberry.flashback.project.ProjectTrim.Piece piece = com.moulberry.flashback.project.ProjectTrim.pieceAt(replayServer, tick);
                if (piece != null) {
                    boolean same = pieceBefore >= piece.from() && pieceBefore < piece.to();
                    if (!same || rightClicked) {
                        selectedPieceTick = Math.max(piece.from(), Math.min(piece.to() - 1, tick));
                    }
                    if (rightClicked) {
                        openPiecePopup = true;
                    } else if (leftClicked && !piece.cut() && seam < 0) {
                        // Held and pulled sideways, the piece moves along the timeline
                        draggedPieceFrom = piece.from();
                        draggedPieceMouseX = mouseX;
                        draggedPieceMoved = false;
                        draggedPieceBefore = replayServer.getRecordingCuts();
                        draggedTicksPerPixel = availableTicks / Math.max(1f, timelineWidth);
                        frozenDisplayTicks = shownDisplayTicks;
                    }
                }
                return;
            }

            int trackIndex = (int) Math.max(0, Math.floor((mouseY - (contentY + 2))/lineHeight));

            if (trackIndex >= 0 && trackIndex < editorScene.keyframeTracks.size()) {
                KeyframeTrack keyframeTrack = editorScene.keyframeTracks.get(trackIndex);

                ClipEdge clipEdge = leftClicked && !ReplayUI.isCtrlOrCmdDown() ? clipEdgeAt(trackIndex, keyframeTrack) : null;
                if (clipEdge != null) {
                    grabbedClipEdge = clipEdge;
                    selectOnly(keyframeTrack.keyframeType, trackIndex, clipEdge.tick());
                    return;
                }

                int tick = timelineXToReplayTick(mouseX - x);

                Map.Entry<Integer, Keyframe> closest = null;

                Map.Entry<Integer, Keyframe> floor = keyframeTrack.keyframesByTick.floorEntry(tick);
                float floorCustomWidth = floor == null ? -1 : floor.getValue().getCustomWidthInTicks();

                if (floor != null && floorCustomWidth > 0) {
                    int tickMax = floor.getKey() + (int) Math.ceil(floorCustomWidth);
                    if (tick <= tickMax) {
                        closest = floor;
                    }
                } else {
                    Map.Entry<Integer, Keyframe> ceil = keyframeTrack.keyframesByTick.ceilingEntry(tick);

                    float floorX = floor == null ? Float.NaN : x + replayTickToTimelineX(floor.getKey());
                    float ceilX = ceil == null ? Float.NaN : x + replayTickToTimelineX(ceil.getKey());

                    closest = Utils.chooseClosest(mouseX, floorX, floor, ceilX, ceil, keyframeSize);
                }

                if (closest != null) {
                    boolean reuseOld = false;
                    for (SelectedKeyframes selectedKeyframes : oldSelectedKeyframesList) {
                        if (selectedKeyframes.trackIndex() == trackIndex) {
                            reuseOld = selectedKeyframes.keyframeTicks().contains((int) closest.getKey());
                            break;
                        }
                    }

                    boolean deselectedClicked = false;

                    if (ReplayUI.isCtrlOrCmdDown()) {
                        selectedKeyframesList.addAll(oldSelectedKeyframesList);

                        boolean handled = false;
                        for (SelectedKeyframes selectedKeyframes : selectedKeyframesList) {
                            if (selectedKeyframes.type() == keyframeTrack.keyframeType && selectedKeyframes.trackIndex() == trackIndex) {
                                if (selectedKeyframes.keyframeTicks().remove((int) closest.getKey())) {
                                    // If we ctrl-click a keyframe that is already selected, deselect it
                                    deselectedClicked = true;
                                } else {
                                    // Otherwise, if it isn't selected, select it
                                    selectedKeyframes.keyframeTicks().add((int) closest.getKey());
                                }
                                handled = true;
                                break;
                            }
                        }
                        if (!handled) {
                            IntSet intSet = new IntOpenHashSet();
                            intSet.add((int) closest.getKey());
                            selectedKeyframesList.add(new SelectedKeyframes(keyframeTrack.keyframeType, trackIndex, intSet));
                        }
                    } else if (reuseOld) {
                        selectedKeyframesList.addAll(oldSelectedKeyframesList);
                    } else {
                        IntSet intSet = new IntOpenHashSet();
                        intSet.add((int) closest.getKey());
                        selectedKeyframesList.add(new SelectedKeyframes(keyframeTrack.keyframeType, trackIndex, intSet));
                    }

                    selectedKeyframesList.removeIf(k -> !k.checkValid(editorScene));
                    selectedTrackIndex = trackIndex;

                    if (!deselectedClicked) {
                        if (leftClicked) {
                            if (ImGui.isMouseDoubleClicked(ImGuiMouseButton.Left)) {
                                MinecraftKeyframeHandler minecraftKeyframeHandler = new MinecraftKeyframeHandler(Minecraft.getInstance());
                                if (closest.getValue().keyframeType().supportsHandler(minecraftKeyframeHandler)) {
                                    var change = closest.getValue().createChange();
                                    if (change != null) {
                                        change.apply(minecraftKeyframeHandler);
                                    }
                                }
                            } else {
                                grabbedKeyframe = true;
                                grabbedKeyframeMouseX = mouseX;
                                grabbedKeyframeTick = closest.getKey();
                                grabbedKeyframeTrack = trackIndex;
                                enableKeyframeMovement = false;
                            }
                        } else if (rightClicked) {
                            ImGui.openPopup("##KeyframePopup");
                            editingKeyframeTrack = trackIndex;
                            editingKeyframeTick = closest.getKey();
                            grabbedKeyframeTrack = trackIndex;
                        }
                    }

                    return;
                } else if (rightClicked && keyframeTrack.keyframeType.canBeCreatedNormally()) {
                    createKeyframeAtTick = tick;
                    openCreateKeyframeAtTickTrack = trackIndex;
                }
            }

            dragSelectOrigin = new Vector2f(mouseX, mouseY);
        }
    }

    private static void togglePaused(ReplayServer replayServer) {
        if (replayServer.getReplayTick() >= replayServer.getTotalReplayTicks()) {
            replayServer.jumpToTick = 0;
        }
        replayServer.replayPaused = !replayServer.replayPaused;
        if (!replayServer.replayPaused) {
            Screen screen = Minecraft.getInstance().gui.screen();
            if (screen != null && screen.isPauseScreen()) {
                Minecraft.getInstance().gui.setScreen(null);
            }
        }
    }

    private static void renderExportBar(ImDrawList drawList) {
        if (editorScene.exportStartTicks >= 0 && editorScene.exportEndTicks >= 0) {
            int exportStartX = replayTickToTimelineX(editorScene.exportStartTicks);
            int exportEndX = replayTickToTimelineX(editorScene.exportEndTicks);
            drawList.addRectFilled(x +exportStartX, y + timestampHeight, x +exportEndX, y + middleY, 0x60FFAA00);
            drawList.addLine(x +exportStartX, y + timestampHeight, x +exportStartX, y + middleY, 0xFFFFAA00, 4);
            drawList.addLine(x +exportEndX, y + timestampHeight, x +exportEndX, y + middleY, 0xFFFFAA00, 4);

            if (mouseY > y + timestampHeight && mouseY < y + middleY) {
                if ((mouseX >= exportStartX-5 && mouseX <= exportStartX+5) || (mouseX >= exportEndX-5 && mouseX <= exportEndX+5)) {
                    ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
                }
            }
        }
    }

    private static void applyEditToSelected(Keyframe editingKeyframe, java.util.function.Consumer<Keyframe> updateFunction) {
        upgradeToSceneWrite();

        List<EditorSceneHistoryAction> undo = new ArrayList<>();
        List<EditorSceneHistoryAction> redo = new ArrayList<>();

        int modified = 0;

        for (SelectedKeyframes selectedKeyframes : selectedKeyframesList) {
            KeyframeTrack track = editorScene.keyframeTracks.get(selectedKeyframes.trackIndex());
            for (int tick : selectedKeyframes.keyframeTicks()) {
                Keyframe keyframe = track.keyframesByTick.get(tick);
                if (keyframe.getClass() == editingKeyframe.getClass()) {
                    modified += 1;

                    undo.add(new EditorSceneHistoryAction.SetKeyframe(track.keyframeType, selectedKeyframes.trackIndex(), tick, keyframe.copy()));
                    updateFunction.accept(keyframe);
                    redo.add(new EditorSceneHistoryAction.SetKeyframe(track.keyframeType, selectedKeyframes.trackIndex(), tick, keyframe.copy()));
                }
            }
        }

        if (modified > 0) {
            editorScene.push(new EditorSceneHistoryEntry(undo, redo, I18n.get("flashback.modified_n_keyframes", modified)));
            editorState.markDirty();
        }
    }

    /**
     * Flashback 3.0: quick inline editor for the keyframe(s) selected on the timeline. Drawn by the Render window,
     * so a single left click on a keyframe is enough to change its value (e.g. FOV), no popup needed.
     */
    public static void renderQuickEditor() {
        ReplayServer replayServer = Flashback.getReplayServer();
        if (replayServer == null) {
            return;
        }

        editorState = EditorStateManager.get(replayServer.getMetadata().replayIdentifier);
        editorSceneStamp = editorState.acquireRead();
        editorSceneStampIsWrite = false;
        try {
            editorScene = editorState.getCurrentScene(editorSceneStamp);
            renderQuickEditorInner();
        } finally {
            editorState.release(editorSceneStamp);
            editorSceneStamp = 0L;
            editorSceneStampIsWrite = false;
            editorScene = null;
        }
    }

    private static void renderQuickEditorInner() {
        selectedKeyframesList.removeIf(k -> !k.checkValid(editorScene));

        if (selectedTrackIndex >= 0 && selectedTrackIndex < editorScene.keyframeTracks.size()) {
            KeyframeTrack selectedTrack = editorScene.keyframeTracks.get(selectedTrackIndex);
            String name = selectedTrack.customName != null ? selectedTrack.customName : selectedTrack.keyframeType.name();
            ImGui.textDisabled(I18n.get("flashback.dual_camera.selected_track", name));
        } else {
            ImGui.textDisabled(I18n.get("flashback.dual_camera.no_selected_track"));
        }

        if (selectedKeyframesList.isEmpty()) {
            ImGui.textDisabled(I18n.get("flashback.dual_camera.click_keyframe"));
            return;
        }

        SelectedKeyframes first = selectedKeyframesList.getFirst();
        int tick = first.keyframeTicks().iterator().nextInt();
        KeyframeTrack track = editorScene.keyframeTracks.get(first.trackIndex());
        Keyframe keyframe = track.keyframesByTick.get(tick);
        if (keyframe == null) {
            return;
        }

        int count = 0;
        for (SelectedKeyframes selectedKeyframes : selectedKeyframesList) {
            count += selectedKeyframes.keyframeTicks().size();
        }

        String icon = keyframe.keyframeType().icon();
        String title = (icon != null ? icon + " " : "") + keyframe.keyframeType().name();
        if (count > 1) {
            ImGui.textUnformatted(I18n.get("flashback.dual_camera.editing_n", title, count));
        } else {
            ImGui.textUnformatted(I18n.get("flashback.dual_camera.editing_at", title, tick));
        }

        ImGui.pushID("QuickEdit");
        if (keyframe instanceof OverdubKeyframe clip) clip.editTick = tick;
        keyframe.renderEditKeyframe(updateFunction -> applyEditToSelected(keyframe, updateFunction));
        ImGui.popID();
    }

    /**
     * Flashback 3.0: the quick keyframe key (~). Inserts a keyframe on the selected track at the timeline cursor.
     * Camera tracks take the free camera's position, FOV tracks take the current FOV, other tracks use their
     * normal creation (popup if they need input). With no track selected it adds a camera keyframe.
     */
    private static void insertQuickKeyframe() {
        if (selectedTrackIndex < 0 || selectedTrackIndex >= editorScene.keyframeTracks.size()) {
            upgradeToSceneWrite();
            int trackIndex = findOrCreateCameraTrack();
            editorScene.setKeyframe(trackIndex, cursorTicks, CameraKeyframeType.INSTANCE.createDirect());
            editorState.markDirty();
            lastKeyframeTrackCameraWasAddedTo = editorScene.keyframeTracks.get(trackIndex);
            selectedTrackIndex = trackIndex;
            ReplayUI.setInfoOverlayShort(I18n.get("flashback.dual_camera.added_keyframe", CameraKeyframeType.INSTANCE.name(), cursorTicks));
            return;
        }

        KeyframeTrack keyframeTrack = editorScene.keyframeTracks.get(selectedTrackIndex);
        KeyframeType<?> keyframeType = keyframeTrack.keyframeType;
        if (!keyframeType.canBeCreatedNormally()) {
            ReplayUI.setInfoOverlayShort(I18n.get("flashback.dual_camera.cant_quick_add", keyframeType.name()));
            return;
        }

        if (keyframeType == FOVKeyframeType.INSTANCE) {
            float fov = Minecraft.getInstance().options.fov().get();
            if (editorState.replayVisuals.overrideFov) {
                fov = editorState.replayVisuals.overrideFovAmount;
            }
            upgradeToSceneWrite();
            editorScene.setKeyframe(selectedTrackIndex, cursorTicks, new FOVKeyframe(fov));
            editorState.markDirty();
        } else if (keyframeType == com.moulberry.flashback.keyframe.types.TrackEntityKeyframeType.INSTANCE) {
            // Flashback 3.0: capture the current free camera shot, stored relative to the tracked entity
            Keyframe trackEntityKeyframe = com.moulberry.flashback.keyframe.types.TrackEntityKeyframeType.createFromCamera(keyframeTrack, cursorTicks);
            if (trackEntityKeyframe == null) {
                ReplayUI.setInfoOverlay(I18n.get("flashback.track_entity.no_entity"));
                return;
            }
            upgradeToSceneWrite();
            editorScene.setKeyframe(selectedTrackIndex, cursorTicks, trackEntityKeyframe);
            editorState.markDirty();
        } else if (keyframeType == com.moulberry.flashback.keyframe.types.SpectateKeyframeType.INSTANCE) {
            // Flashback 3.0: spectate whoever the camera is pointing at (or keep spectating the same entity)
            Keyframe spectateKeyframe = com.moulberry.flashback.keyframe.types.SpectateKeyframeType.createFromCamera(keyframeTrack, cursorTicks);
            if (spectateKeyframe == null) {
                ReplayUI.setInfoOverlay(I18n.get("flashback.spectate_keyframe.no_entity"));
                return;
            }
            upgradeToSceneWrite();
            editorScene.setKeyframe(selectedTrackIndex, cursorTicks, spectateKeyframe);
            editorState.markDirty();
        } else {
            createNewKeyframe(selectedTrackIndex, cursorTicks, keyframeType, keyframeTrack);
        }

        // Select the new keyframe so it can be tweaked straight away in the quick editor
        if (keyframeTrack.keyframesByTick.containsKey(cursorTicks)) {
            selectedKeyframesList.clear();
            IntSet intSet = new IntOpenHashSet();
            intSet.add(cursorTicks);
            selectedKeyframesList.add(new SelectedKeyframes(keyframeType, selectedTrackIndex, intSet));
        }

        ReplayUI.setInfoOverlayShort(I18n.get("flashback.dual_camera.added_keyframe", keyframeType.name(), cursorTicks));
    }

    private static void renderKeyframeOptionsPopup(int totalTicks) {
        if (editingKeyframeTrack < 0 || editingKeyframeTick < 0) {
            return;
        }

        KeyframeTrack keyframeTrack = editorScene.keyframeTracks.get(editingKeyframeTrack);
        Keyframe editingKeyframe = keyframeTrack.keyframesByTick.get(editingKeyframeTick);

        if (editingKeyframe == null || selectedKeyframesList.isEmpty() || ReplayUI.consumeCancel()) {
            editingKeyframeTrack = -1;
            ImGui.closeCurrentPopup();
            return;
        }

        if (editingKeyframe instanceof OverdubKeyframe clip) clip.editTick = editingKeyframeTick;
        editingKeyframe.renderEditKeyframe(updateFunction -> applyEditToSelected(editingKeyframe, updateFunction));

        if (editingKeyframe.keyframeType().allowChangingInterpolationType()) {
            int[] type = new int[]{editingKeyframe.interpolationType().ordinal()};
            ImGui.setNextItemWidth(160);
            if (ImGuiHelper.combo(I18n.get("flashback.type"), type, InterpolationType.getNames())) {
                upgradeToSceneWrite();

                InterpolationType interpolationType = InterpolationType.INTERPOLATION_TYPES[type[0]];

                List<EditorSceneHistoryAction> undo = new ArrayList<>();
                List<EditorSceneHistoryAction> redo = new ArrayList<>();

                for (SelectedKeyframes selectedKeyframes : selectedKeyframesList) {
                    KeyframeTrack track = editorScene.keyframeTracks.get(selectedKeyframes.trackIndex());
                    for (int tick : selectedKeyframes.keyframeTicks()) {
                        Keyframe keyframe = track.keyframesByTick.get(tick);

                        if (keyframe.interpolationType() != interpolationType) {
                            Keyframe changed = keyframe.copy();
                            changed.interpolationType(interpolationType);

                            undo.add(new EditorSceneHistoryAction.SetKeyframe(track.keyframeType, selectedKeyframes.trackIndex(), tick, keyframe.copy()));
                            redo.add(new EditorSceneHistoryAction.SetKeyframe(track.keyframeType, selectedKeyframes.trackIndex(), tick, changed));
                        }
                    }
                }

                editorScene.push(new EditorSceneHistoryEntry(undo, redo, I18n.get("flashback.changed_interpolation_type_to", interpolationType.text())));
                editorState.markDirty();
            }
        }
        if (editingKeyframe.keyframeType().allowChangingTimelineTick()) {
            int[] intWrapper = new int[]{editingKeyframeTick};
            ImGui.setNextItemWidth(160);
            ImGuiHelper.inputInt(I18n.get("flashback.tick"), intWrapper);
            int newEditingKeyframeTick = intWrapper[0];

            if (ImGui.isItemDeactivatedAfterEdit() && newEditingKeyframeTick != editingKeyframeTick) {
                upgradeToSceneWrite();

                for (SelectedKeyframes selectedKeyframes : selectedKeyframesList) {
                    KeyframeTrack track = editorScene.keyframeTracks.get(selectedKeyframes.trackIndex());

                    Keyframe possibleKeyframe = track.keyframesByTick.get(editingKeyframeTick);
                    if (possibleKeyframe == editingKeyframe) {
                        List<EditorSceneHistoryAction> undo = List.of(
                            new EditorSceneHistoryAction.RemoveKeyframe(track.keyframeType, selectedKeyframes.trackIndex(), newEditingKeyframeTick),
                            new EditorSceneHistoryAction.SetKeyframe(track.keyframeType, selectedKeyframes.trackIndex(), editingKeyframeTick, editingKeyframe.copy())
                        );
                        List<EditorSceneHistoryAction> redo = List.of(
                            new EditorSceneHistoryAction.RemoveKeyframe(track.keyframeType, selectedKeyframes.trackIndex(), editingKeyframeTick),
                            new EditorSceneHistoryAction.SetKeyframe(track.keyframeType, selectedKeyframes.trackIndex(), newEditingKeyframeTick, editingKeyframe.copy())
                        );

                        editorScene.push(new EditorSceneHistoryEntry(undo, redo, I18n.get("flashback.moved_n_keyframes", 1)));
                        editorState.markDirty();
                        selectedKeyframes.keyframeTicks().remove(editingKeyframeTick);
                        selectedKeyframes.keyframeTicks().add(newEditingKeyframeTick);
                        editingKeyframeTick = newEditingKeyframeTick;
                        return;
                    }
                }
            }
        }

        boolean multiple = selectedKeyframesList.size() >= 2 || selectedKeyframesList.getFirst().keyframeTicks().size() >= 2;

        if (ImGui.button((multiple ? I18n.get("flashback.remove_all") : I18n.get("flashback.remove")) + "##RemoveButton")) {
            ImGui.closeCurrentPopup();
            removeAllSelectedKeyframes();
        }

        if (!multiple && editingKeyframe instanceof CameraKeyframe cameraKeyframe) {
            ImGui.sameLine();
            if (ImGui.button(I18n.get("flashback.apply"))) {
                var change = cameraKeyframe.createChange();
                if (change != null) {
                    change.apply(new MinecraftKeyframeHandler(Minecraft.getInstance()));
                }
            }
        }

        if (editingKeyframe instanceof CameraKeyframe || editingKeyframe instanceof CameraOrbitKeyframe) {
            if (ImGui.button(I18n.get("flashback.copy_relative") + "##CopyRelative")) {
                ImGui.openPopup("##CopyOptions");
            }
            if (ImGuiHelper.beginPopup("##CopyOptions")) {
                if (ImGui.checkbox(I18n.get("flashback.copy_relative_to_position") + "##CopyRelativeToPos", copyRelativeToPosition)) {
                    copyRelativeToPosition = !copyRelativeToPosition;
                }
                if (ImGui.checkbox(I18n.get("flashback.copy_relative_to_yaw") + "##CopyRelativeToYaw", copyRelativeToYaw)) {
                    copyRelativeToYaw = !copyRelativeToYaw;
                }
                if (ImGui.checkbox(I18n.get("flashback.copy_relative_to_pitch") + "##CopyRelativeToPitch", copyRelativeToPitch)) {
                    copyRelativeToPitch = !copyRelativeToPitch;
                }
                if (ImGui.button(I18n.get("flashback.do_copy_relative") + "##DoCopyRelative")) {
                    performCopy(totalTicks, copyRelativeToPosition, copyRelativeToYaw, copyRelativeToPitch);
                    ImGui.closeCurrentPopup();
                }

                ImGui.endPopup();
            }
        }
    }

    /** The edge of an overdub clip under the mouse. A clip too short for both edges is only moved from its start. */
    private static ClipEdge clipEdgeAt(int trackIndex, KeyframeTrack track) {
        float tolerance = ReplayUI.scaleUi(5);
        if (track.keyframeType == BuildKeyframeType.INSTANCE) {
            var build = track.keyframesByTick.floorEntry(timelineXToReplayTick(mouseX - x + tolerance));
            if (build == null || !(build.getValue() instanceof BuildKeyframe clip)) return null;
            int length = clip.lengthFrom(build.getKey());
            float end = x + replayTickToTimelineX(build.getKey() + length);
            return Math.abs(mouseX - end) <= tolerance && mouseX - x - replayTickToTimelineX(build.getKey()) >= keyframeSize * 1.5f
                ? new ClipEdge(trackIndex, build.getKey(), length, false) : null;
        }
        if (track.keyframeType != OverdubKeyframeType.INSTANCE) {
            return null;
        }
        var entry = track.keyframesByTick.floorEntry(timelineXToReplayTick(mouseX - x + tolerance));
        if (entry == null || !(entry.getValue() instanceof OverdubKeyframe clip)) {
            return null;
        }
        float startX = x + replayTickToTimelineX(entry.getKey());
        float endX = x + replayTickToTimelineX(entry.getKey() + clip.durationTicks);
        if (Math.abs(mouseX - endX) <= tolerance && mouseX - startX >= keyframeSize * 1.5f) {
            return new ClipEdge(trackIndex, entry.getKey(), clip.durationTicks, false);
        }
        if (Math.abs(mouseX - startX) <= tolerance && endX - startX >= keyframeSize * 4f) {
            return new ClipEdge(trackIndex, entry.getKey(), clip.durationTicks, true);
        }
        return null;
    }

    /** Where the dragged edge is now, on the timeline. Shift snaps to keyframes like everywhere else. */
    private static int draggedEdgeTick() {
        int tick = timelineXToReplayTick(mouseX - x);
        if (ImGui.isKeyDown(GLFW.GLFW_KEY_LEFT_SHIFT) || ImGui.isKeyDown(GLFW.GLFW_KEY_RIGHT_SHIFT)) {
            int closestTick = findClosestKeyframeForSnap(tick);
            if (closestTick != -1) {
                tick = closestTick;
            }
        }
        return Math.max(0, tick);
    }

    private static void renderClipEdge(ImDrawList drawList, KeyframeTrack track, int trackIndex, int tick, OverdubKeyframe clip, float midY, float lineHeight) {
        ClipEdge dragged = grabbedClipEdge;
        if (dragged != null) {
            if (dragged.trackIndex() != trackIndex || dragged.tick() != tick) {
                return;
            }
            int start = tick;
            int length;
            String text;
            if (dragged.start()) {
                var trimmed = OverdubClips.draggedStart(track, tick, clip, draggedEdgeTick());
                start = trimmed.tick();
                length = trimmed.length();
                text = I18n.get("flashback.overdub.clip.trim_start_value", String.format(Locale.ROOT, "%.1f", trimmed.skip() / 20f), String.format(Locale.ROOT, "%.1f", length / 20f));
            } else {
                length = OverdubClips.clampLength(clip, draggedEdgeTick() - tick);
                text = I18n.get("flashback.overdub.clip.resize_value", String.format(Locale.ROOT, "%.1f", length / 20f));
            }
            float startX = x + replayTickToTimelineX(start);
            float endX = x + replayTickToTimelineX(start + length);
            drawList.addRect(startX, midY - keyframeSize, endX, midY + keyframeSize, 0xFFFFAA55, 3, 0, 2);
            ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
            ImGuiHelper.drawTooltip(text);
            return;
        }
        if (ImGui.isAnyMouseDown() || !ImGui.isWindowHovered() || Math.abs(mouseY - midY) > lineHeight / 2) {
            return;
        }
        ClipEdge edge = clipEdgeAt(trackIndex, track);
        if (edge == null || edge.tick() != tick) {
            return;
        }
        float edgeX = x + replayTickToTimelineX(edge.start() ? tick : tick + clip.durationTicks);
        drawList.addLine(edgeX, midY - keyframeSize - 2, edgeX, midY + keyframeSize + 2, 0xE0FFFFFF, 2);
        ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
        ImGuiHelper.drawTooltip(I18n.get(edge.start() ? (clip.takeId == null ? "flashback.overdub.clip.resize_start_hint" : "flashback.overdub.clip.trim_start_hint")
            : clip.takeId == null ? "flashback.overdub.clip.resize_hint" : "flashback.overdub.clip.trim_hint"));
    }

    private static void renderBuildEdge(ImDrawList drawList, KeyframeTrack track, int trackIndex, int tick, float midY, float lineHeight) {
        ClipEdge edge = grabbedClipEdge;
        boolean dragged = edge != null && edge.trackIndex() == trackIndex && edge.tick() == tick;
        if (!dragged && (edge != null || ImGui.isAnyMouseDown() || !ImGui.isWindowHovered() || Math.abs(mouseY - midY) > lineHeight / 2)) return;
        if (!dragged) edge = clipEdgeAt(trackIndex, track);
        if (edge == null || edge.tick() != tick) return;
        int length = dragged ? Math.max(1, draggedEdgeTick() - tick) : edge.ticks();
        float edgeX = x + replayTickToTimelineX(tick + length);
        drawList.addLine(edgeX, midY - keyframeSize - 2, edgeX, midY + keyframeSize + 2, 0xE0FFFFFF, 2);
        ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
        ImGuiHelper.drawTooltip(I18n.get("flashback.overdub.clip.resize_value", String.format(Locale.ROOT, "%.1f", length / 20f)));
    }

    private static void selectOnly(KeyframeType<?> type, int trackIndex, int tick) {
        selectedKeyframesList.clear();
        IntSet intSet = new IntOpenHashSet();
        intSet.add(tick);
        selectedKeyframesList.add(new SelectedKeyframes(type, trackIndex, intSet));
        selectedTrackIndex = trackIndex;
    }

    private static void releaseGrabbed(ReplayServer replayServer, int totalTicks, float contentY) {
        if (grabbedClipEdge != null && !ImGui.isMouseDown(ImGuiMouseButton.Left)) {
            ClipEdge edge = grabbedClipEdge;
            grabbedClipEdge = null;
            int target = draggedEdgeTick();
            if (target != (edge.start() ? edge.tick() : edge.tick() + edge.ticks())) {
                EditorState state = editorState;
                // After the timeline has let go of the editor lock; one undo step
                Minecraft.getInstance().schedule(() -> {
                    if (edge.start()) {
                        selectOnly(OverdubKeyframeType.INSTANCE, edge.trackIndex(), OverdubClips.trimStart(state, edge.trackIndex(), edge.tick(), target));
                    } else {
                        OverdubClips.resize(state, edge.trackIndex(), edge.tick(), target - edge.tick());
                        com.moulberry.flashback.worldbuild.BuildTimeline.resize(state, edge.trackIndex(), edge.tick(), target - edge.tick());
                    }
                });
            }
        }

        grabbedZoomBar = false;
        grabbedZoomBarResizeLeft = false;
        grabbedZoomBarResizeRight = false;
        grabbedExportBarResizeLeft = false;
        grabbedExportBarResizeRight = false;

        if (!ImGui.isAnyMouseDown()) {
            trackDisabledButtonDrag = false;
            repositioningKeyframeTrack = -1;
        }

        if (dragSelectOrigin != null) {
            float dragMinX = Math.min(dragSelectOrigin.x, mouseX);
            float dragMinY = Math.min(dragSelectOrigin.y, mouseY);
            float dragMaxX = Math.max(dragSelectOrigin.x, mouseX);
            float dragMaxY = Math.max(dragSelectOrigin.y, mouseY);

            float lineHeight = ImGui.getTextLineHeightWithSpacing() + ImGui.getStyle().getItemSpacingY();
            int minTrackIndex = (int) Math.floor((dragMinY - (contentY + 2))/lineHeight);
            int maxTrackIndex = (int) Math.floor((dragMaxY - (contentY + 2))/lineHeight);
            minTrackIndex = Math.max(0, minTrackIndex);
            maxTrackIndex = Math.min(editorScene.keyframeTracks.size()-1, maxTrackIndex);

            for (int trackIndex = minTrackIndex; trackIndex <= maxTrackIndex; trackIndex++) {
                KeyframeTrack keyframeTrack = editorScene.keyframeTracks.get(trackIndex);

                int minTick = timelineXToReplayTick(dragMinX - keyframeSize);
                int maxTick = timelineXToReplayTick(dragMaxX + keyframeSize);

                IntSet intSet = new IntOpenHashSet();

                for (int tick = minTick; tick <= maxTick; tick++) {
                    var entry = keyframeTrack.keyframesByTick.ceilingEntry(tick);
                    if (entry == null || entry.getKey() > maxTick) {
                        break;
                    }
                    tick = entry.getKey();
                    intSet.add(tick);
                }

                if (!intSet.isEmpty()) {
                    selectedKeyframesList.add(new SelectedKeyframes(keyframeTrack.keyframeType, trackIndex, intSet));
                }
            }

            dragSelectOrigin = null;
        }

        if (grabbedPlayback) {
            int desiredTick = timelineXToReplayTick(mouseX - x);

            if (ImGui.isKeyDown(GLFW.GLFW_KEY_LEFT_SHIFT) || ImGui.isKeyDown(GLFW.GLFW_KEY_RIGHT_SHIFT)) {
                int closestTick = findClosestKeyframeForSnap(desiredTick);
                if (closestTick != -1) {
                    desiredTick = closestTick;
                }
            }

            seekToMouse(replayServer, desiredTick, desiredTick != timelineXToReplayTick(mouseX - x));
            replayServer.replayPaused = true;
            grabbedPlayback = false;
        }

        if (grabbedKeyframe) {
            GrabMovementInfo grabMovementInfo = calculateGrabMovementInfo(totalTicks);

            if (grabMovementInfo.grabbedScalePivotTick >= 0 || grabMovementInfo.grabbedDelta != 0) {
                upgradeToSceneWrite();

                List<EditorSceneHistoryAction> undo = new ArrayList<>();
                List<EditorSceneHistoryAction> redo = new ArrayList<>();
                int movedKeyframes = 0;

                for (SelectedKeyframes selectedKeyframes : selectedKeyframesList) {
                    int trackIndex = selectedKeyframes.trackIndex();
                    KeyframeTrack keyframeTrack = editorScene.keyframeTracks.get(trackIndex);

                    IntList selectedTicks = new IntArrayList(selectedKeyframes.keyframeTicks());

                    // Sorting because clamping can result in overlaps
                    selectedTicks.sort(mouseX < grabbedKeyframeMouseX ? IntComparators.NATURAL_COMPARATOR : IntComparators.OPPOSITE_COMPARATOR);

                    selectedKeyframes.keyframeTicks().clear();

                    Int2ObjectMap<Keyframe> removeFromTick = new Int2ObjectOpenHashMap<>();
                    Int2ObjectMap<Keyframe> addToTick = new Int2ObjectOpenHashMap<>();

                    for (int i = 0; i < selectedTicks.size(); i++) {
                        int tick = selectedTicks.getInt(i);

                        Keyframe keyframe = keyframeTrack.keyframesByTick.get(tick);
                        if (keyframe == null) {
                            continue;
                        }

                        int newTick = tick + grabMovementInfo.grabbedDelta;

                        if (grabMovementInfo.grabbedScalePivotTick >= 0) {
                            int tickDelta = tick - grabMovementInfo.grabbedScalePivotTick;
                            newTick = grabMovementInfo.grabbedScalePivotTick + Math.round(tickDelta * grabMovementInfo.grabbedScaleFactor);
                        }

                        newTick = Math.max(0, Math.min(totalTicks, newTick));

                        if (tick != newTick) {
                            Keyframe copied = keyframe.copy();

                            removeFromTick.put(tick, copied);
                            addToTick.put(newTick, copied);

//                            undo.add(new EditorStateHistoryAction.RemoveKeyframe(keyframeTrack.keyframeType, trackIndex, newTick));
//                            undoAdd.add(new EditorStateHistoryAction.SetKeyframe(keyframeTrack.keyframeType, trackIndex, tick, copied));
//
//                            redo.add(new EditorStateHistoryAction.RemoveKeyframe(keyframeTrack.keyframeType, trackIndex, tick));
//                            redoAdd.add(new EditorStateHistoryAction.SetKeyframe(keyframeTrack.keyframeType, trackIndex, newTick, copied));

                            movedKeyframes += 1;
                        }

                        selectedKeyframes.keyframeTicks().add(newTick);
                    }

                    for (int removeTick : removeFromTick.keySet()) {
                        if (!addToTick.containsKey(removeTick)) {
                            redo.add(new EditorSceneHistoryAction.RemoveKeyframe(keyframeTrack.keyframeType, trackIndex, removeTick));
                        }
                    }
                    for (Int2ObjectMap.Entry<Keyframe> entry : addToTick.int2ObjectEntrySet()) {
                        redo.add(new EditorSceneHistoryAction.SetKeyframe(keyframeTrack.keyframeType, trackIndex, entry.getIntKey(), entry.getValue()));

                        if (!removeFromTick.containsKey(entry.getIntKey())) {
                            Keyframe existing = keyframeTrack.keyframesByTick.get(entry.getIntKey());
                            if (existing != null) {
                                undo.add(new EditorSceneHistoryAction.SetKeyframe(keyframeTrack.keyframeType, trackIndex, entry.getIntKey(), existing.copy()));
                            } else {
                                undo.add(new EditorSceneHistoryAction.RemoveKeyframe(keyframeTrack.keyframeType, trackIndex, entry.getIntKey()));
                            }
                        }
                    }
                    for (Int2ObjectMap.Entry<Keyframe> entry : removeFromTick.int2ObjectEntrySet()) {
                        undo.add(new EditorSceneHistoryAction.SetKeyframe(keyframeTrack.keyframeType, trackIndex, entry.getIntKey(), entry.getValue()));
                    }
                }

                editorScene.push(new EditorSceneHistoryEntry(undo, redo, I18n.get("flashback.moved_n_keyframes", movedKeyframes)));
                editorState.markDirty();
            }

            grabbedKeyframe = false;
        }

        if (pendingStepBackwardsTicks > 0 && !ImGui.isKeyDown(GLFW.GLFW_KEY_LEFT)) {
            replayServer.goToReplayTick(outOfHiddenCut(replayServer, Math.max(0, replayServer.getReplayTick() - pendingStepBackwardsTicks), false));
            replayServer.forceApplyKeyframes.set(true);
            pendingStepBackwardsTicks = 0;
        }
    }

    record GrabMovementInfo(int grabbedDelta, int grabbedScalePivotTick, float grabbedScaleFactor) {}

    private static GrabMovementInfo calculateGrabMovementInfo(int totalTicks) {
        int grabbedDelta = 0;
        int grabbedScalePivotTick = -1;
        float grabbedScaleFactor = 0f;

        if (ImGui.isKeyDown(GLFW.GLFW_KEY_LEFT_ALT) || ImGui.isKeyDown(GLFW.GLFW_KEY_RIGHT_ALT)) {
            int minTick = totalTicks;
            int maxTick = 0;

            for (SelectedKeyframes selectedKeyframes : selectedKeyframesList) {
                IntIterator iterator = selectedKeyframes.keyframeTicks().iterator();
                while (iterator.hasNext()) {
                    int tick = iterator.nextInt();
                    minTick = Math.min(minTick, tick);
                    maxTick = Math.max(maxTick, tick);
                }
            }

            if (minTick == maxTick) {
                ImGuiHelper.drawTooltip(I18n.get("flashback.scale_percentage_label", 100));
            } else {
                if (minTick == grabbedKeyframeTick || minTick == timelineXToReplayTick(grabbedKeyframeMouseX - x)) {
                    grabbedScalePivotTick = maxTick;
                } else {
                    grabbedScalePivotTick = minTick;
                }

                float pivotMouseX = x + replayTickToTimelineX(grabbedScalePivotTick);
                grabbedScaleFactor = (mouseX - pivotMouseX) / (grabbedKeyframeMouseX - pivotMouseX);

                if (!Float.isFinite(grabbedScaleFactor)) {
                    grabbedScaleFactor = 1f;
                }

                ImGuiHelper.drawTooltip(I18n.get("flashback.scale_percentage_label", Math.round(grabbedScaleFactor*100)));
            }

            return new GrabMovementInfo(0, grabbedScalePivotTick, grabbedScaleFactor);
        } else if (grabbedKeyframeMouseX != mouseX || enableKeyframeMovement) {
            enableKeyframeMovement = true;
            grabbedDelta = timelineDeltaToReplayTickDelta(mouseX - grabbedKeyframeMouseX);

            boolean isShiftDown = ImGui.isKeyDown(GLFW.GLFW_KEY_LEFT_SHIFT) || ImGui.isKeyDown(GLFW.GLFW_KEY_RIGHT_SHIFT);

            if (isShiftDown) {
                int closestTick = -1;
                for (int i = 0; i < editorScene.keyframeTracks.size(); i++) {
                    if (i == grabbedKeyframeTrack) {
                        continue;
                    }

                    KeyframeTrack track = editorScene.keyframeTracks.get(i);

                    Integer floor = track.keyframesByTick.floorKey(grabbedKeyframeTick);
                    Integer ceil = track.keyframesByTick.ceilingKey(grabbedKeyframeTick);

                    float floorX = floor == null ? Float.NaN : x + replayTickToTimelineX(floor);
                    float ceilX = ceil == null ? Float.NaN : x + replayTickToTimelineX(ceil);

                    Integer closest = Utils.chooseClosest(mouseX, floorX, floor, ceilX, ceil, keyframeSize);
                    if (closest != null) {
                        if (closestTick == -1) {
                            closestTick = closest;
                        } else if (Math.abs(closest - grabbedKeyframeTick) < Math.abs(closestTick - grabbedKeyframeTick)) {
                            closestTick = closest;
                        }
                    }
                }
                if (closestTick != -1) {
                    grabbedDelta = closestTick - grabbedKeyframeTick;
                }
            }

            String tooltip = I18n.get("flashback.tick_label", grabbedKeyframeTick + grabbedDelta);

            if (grabbedDelta >= 0) {
                tooltip += I18n.get("flashback.tick_offset", "+" + grabbedDelta);
            } else {
                tooltip += I18n.get("flashback.tick_offset", grabbedDelta);
            }

            if (!isShiftDown && editorScene.keyframeTracks.size() > 1) {
                tooltip += "\n" + I18n.get("flashback.hold_shift_to_snap");
            }

            ImGuiHelper.drawTooltip(tooltip);
        }

        return new GrabMovementInfo(grabbedDelta, grabbedScalePivotTick, grabbedScaleFactor);
    }

    private static void renderKeyframes(float x, float y, float mouseX, int minTicks, float availableTicks, int totalTicks) {
        float lineHeight = ImGui.getTextLineHeightWithSpacing() + ImGui.getStyle().getItemSpacingY();

        ImDrawList drawList = ImGui.getWindowDrawList();

        GrabMovementInfo grabMovementInfo = null;
        if (grabbedKeyframe) {
            grabMovementInfo = calculateGrabMovementInfo(totalTicks);
        }

        float timelineScale = availableTicks / timelineWidth;
        float minTimelineX = x + middleX;
        float maxTimelineX = x + width;

        for (int trackIndex = 0; trackIndex < editorScene.keyframeTracks.size(); trackIndex++) {
            KeyframeTrack keyframeTrack = editorScene.keyframeTracks.get(trackIndex);

            TreeMap<Integer, Keyframe> keyframeTimes = keyframeTrack.keyframesByTick;

            SelectedKeyframes selectedKeyframesForTrack = null;
            for (SelectedKeyframes selectedKeyframes : selectedKeyframesList) {
                if (selectedKeyframes.trackIndex() == trackIndex) {
                    selectedKeyframesForTrack = selectedKeyframes;
                    break;
                }
            }

            int minKeyframeTick = firstShownTick();

            if (!keyframeTrack.keyframeType.cullKeyframesInTimelineToTheLeft()) {
                minKeyframeTick = Integer.MIN_VALUE;
            }

            for (int tick = minKeyframeTick; tick <= lastShownTick(); tick++) {
                var entry = keyframeTimes.ceilingEntry(tick);
                if (entry == null || entry.getKey() > lastShownTick()) {
                    break;
                }
                tick = entry.getKey();

                Keyframe keyframe = entry.getValue();

                float midY = y + 2 + (trackIndex+0.5f) * lineHeight;

                if (selectedKeyframesForTrack != null && selectedKeyframesForTrack.keyframeTicks().contains(tick)) {
                    int newTick = tick;

                    if (grabMovementInfo != null) {
                        newTick = tick + grabMovementInfo.grabbedDelta;

                        if (grabMovementInfo.grabbedScalePivotTick >= 0) {
                            int tickDelta = tick - grabMovementInfo.grabbedScalePivotTick;
                            newTick = grabMovementInfo.grabbedScalePivotTick + Math.round(tickDelta * grabMovementInfo.grabbedScaleFactor);
                        }

                        newTick = Math.max(0, Math.min(totalTicks, newTick));
                    }

                    int keyframeX = replayTickToTimelineX(newTick);

                    float midX = x + keyframeX;

                    keyframe.drawOnTimeline(drawList, keyframeSize, midX, midY, keyframeTrack.enabled ? 0xFF0000FF : 0x800000FF,
                            timelineScale, minTimelineX, maxTimelineX, tick, keyframeTimes);
                } else {
                    int keyframeX = replayTickToTimelineX(tick);

                    float midX = x + keyframeX;

                    int colour = -1;
                    if (keyframeTrack.keyframeType == TimelapseKeyframeType.INSTANCE) {
                        if (keyframeTrack.keyframesByTick.size() == 1) {
                            colour = 0xFF155FFF;

                            if (Math.abs(mouseX - midX) < keyframeSize && Math.abs(mouseY - midY) < keyframeSize) {
                                ImGuiHelper.drawTooltip(I18n.get("flashback.timelapse_requires_two_keyframes"));
                            }
                        } else {
                            var floorEntry = keyframeTrack.keyframesByTick.floorEntry(tick - 1);
                            if (floorEntry != null && floorEntry.getValue() instanceof TimelapseKeyframe timelapseKeyframe) {
                                if (timelapseKeyframe.ticks >= ((TimelapseKeyframe) keyframe).ticks) {
                                    colour = 0xFF155FFF;

                                    if (Math.abs(mouseX - midX) < keyframeSize && Math.abs(mouseY - midY) < keyframeSize) {
                                        ImGuiHelper.drawTooltip(I18n.get("flashback.timelapse_explanation"));
                                    }
                                }
                            }
                        }
                    }
                    if (!keyframeTrack.enabled) {
                        colour &= 0xFFFFFF;
                        colour |= 0x80000000;
                    }

                    keyframe.drawOnTimeline(drawList, keyframeSize, midX, midY, colour,
                            timelineScale, minTimelineX, maxTimelineX, tick, keyframeTimes);
                }

                if (grabMovementInfo == null && keyframe instanceof BuildKeyframe) {
                    renderBuildEdge(drawList, keyframeTrack, trackIndex, tick, midY, lineHeight);
                }

                if (grabMovementInfo == null && keyframe instanceof OverdubKeyframe clip) {
                    renderClipEdge(drawList, keyframeTrack, trackIndex, tick, clip, midY, lineHeight);
                }

                if ((selectedKeyframesForTrack == null || grabMovementInfo == null) && keyframeTrack.keyframeType == TimelapseKeyframeType.INSTANCE) {
                    var floorEntry = keyframeTrack.keyframesByTick.floorEntry(tick - 1);
                    if (floorEntry != null) {
                        TimelapseKeyframe left = (TimelapseKeyframe) floorEntry.getValue();
                        TimelapseKeyframe right = (TimelapseKeyframe) keyframe;

                        int leftX = replayTickToTimelineX(floorEntry.getKey());
                        int rightX = replayTickToTimelineX(tick);

                        int tickDelta = right.ticks - left.ticks;
                        String message;
                        int textColour = -1;
                        if (tickDelta <= 0) {
                            message = I18n.get("flashback.invalid").toUpperCase(Locale.ROOT);
                            textColour = 0xFF155FFF;
                        } else {
                            message = Utils.timeInTicksToString(tickDelta);
                        }

                        float textY = midY - lineHeight*0.3f;
                        float midX = (leftX + rightX)/2f;

                        String durationMessage = I18n.get("flashback.select_replay.duration", message);
                        float textWidth = ImGuiHelper.calcTextWidth(durationMessage);
                        if (textWidth <= rightX - leftX) {
                            ImGui.getWindowDrawList().addText(x + midX - textWidth/2, textY,
                                textColour, durationMessage);
                        } else {
                            textWidth = ImGuiHelper.calcTextWidth(message);
                            if (textWidth <= rightX - leftX) {
                                ImGui.getWindowDrawList().addText(x + midX - textWidth/2, textY,
                                    textColour, message);
                            }
                        }

                        float startLine1 = x + leftX + keyframeSize;
                        float endLine1 = x + midX - textWidth/2f - 5;
                        float startLine2 = x + midX + textWidth/2f + 5;
                        float endLine2 = x + rightX - keyframeSize;
                        if (startLine1 < endLine1) {
                            ImGui.getWindowDrawList().addLine(startLine1, midY, endLine1, midY, 0x80FFFFFF);
                        }
                        if (startLine2 < endLine2) {
                            ImGui.getWindowDrawList().addLine(startLine2, midY, endLine2, midY, 0x80FFFFFF);
                        }
                    }
                }
            }
        }
    }

    private static void renderKeyframeElements(float x, float y, int cursorTicks, int middleX) {
        ImGui.setCursorScreenPos(x + 8, y + 6);
        float lineHeight = ImGui.getTextLineHeightWithSpacing() + ImGui.getStyle().getItemSpacingY();

        int keyframeTrackToDelete = -1;
        int keyframeTrackToClear = -1;

        ImDrawList drawList = ImGui.getWindowDrawList();

        float buttonSize = ImGui.getTextLineHeight();
        float spacingX = ImGui.getStyle().getItemSpacingX();

        boolean hasOpenPopup = false;

        double animationMultiplier = Math.pow(0.9D, renderDeltaNanos / 10_000_000D);

        for (int trackIndex = 0; trackIndex < editorScene.keyframeTracks.size(); trackIndex++) {
            KeyframeTrack keyframeTrack = editorScene.keyframeTracks.get(trackIndex);
            KeyframeType<?> keyframeType = keyframeTrack.keyframeType;

            ImGui.pushID(trackIndex);

            if (trackIndex == openCreateKeyframeAtTickTrack) {
                ImGui.openPopup("##CreateKeyframeAtTickPopup");
                openCreateKeyframeAtTickTrack = -1;
            }

            if (ImGuiHelper.beginPopup("##CreateKeyframeAtTickPopup")) {
                if (ImGui.menuItem(I18n.get("flashback.create_keyframe_at_n", createKeyframeAtTick) + "##CreateKeyframeAtN")) {
                    ImGui.closeCurrentPopup();
                    ImGui.endPopup();

                    createNewKeyframe(trackIndex, createKeyframeAtTick, keyframeType, keyframeTrack);
                } else {
                    ImGui.endPopup();
                }
            }

            String icon = keyframeType.icon();
            String name = keyframeTrack.customName;
            if (name == null) {
                name = keyframeType.name();
            }
            String nameWithIcon = name;
            if (icon != null) {
                nameWithIcon = icon + " " + name;
            }

            keyframeTrack.animatedOffsetInUi *= animationMultiplier;
            if (Math.abs(keyframeTrack.animatedOffsetInUi) < 1) {
                keyframeTrack.animatedOffsetInUi = 0;
            }

            float trackOffset = repositioningKeyframeTrack == trackIndex ? mouseY - dragStartMouseY : (int) keyframeTrack.animatedOffsetInUi;
            ImGui.setCursorPosX(repositioningKeyframeTrack == trackIndex ? 3 : 2);
            ImGui.setCursorPosY(ImGui.getCursorPosY() + trackOffset);

            if (keyframeTrack.customColour != 0) {
                int colour = keyframeTrack.customColour & 0xFFFFFF;
                colour |= 0x30000000;
                float rectY = y + 3 + trackIndex * lineHeight;
                if (trackIndex == 0) {
                    rectY -= 1;
                }
                drawList.addRectFilled(x + middleX + 1, rectY, x + width,
                        y + 2 + trackIndex * lineHeight + lineHeight, colour);
            }

            ImGui.pushStyleVar(ImGuiStyleVar.ItemSpacing, 0, 0);
            if (repositioningKeyframeTrack == trackIndex) {
                ImGui.textUnformatted("\ue945");
            } else {
                ImGui.textDisabled("\ue945");
                if (ImGui.isItemClicked(ImGuiMouseButton.Left)) {
                    repositioningKeyframeTrack = trackIndex;
                }
            }
            ImGui.sameLine();
            ImGui.popStyleVar();

            if (keyframeTrack.nameEditField != null) {
                ImGui.pushStyleVar(ImGuiStyleVar.ItemSpacing, 0, 0);
                ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, 0, 0);
                if (icon != null) {
                    ImGui.textUnformatted(icon + " ");
                    ImGui.sameLine();
                }
                ImGui.setNextItemWidth(120);
                if (keyframeTrack.forceFocusTrack) {
                    keyframeTrack.forceFocusTrack = false;
                    ImGui.setKeyboardFocusHere();
                }
                boolean returnValue = ImGui.inputText("##TrackName", keyframeTrack.nameEditField, ImGuiInputTextFlags.EnterReturnsTrue | ImGuiInputTextFlags.AutoSelectAll);
                if (returnValue || ImGui.isItemDeactivated()) {
                    keyframeTrack.customName = ImGuiHelper.getString(keyframeTrack.nameEditField).trim();
                    if (keyframeTrack.customName.isEmpty() || keyframeTrack.customName.equals(keyframeType.name())) {
                        keyframeTrack.customName = null;
                    }
                    keyframeTrack.nameEditField = null;
                }
                ImGui.popStyleVar(2);
            } else {
                if (keyframeTrack.enabled) {
                    if (keyframeTrack.customColour != 0) {
                        ImGui.textColored(keyframeTrack.customColour, nameWithIcon);
                    } else {
                        ImGui.textUnformatted(nameWithIcon);
                    }
                } else {
                    ImGui.textDisabled(nameWithIcon);
                }
                if (ImGui.isItemClicked(ImGuiMouseButton.Left)) {
                    selectedTrackIndex = trackIndex;
                }
                if (trackIndex == selectedTrackIndex) {
                    drawList.addRect(ImGui.getItemRectMinX() - 2, ImGui.getItemRectMinY() - 1,
                        ImGui.getItemRectMaxX() + 2, ImGui.getItemRectMaxY() + 1, 0xFF00AAFF, 3);
                }
                if (ImGui.isItemClicked(ImGuiMouseButton.Left) && ImGui.isMouseDoubleClicked(ImGuiMouseButton.Left)) {
                    keyframeTrack.nameEditField = ImGuiHelper.createResizableImString(name);
                    keyframeTrack.forceFocusTrack = true;
                }
                if (ImGui.isItemClicked(ImGuiMouseButton.Right)) {
                    ImGui.openPopup("##TrackPopup");
                }
            }

            ImGui.sameLine();

            float buttonX = x + middleX - (buttonSize + spacingX) * 3;
            float buttonY = ImGui.getCursorScreenPosY();
            ImGui.setCursorPosX(buttonX - x);
            if (ImGui.invisibleButton("##TrackOptions", buttonSize, buttonSize) || ImGui.isItemClicked(ImGuiMouseButton.Right)) {
                ImGui.openPopup("##TrackPopup");
            }
            drawList.addText(buttonX - 2, buttonY, -1, "\ue5d2");
            ImGuiHelper.tooltip(I18n.get("flashback.open_track_options"));

            ImGui.sameLine();

            buttonX += buttonSize + spacingX;
            ImGui.setCursorPosX(buttonX - x);
            ImGui.invisibleButton("##ToggleEnabled", buttonSize, buttonSize);
            if (ImGui.isItemHovered(trackDisabledButtonDrag ? ImGuiHoveredFlags.AllowWhenBlockedByActiveItem : 0)) {
                if (trackDisabledButtonDrag) {
                    keyframeTrack.enabled = trackDisabledButtonDragValue;
                    editorState.markDirty();
                } else if (ImGui.isMouseClicked(ImGuiMouseButton.Left, false)) {
                    keyframeTrack.enabled = !keyframeTrack.enabled;
                    editorState.markDirty();
                    trackDisabledButtonDragValue = keyframeTrack.enabled;
                    trackDisabledButtonDrag = true;
                }
            }
            if (keyframeTrack.enabled) {
                drawList.addText(buttonX - 2, buttonY, -1, "\ue8f4");
                ImGuiHelper.tooltip(I18n.get("flashback.disable_keyframe_track"));
            } else {
                drawList.addText(buttonX - 2, buttonY, -1, "\ue8f5");
                ImGuiHelper.tooltip(I18n.get("flashback.enable_keyframe_track"));
            }

            if (keyframeTrack.keyframeType.canBeCreatedNormally()) {
                ImGui.sameLine();
                buttonX += buttonSize + spacingX;
                ImGui.setCursorPosX(buttonX - x);
                if (ImGui.invisibleButton("##Add", buttonSize, buttonSize)) {
                    createNewKeyframe(trackIndex, cursorTicks, keyframeType, keyframeTrack);

                    if (keyframeType instanceof CameraKeyframeType && Minecraft.getInstance().player != Minecraft.getInstance().getCameraEntity()) {
                        ReplayUI.setInfoOverlay(I18n.get("flashback.camera_keyframes_not_needed"));
                        Minecraft.getInstance().getConnection().sendCommand("spectate");
                    }
                }
                drawList.addText(buttonX - 2, buttonY, -1, "\ue148");
                ImGuiHelper.tooltip(I18n.get("flashback.add_keyframe"));
            }

            if (ImGuiHelper.beginPopup("##CreateKeyframe")) {
                if (createKeyframeWithPopup != null) {
                    hasOpenPopup = true;
                    Keyframe keyframe = createKeyframeWithPopup.render();
                    if (keyframe != null) {
                        upgradeToSceneWrite();
                        editorScene.setKeyframe(trackIndex, createKeyframeWithPopupTick, keyframe);
                        editorState.markDirty();
                        ImGui.closeCurrentPopup();
                    }
                } else {
                    ImGui.closeCurrentPopup();
                }
                ImGui.endPopup();
            }

            boolean openTrackColourPopup = false;

            if (ImGuiHelper.beginPopup("##TrackPopup")) {
                if (ImGui.menuItem("\ue3c9 " + I18n.get("flashback.rename"))) {
                    keyframeTrack.nameEditField = ImGuiHelper.createResizableImString(name);
                    keyframeTrack.forceFocusTrack = true;
                }
                if (ImGui.menuItem("\ue40a " + I18n.get("flashback.set_colour"))) {
                    openTrackColourPopup = true;
                }
                if (ImGui.menuItem("\ue872 " + I18n.get("flashback.delete_track"))) {
                    keyframeTrackToDelete = trackIndex;
                }
                if (ImGui.menuItem("\ue14a " + I18n.get("flashback.clear_keyframes"))) {
                    keyframeTrackToClear = trackIndex;
                }
                ImGui.endPopup();
            }

            if (openTrackColourPopup) {
                ImGui.openPopup("##SetTrackColour");
            }
            if (ImGuiHelper.beginPopup("##SetTrackColour")) {
                if (ImGui.button(I18n.get("flashback.reset_to_default") + "##ResetToDefault")) {
                    keyframeTrack.customColour = 0;
                    ImGui.closeCurrentPopup();
                } else {
                    int colour = keyframeTrack.customColour;
                    if (colour == 0) {
                        colour = ImGui.getColorU32(ImGuiCol.Text);
                    }
                    ImVec4 imVec4 = new ImVec4();
                    ImGui.colorConvertU32ToFloat4(imVec4, colour);
                    float[] colourArray = new float[]{imVec4.x, imVec4.y, imVec4.z};
                    if (ImGui.colorPicker3(I18n.get("flashback.track_colour"), colourArray)) {
                        keyframeTrack.customColour = ImGui.colorConvertFloat4ToU32(colourArray[0], colourArray[1], colourArray[2], 1.0f);
                    }
                }
                ImGui.endPopup();
            }

            ImGui.setCursorPosY(ImGui.getCursorPosY() - trackOffset);

            ImGui.separator();

            ImGui.popID();
        }

        if (!hasOpenPopup) {
            createKeyframeWithPopup = null;
            createKeyframeWithPopupTick = cursorTicks;
        }
        openCreateKeyframeAtTickTrack = -1;

        if (keyframeTrackToDelete >= 0) {
            upgradeToSceneWrite();

            if (keyframeTrackToDelete < editorScene.keyframeTracks.size()) {
                List<EditorSceneHistoryAction> undo = new ArrayList<>();
                List<EditorSceneHistoryAction> redo = new ArrayList<>();

                KeyframeTrack keyframeTrack = editorScene.keyframeTracks.get(keyframeTrackToDelete);

                undo.add(new EditorSceneHistoryAction.AddTrack(keyframeTrack.keyframeType, keyframeTrackToDelete));
                for (Map.Entry<Integer, Keyframe> entry : keyframeTrack.keyframesByTick.entrySet()) {
                    undo.add(new EditorSceneHistoryAction.SetKeyframe(keyframeTrack.keyframeType, keyframeTrackToDelete, entry.getKey(), entry.getValue().copy()));
                }

                redo.add(new EditorSceneHistoryAction.RemoveTrack(keyframeTrack.keyframeType, keyframeTrackToDelete));

                editorScene.push(new EditorSceneHistoryEntry(undo, redo, I18n.get("flashback.delete_named_track", keyframeTrack.keyframeType.name())));
                editorState.markDirty();
                selectedKeyframesList.clear();
            }
        } else if (keyframeTrackToClear >= 0) {
            upgradeToSceneWrite();

            if (keyframeTrackToClear < editorScene.keyframeTracks.size()) {
                List<EditorSceneHistoryAction> undo = new ArrayList<>();
                List<EditorSceneHistoryAction> redo = new ArrayList<>();

                KeyframeTrack keyframeTrack = editorScene.keyframeTracks.get(keyframeTrackToClear);

                for (Map.Entry<Integer, Keyframe> entry : keyframeTrack.keyframesByTick.entrySet()) {
                    undo.add(new EditorSceneHistoryAction.SetKeyframe(keyframeTrack.keyframeType, keyframeTrackToClear, entry.getKey(), entry.getValue().copy()));
                    redo.add(new EditorSceneHistoryAction.RemoveKeyframe(keyframeTrack.keyframeType, keyframeTrackToClear, entry.getKey()));
                }

                editorScene.push(new EditorSceneHistoryEntry(undo, redo, I18n.get("flashback.clear_named_track", keyframeTrack.keyframeType.name())));
                editorState.markDirty();
                selectedKeyframesList.clear();
            }
        }

        ImGui.setCursorPosX(8);
        if (ImGui.smallButton(I18n.get("flashback.add_element") + "##AddElement")) {
            ImGui.openPopup("##AddKeyframeElement");
        }

        ImGui.sameLine();

        boolean openNewScenePopup = false;
        boolean openRenameScenePopup = false;
        boolean openDeleteScenePopup = false;

        List<EditorScene> scenes = editorState.getScenes(editorSceneStamp);

        ImGui.setNextItemWidth(middleX - ImGui.getCursorPosX() - spacingX);
        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, 4, 0);
        if (ImGui.beginCombo("##SceneSwitcher", editorScene.name, ImGuiComboFlags.HeightLargest)) {
            if (ImGui.menuItem("\ue148 " + I18n.get("flashback.new_scene"))) {
                openNewScenePopup = true;
            }
            if (ImGui.menuItem("\ue3c9 " + I18n.get("flashback.rename"))) {
                openRenameScenePopup = true;
            }
            if (scenes.size() > 1 && editorScene.keyframeTracks.isEmpty() && ImGui.menuItem("\ue92b " + I18n.get("flashback.delete_forever"))) {
                openDeleteScenePopup = true;
            }

            ImGui.separator();

            for (int i = 0; i < scenes.size(); i++) {
                EditorScene otherScene = scenes.get(i);

                ImGui.pushID(i);
                boolean selected = i == editorState.getSceneIndex();
                if (ImGui.selectable(otherScene.name, selected) && !selected) {
                    upgradeToSceneWrite();
                    editorState.setSceneIndex(i, editorSceneStamp);
                }
                if (selected) ImGui.setItemDefaultFocus();
                ImGui.popID();
            }

            ImGui.endCombo();
        }
        ImGui.popStyleVar();

        // Add a bit of extra space at the bottom
        ImGui.dummy(0, lineHeight / 4);

        if (openNewScenePopup) {
            ImGui.openPopup("##NewScene");
            sceneNameString = ImGuiHelper.createResizableImString(I18n.get("flashback.default_scene_name", scenes.size() + 1));
        }
        if (ImGuiHelper.beginPopup("##NewScene")) {
            if (openNewScenePopup) ImGui.setKeyboardFocusHere();
            ImGui.inputText(I18n.get("flashback.name"), sceneNameString);

            if (ImGui.button(I18n.get("flashback.create")) || ReplayUI.consumeConfirm()) {
                String sceneName = ImGuiHelper.getString(sceneNameString).trim();
                if (!sceneName.isEmpty()) {
                    upgradeToSceneWrite();
                    scenes.add(new EditorScene(sceneName));
                    editorState.setSceneIndex(scenes.size() - 1, editorSceneStamp);
                    editorState.markDirty();
                    ImGui.closeCurrentPopup();
                }
            }
            ImGui.sameLine();
            if (ImGui.button(I18n.get("gui.cancel")) || ReplayUI.consumeCancel()) {
                ImGui.closeCurrentPopup();
            }

            ImGui.endPopup();
        }

        if (openRenameScenePopup) {
            ImGui.openPopup("##RenameScene");
            sceneNameString = ImGuiHelper.createResizableImString(editorScene.name);
        }
        if (ImGuiHelper.beginPopup("##RenameScene")) {
            if (openRenameScenePopup) ImGui.setKeyboardFocusHere();
            ImGui.inputText(I18n.get("flashback.name"), sceneNameString);

            if (ImGui.button(I18n.get("flashback.rename")) || ReplayUI.consumeConfirm()) {
                String sceneName = ImGuiHelper.getString(sceneNameString).trim();
                if (!sceneName.isEmpty()) {
                    upgradeToSceneWrite();
                    editorScene.name = sceneName;
                    editorState.markDirty();
                    ImGui.closeCurrentPopup();
                }
            }
            ImGui.sameLine();
            if (ImGui.button(I18n.get("gui.cancel")) || ReplayUI.consumeCancel()) {
                ImGui.closeCurrentPopup();
            }

            ImGui.endPopup();
        }

        if (openDeleteScenePopup) {
            ImGui.openPopup("##DeleteScene");
        }
        if (ImGuiHelper.beginPopup("##DeleteScene")) {
            if (scenes.size() > 1 && editorScene.keyframeTracks.isEmpty()) {
                ImGui.textUnformatted(I18n.get("flashback.delete_scene_confirm1"));
                ImGui.textUnformatted(I18n.get("flashback.delete_scene_confirm2"));
                ImGui.textUnformatted(I18n.get("flashback.delete_scene_confirm3"));

                if (ImGui.button(I18n.get("flashback.delete_forever"))) {
                    upgradeToSceneWrite();
                    int sceneIndex = editorState.getSceneIndex();
                    scenes.remove(sceneIndex);
                    if (sceneIndex >= scenes.size()) {
                        editorState.setSceneIndex(scenes.size() - 1, editorSceneStamp);
                    }
                    editorState.markDirty();
                    ImGui.closeCurrentPopup();
                }
                ImGui.sameLine();
                if (ImGui.button(I18n.get("gui.cancel")) || ReplayUI.consumeCancel()) {
                    ImGui.closeCurrentPopup();
                }
            } else {
                ImGui.closeCurrentPopup();
            }

            ImGui.endPopup();
        }

        if (ImGuiHelper.beginPopup("##AddKeyframeElement")) {
            for (KeyframeType<?> type : KeyframeRegistry.getTypes()) {
                if (!type.canBeCreatedNormally()) {
                    continue;
                }
                if (ImGui.selectable(type.name())) {
                    upgradeToSceneWrite();
                    List<EditorSceneHistoryAction> undo = new ArrayList<>();
                    List<EditorSceneHistoryAction> redo = new ArrayList<>();

                    int index = editorScene.keyframeTracks.size();
                    undo.add(new EditorSceneHistoryAction.RemoveTrack(type, index));
                    redo.add(new EditorSceneHistoryAction.AddTrack(type, index));

                    editorScene.push(new EditorSceneHistoryEntry(undo, redo, I18n.get("flashback.create_named_track", type.name())));
                    editorState.markDirty();
                    ImGui.closeCurrentPopup();

                    if (type == CameraKeyframeType.INSTANCE) {
                        lastKeyframeTrackCameraWasAddedTo = editorScene.keyframeTracks.get(index);
                    }
                }
            }
            ImGui.endPopup();
        }
    }

    private static void createNewKeyframe(int trackIndex, int tick, KeyframeType<?> keyframeType, KeyframeTrack keyframeTrack) {
        if (!keyframeType.canBeCreatedNormally()) {
            return;
        }

        upgradeToSceneWrite();

        Keyframe keyframe = keyframeType.createDirect();
        if (keyframe == null && keyframeType == com.moulberry.flashback.keyframe.types.TrackEntityKeyframeType.INSTANCE) {
            // Flashback 3.0: capture the current free camera shot relative to the tracked entity. Falls back to the
            // popup when the track is empty and there's no entity to attach to.
            keyframe = com.moulberry.flashback.keyframe.types.TrackEntityKeyframeType.createFromCamera(keyframeTrack, tick);
        }
        if (keyframe == null && keyframeType == com.moulberry.flashback.keyframe.types.SpectateKeyframeType.INSTANCE) {
            // Flashback 3.0: falls back to the popup with a list of entities when the camera isn't pointing at one
            keyframe = com.moulberry.flashback.keyframe.types.SpectateKeyframeType.createFromCamera(keyframeTrack, tick);
        }
        if (keyframe != null) {
            if (keyframeType == CameraKeyframeType.INSTANCE) {
                lastKeyframeTrackCameraWasAddedTo = editorScene.keyframeTracks.get(trackIndex);
            }

            editorScene.setKeyframe(trackIndex, tick, keyframe);
            editorState.markDirty();
        } else {
            if (keyframeType == TimelapseKeyframeType.INSTANCE && keyframeTrack.keyframesByTick.isEmpty()) {
                editorScene.setKeyframe(trackIndex, tick, new TimelapseKeyframe(0));
                editorState.markDirty();
            } else {
                createKeyframeWithPopup = keyframeType.createPopup();
                if (createKeyframeWithPopup != null) {
                    ImGui.openPopup("##CreateKeyframe");
                    createKeyframeWithPopupTick = tick;
                }
            }
        }
    }

    /** In a project: what is trimmed away from its recordings, darkened and crossed out. Playback jumps over it. */
    private static void renderCuts(ReplayServer replayServer, ImDrawList drawList) {
        var cuts = replayServer.getCuts();
        float left = x + middleX;
        float right = x + width;
        float top = y + timestampHeight;
        float bottom = y + height - zoomBarHeight;
        // The empty room between pieces: nothing is filmed there
        for (int i = 0; i < gapTicks.length; i++) {
            float startX = Math.max(left, x + replayTickEndToTimelineX(gapTicks[i]));
            float endX = Math.min(right, x + replayTickToTimelineX(gapTicks[i]));
            if (endX - startX >= 1) {
                drawList.addRectFilled(startX, top, endX, bottom, 0x90000000);
            }
        }
        if (cuts.isEmpty()) {
            return;
        }
        float step = ReplayUI.scaleUi(9);
        for (int i = 0; i < cuts.count(); i++) {
            float startX = Math.max(left, x + replayTickToTimelineX(cuts.from(i)));
            float endX = Math.min(right, x + replayTickEndToTimelineX(Math.min(cuts.to(i), replayServer.getTotalReplayTicks())));
            if (endX - startX < 1) {
                if (hideCutPieces && startX > left && startX < right) {
                    // Hidden: only the seam where the film jumps
                    drawList.addLine(startX, top, startX, bottom, 0x908080FF, 1);
                }
                continue;
            }
            drawList.pushClipRect(startX, top, endX, bottom, true);
            drawList.addRectFilled(startX, top, endX, bottom, 0xB0101014);
            for (float lineX = startX - (bottom - top); lineX < endX; lineX += step) {
                drawList.addLine(lineX, bottom, lineX + (bottom - top), top, 0x30FFFFFF, 1);
            }
            drawList.popClipRect();
            drawList.addLine(startX, top, startX, bottom, 0xFF8080FF, 1);
            drawList.addLine(endX, top, endX, bottom, 0xFF8080FF, 1);
        }
    }

    // ---- Cutting: like a razor in a video editor ----

    /** A tick inside the piece that was clicked in the lane, -1 when none is picked. */
    private static int selectedPieceTick = -1;
    private static boolean openPiecePopup = false;

    /** The tick the cutting is about: the piece that was clicked, otherwise the piece under the playback head. */
    private static int pieceTargetTick(ReplayServer replayServer) {
        if (selectedPieceTick >= 0 && selectedPieceTick <= replayServer.getTotalReplayTicks()) {
            return selectedPieceTick;
        }
        // Nothing is picked: the piece the film is at. Right after a piece is taken out the head is still on its way
        // out of it, and the button must not turn into "restore" under the mouse for that moment
        int head = Math.max(0, replayServer.getReplayTick());
        var cuts = replayServer.getCuts();
        if (cuts.contains(head)) {
            int after = cuts.skip(head);
            if (after > replayServer.getTotalReplayTicks()) {
                after = cuts.before(head);
            }
            if (after >= 0) {
                return after;
            }
        }
        return head;
    }

    public static boolean targetPieceIsCut() {
        ReplayServer replayServer = Flashback.getReplayServer();
        if (replayServer == null) {
            return false;
        }
        var piece = com.moulberry.flashback.project.ProjectTrim.pieceAt(replayServer, pieceTargetTick(replayServer));
        return piece != null && piece.cut();
    }

    private static void showCutResult(com.moulberry.flashback.project.ProjectTrim.Result result, String done, String nothing) {
        ReplayUI.setInfoOverlayShort(I18n.get(switch (result) {
            case DONE -> done;
            case NOTHING_LEFT -> "flashback.cut.nothing_left";
            case NOTHING -> nothing;
            case FAILED -> "flashback.cut.failed";
        }));
    }

    /** The piece that is held with the mouse: its first tick, -1 when none is. */
    private static int draggedPieceFrom = -1;
    private static float draggedPieceMouseX = 0;
    private static boolean draggedPieceMoved = false;
    private static List<com.moulberry.flashback.project.RecordingCuts> draggedPieceBefore = List.of();
    private static float draggedTicksPerPixel = 1;

    private static int gapInFrontOf(ReplayServer replayServer, List<com.moulberry.flashback.project.RecordingCuts> all,
            com.moulberry.flashback.project.ProjectTrim.Piece piece) {
        var segments = replayServer.getSegments();
        if (piece.recording() >= segments.size() || piece.recording() >= all.size()) {
            return 0;
        }
        return all.get(piece.recording()).gapAt(piece.from() - segments.get(piece.recording()).startTick());
    }

    /**
     * A piece is moved along the timeline with the mouse. To the right it first uses up the empty room up to the next
     * piece and then pushes everything after it along; to the left it goes as far as the piece in front of it.
     * What is left empty is black in the render.
     */
    private static void updatePieceDrag(ReplayServer replayServer) {
        if (draggedPieceFrom < 0) {
            return;
        }
        com.moulberry.flashback.project.ProjectTrim.Piece piece = null;
        com.moulberry.flashback.project.ProjectTrim.Piece next = null;
        for (var candidate : com.moulberry.flashback.project.ProjectTrim.pieces(replayServer)) {
            if (candidate.cut()) {
                continue;
            }
            if (piece != null) {
                next = candidate;
                break;
            }
            if (candidate.from() == draggedPieceFrom) {
                piece = candidate;
            }
        }
        if (piece == null) {
            draggedPieceFrom = -1;
            frozenDisplayTicks = -1;
            return;
        }

        if (ImGui.isMouseDown(ImGuiMouseButton.Left)) {
            float moved = mouseX - draggedPieceMouseX;
            if (!draggedPieceMoved && Math.abs(moved) > ReplayUI.scaleUi(4)) {
                draggedPieceMoved = true;
                selectedPieceTick = piece.from();
            }
            if (!draggedPieceMoved) {
                return;
            }
            int delta = Math.round(moved * draggedTicksPerPixel);
            int snap = Math.max(1, Math.round(ReplayUI.scaleUi(6) * draggedTicksPerPixel));
            int own = gapInFrontOf(replayServer, draggedPieceBefore, piece);
            int after = next == null ? 0 : gapInFrontOf(replayServer, draggedPieceBefore, next);
            int newOwn;
            int newAfter;
            if (delta >= 0) {
                if (own == 0 && delta <= snap) {
                    // Still up against the piece in front of it
                    delta = 0;
                } else if (after > 0 && Math.abs(after - delta) <= snap) {
                    // Up against the next piece
                    delta = after;
                }
                newOwn = own + delta;
                newAfter = Math.max(0, after - delta);
            } else {
                int back = Math.min(-delta, own);
                if (own - back <= snap) {
                    // Up against the piece in front of it
                    back = own;
                }
                newOwn = own - back;
                newAfter = after + back;
            }
            var changed = com.moulberry.flashback.project.ProjectTrim.withGap(replayServer, draggedPieceBefore, piece, newOwn);
            if (next != null) {
                changed = com.moulberry.flashback.project.ProjectTrim.withGap(replayServer, changed, next, newAfter);
            }
            if (!changed.equals(replayServer.getRecordingCuts())) {
                replayServer.setRecordingCuts(changed);
            }
            ImGuiHelper.drawTooltip(I18n.get("flashback.cut.move.tooltip", String.format(java.util.Locale.ROOT, "%.2f", newOwn / 20f)));
            return;
        }

        // Let go: what it is now is saved, as one step that can be undone
        draggedPieceFrom = -1;
        frozenDisplayTicks = -1;
        if (!draggedPieceMoved) {
            return;
        }
        List<com.moulberry.flashback.project.RecordingCuts> before = draggedPieceBefore;
        List<com.moulberry.flashback.project.RecordingCuts> after = replayServer.getRecordingCuts();
        if (after.equals(before)) {
            return;
        }
        if (com.moulberry.flashback.project.ProjectTrim.saveCurrent() != com.moulberry.flashback.project.ProjectTrim.Result.DONE) {
            replayServer.setRecordingCuts(before);
            ReplayUI.setInfoOverlayShort(I18n.get("flashback.cut.failed"));
            return;
        }
        upgradeToSceneWrite();
        editorScene.push(new EditorSceneHistoryEntry(
            List.of(new EditorSceneHistoryAction.SetRecordingCuts(before)),
            List.of(new EditorSceneHistoryAction.SetRecordingCuts(after)),
            I18n.get("flashback.cut.history.move")));
        editorState.markDirty();
    }

    private static final int CUT_NONE = 0;
    private static final int CUT_SPLIT = 1;
    private static final int CUT_REMOVE_OR_RESTORE = 2;
    private static final int CUT_RESTORE_ALL = 3;
    private static final int CUT_UNDO = 4;
    private static final int CUT_REDO = 5;
    private static final int CUT_CLOSE_GAPS = 6;

    /** What a button or a menu asked for. Done in the next frame of the timeline, where the history can be written. */
    private static int pendingCutAction = CUT_NONE;
    /** What the question on screen is about: taking a piece out, or putting everything back. */
    private static int confirmCutAction = CUT_NONE;
    private static int confirmCutTick = -1;
    private static int selectedBeforeConfirm = -1;
    private static boolean openCutConfirm = false;

    /** Cuts the recording through where the playback head is. */
    public static void splitAtHead() {
        pendingCutAction = CUT_SPLIT;
    }

    /** Takes the piece out of the film, after asking, or puts it back when it is out. */
    public static void removeOrRestorePiece() {
        pendingCutAction = CUT_REMOVE_OR_RESTORE;
    }

    /** After asking. */
    public static void restoreAllPieces() {
        pendingCutAction = CUT_RESTORE_ALL;
    }

    /** One change with its undo step: the cuts as they were before go into the history of the editor. */
    // The small changes that are made in many places and have no step of their own: a track's name, colour, the eye,
    // the order of the tracks and the rendered range. What the scene looked like is remembered, and when it has changed
    // and the mouse is let go, the difference becomes one step for Ctrl+Z.
    private static EditorScene looseScene = null;
    private static int looseRevision = -1;
    private static List<KeyframeTrack> looseTracks = List.of();
    private static List<EditorSceneHistoryAction.SetTrackLook> looseLooks = List.of();
    private static int looseExportStart = -1;
    private static int looseExportEnd = -1;

    private static void rememberLooseState() {
        looseScene = editorScene;
        looseRevision = editorScene.historyRevision();
        looseTracks = new ArrayList<>(editorScene.keyframeTracks);
        List<EditorSceneHistoryAction.SetTrackLook> looks = new ArrayList<>();
        for (KeyframeTrack track : looseTracks) {
            looks.add(new EditorSceneHistoryAction.SetTrackLook(0, track.enabled, track.customName, track.customColour));
        }
        looseLooks = looks;
        looseExportStart = editorScene.exportStartTicks;
        looseExportEnd = editorScene.exportEndTicks;
    }

    private static void recordLooseChanges() {
        if (editorScene == null) {
            looseScene = null;
            return;
        }
        // Another scene, or a step that was added, undone or redone: that is the new state to compare with
        if (looseScene != editorScene || looseRevision != editorScene.historyRevision()
                || looseTracks.size() != editorScene.keyframeTracks.size()) {
            if (looseScene == editorScene && !looseTracks.equals(editorScene.keyframeTracks)) {
                // Undo or redo put the tracks in other places: what was selected was selected by place
                selectedKeyframesList.clear();
                editingKeyframeTrack = -1;
                editingKeyframeTick = -1;
            }
            rememberLooseState();
            return;
        }
        if (ImGui.isAnyMouseDown()) {
            return;
        }

        List<KeyframeTrack> now = editorScene.keyframeTracks;
        List<EditorSceneHistoryAction> undo = new ArrayList<>();
        List<EditorSceneHistoryAction> redo = new ArrayList<>();
        String name = null;

        // The order: the same moves that turn the old list into the new one, and backwards for undo
        List<KeyframeTrack> order = new ArrayList<>(looseTracks);
        List<EditorSceneHistoryAction> movesBack = new ArrayList<>();
        for (int i = 0; i < now.size(); i++) {
            int from = -1;
            for (int j = i; j < order.size(); j++) {
                if (order.get(j) == now.get(i)) {
                    from = j;
                    break;
                }
            }
            if (from < 0) {
                // Not the same tracks any more: nothing to compare
                rememberLooseState();
                return;
            }
            if (from != i) {
                order.add(i, order.remove(from));
                redo.add(new EditorSceneHistoryAction.MoveTrack(from, i));
                movesBack.addFirst(new EditorSceneHistoryAction.MoveTrack(i, from));
                name = "flashback.history.track_order";
            }
        }

        for (int i = 0; i < now.size(); i++) {
            KeyframeTrack track = now.get(i);
            EditorSceneHistoryAction.SetTrackLook was = looseLooks.get(looseTracks.indexOf(track));
            boolean sameName = java.util.Objects.equals(was.customName(), track.customName);
            if (was.enabled() != track.enabled || !sameName || was.customColour() != track.customColour) {
                undo.add(new EditorSceneHistoryAction.SetTrackLook(i, was.enabled(), was.customName(), was.customColour()));
                redo.add(new EditorSceneHistoryAction.SetTrackLook(i, track.enabled, track.customName, track.customColour));
                if (name == null) {
                    name = !sameName ? "flashback.history.track_name" : was.enabled() != track.enabled
                        ? "flashback.history.track_enabled" : "flashback.history.track_colour";
                }
            }
        }
        undo.addAll(movesBack);

        if (looseExportStart != editorScene.exportStartTicks || looseExportEnd != editorScene.exportEndTicks) {
            undo.add(new EditorSceneHistoryAction.SetExportRange(looseExportStart, looseExportEnd));
            redo.add(new EditorSceneHistoryAction.SetExportRange(editorScene.exportStartTicks, editorScene.exportEndTicks));
            if (name == null) {
                name = "flashback.history.export_range";
            }
        }

        if (name != null) {
            upgradeToSceneWrite();
            editorScene.pushApplied(new EditorSceneHistoryEntry(undo, redo, I18n.get(name)));
            editorState.markDirty();
            rememberLooseState();
        }
    }

    private static void cutWithHistory(ReplayServer replayServer, java.util.function.Supplier<com.moulberry.flashback.project.ProjectTrim.Result> change,
            String done, String nothing, String name) {
        List<com.moulberry.flashback.project.RecordingCuts> before = replayServer.getRecordingCuts();
        com.moulberry.flashback.project.ProjectTrim.Result result = change.get();
        if (result == com.moulberry.flashback.project.ProjectTrim.Result.DONE) {
            upgradeToSceneWrite();
            editorScene.push(new EditorSceneHistoryEntry(
                List.of(new EditorSceneHistoryAction.SetRecordingCuts(before)),
                List.of(new EditorSceneHistoryAction.SetRecordingCuts(replayServer.getRecordingCuts())),
                I18n.get(name)));
            editorState.markDirty();
        }
        showCutResult(result, done, nothing);
    }

    private static void runPendingCutAction(ReplayServer replayServer) {
        int action = pendingCutAction;
        pendingCutAction = CUT_NONE;
        switch (action) {
            case CUT_SPLIT -> {
                selectedPieceTick = -1;
                int tick = Math.max(0, replayServer.getReplayTick());
                cutWithHistory(replayServer, () -> com.moulberry.flashback.project.ProjectTrim.splitAt(tick),
                    "flashback.cut.split.done", "flashback.cut.split.nothing", "flashback.cut.history.split");
            }
            case CUT_REMOVE_OR_RESTORE -> {
                int tick = pieceTargetTick(replayServer);
                var piece = com.moulberry.flashback.project.ProjectTrim.pieceAt(replayServer, tick);
                if (piece == null) {
                    return;
                }
                if (piece.cut()) {
                    selectedPieceTick = -1;
                    cutWithHistory(replayServer, () -> com.moulberry.flashback.project.ProjectTrim.restoreAt(tick),
                        "flashback.cut.restore.done", "flashback.cut.nothing", "flashback.cut.history.restore");
                } else {
                    // Never without asking. The piece is marked, so it is clear which one the question is about
                    selectedBeforeConfirm = selectedPieceTick;
                    selectedPieceTick = Math.max(piece.from(), Math.min(piece.to() - 1, tick));
                    confirmCutAction = CUT_REMOVE_OR_RESTORE;
                    confirmCutTick = selectedPieceTick;
                    openCutConfirm = true;
                }
            }
            case CUT_RESTORE_ALL -> {
                confirmCutAction = CUT_RESTORE_ALL;
                openCutConfirm = true;
            }
            case CUT_CLOSE_GAPS -> cutWithHistory(replayServer, com.moulberry.flashback.project.ProjectTrim::closeGaps,
                "flashback.cut.close_gaps.done", "flashback.cut.close_gaps.nothing", "flashback.cut.history.close_gaps");
            case CUT_UNDO -> {
                upgradeToSceneWrite();
                editorScene.undo(ReplayUI::setInfoOverlayShort);
                editorState.markDirty();
            }
            case CUT_REDO -> {
                upgradeToSceneWrite();
                editorScene.redo(ReplayUI::setInfoOverlayShort);
                editorState.markDirty();
            }
            default -> {}
        }
    }

    /** "Are you sure?" before a piece is taken out of the film and before everything is put back. */
    private static void renderCutConfirm(ReplayServer replayServer) {
        if (openCutConfirm) {
            openCutConfirm = false;
            ImGui.openPopup("###CutConfirm");
        }
        boolean all = confirmCutAction == CUT_RESTORE_ALL;
        String title = I18n.get(all ? "flashback.cut.confirm.restore_all.title" : "flashback.cut.confirm.remove.title") + "###CutConfirm";
        if (!ImGuiHelper.beginPopupModal(title, ImGuiWindowFlags.AlwaysAutoResize)) {
            return;
        }
        boolean close = false;
        if (all) {
            ImGui.textUnformatted(I18n.get("flashback.cut.confirm.restore_all.text1"));
            ImGui.textUnformatted(I18n.get("flashback.cut.confirm.restore_all.text2"));
        } else {
            var piece = com.moulberry.flashback.project.ProjectTrim.pieceAt(replayServer, confirmCutTick);
            if (piece == null || piece.cut()) {
                close = true;
            } else {
                var segments = replayServer.getSegments();
                String name = piece.recording() < segments.size() ? segments.get(piece.recording()).name() : "";
                int start = piece.recording() < segments.size() ? segments.get(piece.recording()).startTick() : 0;
                ImGui.textUnformatted(I18n.get("flashback.cut.confirm.remove.text1", ticksToTimestamp(piece.to() - piece.from())));
                ImGui.textUnformatted(I18n.get("flashback.cut.confirm.remove.text2", (piece.recording() + 1) + ". " + name,
                    ticksToTimestamp(piece.from() - start), ticksToTimestamp(piece.to() - start)));
                ImGui.textDisabled(I18n.get("flashback.cut.confirm.remove.text3"));
            }
        }
        ImGui.dummy(0, ReplayUI.scaleUi(4));
        if (!close && ImGui.button(I18n.get(all ? "flashback.cut.confirm.restore_all.yes" : "flashback.cut.confirm.remove.yes"))) {
            if (all) {
                selectedPieceTick = -1;
                cutWithHistory(replayServer, com.moulberry.flashback.project.ProjectTrim::restoreAll,
                    "flashback.cut.restore_all.done", "flashback.cut.nothing", "flashback.cut.history.restore_all");
            } else {
                int tick = confirmCutTick;
                selectedPieceTick = -1;
                cutWithHistory(replayServer, () -> com.moulberry.flashback.project.ProjectTrim.removeAt(tick),
                    "flashback.cut.remove.done", "flashback.cut.nothing", "flashback.cut.history.remove");
            }
            close = true;
        }
        ImGui.sameLine();
        if (ImGui.button(I18n.get("gui.cancel")) || ReplayUI.consumeCancel()) {
            if (!all) {
                selectedPieceTick = selectedBeforeConfirm;
            }
            close = true;
        }
        if (close) {
            confirmCutAction = CUT_NONE;
            ImGui.closeCurrentPopup();
        }
        ImGui.endPopup();
    }

    /** For the menu at the top and for a right click on a piece. */
    public static void renderCutMenuItems() {
        if (ImGui.menuItem(I18n.get("flashback.cut.split") + "##CutSplitItem")) {
            splitAtHead();
        }
        if (ImGui.menuItem(I18n.get(targetPieceIsCut() ? "flashback.cut.restore" : "flashback.cut.remove") + "##CutRemoveItem")) {
            removeOrRestorePiece();
        }
        ImGui.separator();
        if (ImGui.menuItem(I18n.get("flashback.cut.restore_all") + "##CutRestoreAll")) {
            restoreAllPieces();
        }
        if (ImGui.menuItem(I18n.get("flashback.cut.close_gaps") + "##CutCloseGaps")) {
            pendingCutAction = CUT_CLOSE_GAPS;
        }
        ImGui.separator();
        if (ImGui.menuItem(I18n.get("flashback.cut.undo") + "##CutUndo", "Ctrl+Z")) {
            pendingCutAction = CUT_UNDO;
        }
        if (ImGui.menuItem(I18n.get("flashback.cut.redo") + "##CutRedo", "Ctrl+Shift+Z")) {
            pendingCutAction = CUT_REDO;
        }
        ImGui.separator();
        if (ImGui.menuItem(I18n.get("flashback.cut.show_cut") + "##CutShow", "", !hideCutPieces)) {
            hideCutPieces = !hideCutPieces;
        }
        ImGui.separator();
        ImGui.textDisabled(I18n.get("flashback.cut.hint"));
    }

    /** The buttons at the left of the lane with the pieces. */
    private static void renderPieceButtons(ReplayServer replayServer, float laneY) {
        ImGui.setCursorScreenPos(x + 8, laneY + 6);
        if (ImGui.smallButton(I18n.get("flashback.cut.split") + "##CutSplit")) {
            splitAtHead();
        }
        ImGuiHelper.tooltip(I18n.get("flashback.cut.split.tooltip"));
        ImGui.sameLine();
        boolean cut = targetPieceIsCut();
        if (ImGui.smallButton(I18n.get(cut ? "flashback.cut.restore" : "flashback.cut.remove") + "##CutRemove")) {
            removeOrRestorePiece();
        }
        ImGuiHelper.tooltip(I18n.get(cut ? "flashback.cut.restore.tooltip" : "flashback.cut.remove.tooltip"));
        ImGui.sameLine();
        if (ImGui.smallButton("...##CutMore")) {
            openPiecePopup = true;
        }
        ImGuiHelper.tooltip(I18n.get("flashback.cut.more.tooltip"));

        if (openPiecePopup) {
            ImGui.openPopup("##PiecePopup");
            openPiecePopup = false;
        }
        if (ImGuiHelper.beginPopup("##PiecePopup")) {
            renderCutMenuItems();
            ImGui.endPopup();
        }
    }

    /** The hidden piece whose seam is under the mouse in the lane: a tick inside it, -1 when there is none. */
    private static int hiddenPieceAt(ReplayServer replayServer, float atX) {
        if (hiddenRanges.length == 0) {
            return -1;
        }
        for (var piece : com.moulberry.flashback.project.ProjectTrim.pieces(replayServer)) {
            if (piece.cut() && Math.abs(atX - (x + replayTickToTimelineX(piece.from()))) <= ReplayUI.scaleUi(5)) {
                return piece.from();
            }
        }
        return -1;
    }

    /** The recordings as pieces: the ones in the film in colour, the ones taken out dark. A click picks one. */
    private static void renderPieces(ReplayServer replayServer, ImDrawList drawList, float laneY, float laneHeight) {
        float left = x + middleX + 1;
        float right = x + width;
        float top = laneY + 3;
        float bottom = laneY + laneHeight - 2;
        float textHeight = ImGui.getTextLineHeight();
        float textY = top + (bottom - top - textHeight) / 2;
        float step = ReplayUI.scaleUi(7);
        String cutLabel = I18n.get("flashback.cut.label");
        var segments = replayServer.getSegments();
        boolean laneHovered = mouseY >= laneY && mouseY < laneY + laneHeight && mouseX > left && mouseX < right
            && ImGui.isWindowHovered(ImGuiHoveredFlags.RootAndChildWindows) && !ImGui.isPopupOpen("##PiecePopup");
        int headTick = Math.max(0, replayServer.getReplayTick());
        boolean hidden = hiddenRanges.length > 0;
        int hoveredSeam = laneHovered ? hiddenPieceAt(replayServer, mouseX) : -1;
        float seamHalf = ReplayUI.scaleUi(4);
        List<float[]> seams = new ArrayList<>();

        // The empty room between pieces: black, as it is in the render
        var gaps = replayServer.getGaps();
        for (int i = 0; i < gapTicks.length; i++) {
            float endX = x + replayTickToTimelineX(gapTicks[i]);
            float startX = x + replayTickEndToTimelineX(gapTicks[i]);
            if (endX <= left || startX >= right || endX - startX < 2) {
                continue;
            }
            float a = Math.max(startX, left - 8) + 1;
            float b = Math.max(a + 1, Math.min(endX, right + 8) - 1);
            drawList.addRectFilled(a, top, b, bottom, 0xFF000000, 3);
            drawList.addRect(a, top, b, bottom, 0xFF3A3A44, 3);
            String label = String.format(java.util.Locale.ROOT, "%.1f s", gapLengths[i] / 20f);
            float labelWidth = ImGuiHelper.calcTextWidth(label);
            if (b - a > labelWidth + 10) {
                drawList.addText((a + b - labelWidth) / 2, textY, 0xFF8A8A94, label);
            }
            if (laneHovered && draggedPieceFrom < 0 && mouseX >= startX && mouseX < endX) {
                ImGuiHelper.drawTooltip(I18n.get("flashback.cut.gap.tooltip"));
            }
        }

        for (var piece : com.moulberry.flashback.project.ProjectTrim.pieces(replayServer)) {
            int gapTick = com.moulberry.flashback.project.ProjectTrim.gapTickOf(replayServer, piece);
            float startX = x + replayTickToTimelineX(!piece.cut() && gaps.at(gapTick) > 0 ? Math.max(piece.from(), gapTick) : piece.from());
            float endX = x + replayTickEndToTimelineX(piece.to());
            if (hidden && piece.cut()) {
                // Hidden: a small mark on the seam, which can be clicked to get the piece back
                if (startX > left - seamHalf && startX < right + seamHalf) {
                    boolean selectedSeam = selectedPieceTick >= piece.from() && selectedPieceTick < piece.to();
                    seams.add(new float[]{startX, selectedSeam ? 1 : 0, hoveredSeam == piece.from() ? 1 : 0});
                }
                continue;
            }
            if (endX <= left || startX >= right) {
                continue;
            }
            float a = Math.max(startX, left - 8) + 1;
            float b = Math.max(a + 1, Math.min(endX, right + 8) - 1);
            boolean hovered = laneHovered && hoveredSeam < 0 && mouseX >= startX && mouseX < endX && draggedPieceFrom < 0;
            boolean selected = selectedPieceTick >= piece.from() && selectedPieceTick < piece.to();
            boolean underHead = selectedPieceTick < 0 && headTick >= piece.from() && headTick < piece.to();
            int colour = (piece.recording() & 1) == 0 ? 0x3FA9ED : 0xFFAA55;

            String label;
            int textColour;
            if (piece.cut()) {
                drawList.addRectFilled(a, top, b, bottom, hovered ? 0xFF2A2A32 : 0xFF18181C, 3);
                drawList.pushClipRect(a, top, b, bottom, true);
                for (float lineX = a - (bottom - top); lineX < b; lineX += step) {
                    drawList.addLine(lineX, bottom, lineX + (bottom - top), top, 0x40FFFFFF, 1);
                }
                drawList.popClipRect();
                drawList.addRect(a, top, b, bottom, 0xFF5A5A66, 3);
                label = cutLabel;
                textColour = 0xFFA0A0AA;
            } else {
                drawList.addRectFilled(a, top, b, bottom, colour | (hovered ? 0xB0000000 : 0x78000000), 3);
                drawList.addRect(a, top, b, bottom, colour | 0xFF000000, 3);
                label = piece.recording() < segments.size() ? (piece.recording() + 1) + ". " + segments.get(piece.recording()).name() : "";
                textColour = 0xFFFFFFFF;
            }
            if (selected) {
                drawList.addRect(a - 1, top - 1, b + 1, bottom + 1, 0xFFFFFFFF, 3, 0, 2);
            } else if (underHead) {
                drawList.addRect(a, top, b, bottom, 0xC0FFFFFF, 3);
            }
            float textX = Math.max(a, left) + 5;
            if (b - textX > 14) {
                drawList.pushClipRect(textX, top, b - 3, bottom, true);
                drawList.addText(textX, textY, textColour, label);
                drawList.popClipRect();
            }
            if (hovered) {
                ImGuiHelper.drawTooltip(I18n.get(piece.cut() ? "flashback.cut.piece.tooltip_cut" : "flashback.cut.piece.tooltip"));
            }
        }

        for (float[] seam : seams) {
            float a = seam[0] - seamHalf;
            float b = seam[0] + seamHalf;
            drawList.addRectFilled(a, top - 1, b, bottom + 1, seam[2] != 0 ? 0xFF3A3A46 : 0xFF18181C, 2);
            drawList.addLine(seam[0], top + 2, seam[0], bottom - 2, 0xFF8080FF, 2);
            drawList.addRect(a, top - 1, b, bottom + 1, seam[1] != 0 ? 0xFFFFFFFF : 0xFF8080FF, 2, 0, seam[1] != 0 ? 2 : 1);
            if (seam[2] != 0) {
                ImGuiHelper.drawTooltip(I18n.get("flashback.cut.seam.tooltip"));
            }
        }
    }

    /** In a project: a line where each recording starts, with its name. */
    private static void renderSegments(ReplayServer replayServer, ImDrawList drawList) {
        var segments = replayServer.getSegments();
        if (segments.size() < 2) {
            return;
        }
        float left = x + middleX;
        float right = x + width;
        float top = y + timestampHeight;
        float textHeight = ImGui.getTextLineHeight();
        drawList.pushClipRect(left, y, right, y + height, true);
        for (int i = 0; i < segments.size(); i++) {
            var segment = segments.get(i);
            // With empty room in front of it the recording starts after that room, and ends in front of the next room
            int gapTick = com.moulberry.flashback.project.TimelineGaps.tickOf(segment.startTick(), i, 0);
            float startX = x + replayTickToTimelineX(replayServer.getGaps().at(gapTick) > 0 ? gapTick : segment.startTick());
            float endX = x + replayTickToTimelineX(segment.endTick());
            if (endX <= left || startX >= right) {
                continue;
            }
            int colour = (i & 1) == 0 ? 0xFF3FA9ED : 0xFFFFAA55;
            drawList.addRectFilled(Math.max(startX, left), top, Math.min(endX, right), top + textHeight + 2, (colour & 0xFFFFFF) | 0x38000000);
            if (i > 0) {
                drawList.addLine(startX, top, startX, y + height, colour, 2);
            }
            float textX = Math.max(startX, left) + 5;
            if (endX - textX > 12) {
                drawList.pushClipRect(textX, top, Math.min(endX, right) - 3, top + textHeight + 2, true);
                drawList.addText(textX, top + 1, colour, (i + 1) + ". " + segment.name());
                drawList.popClipRect();
            }
        }
        drawList.popClipRect();
    }

    private static void renderSeparators(int minorsPerMajor, float x, int middleX, float minorSeparatorWidth, int errorOffset, float width, ImDrawList drawList, float y, int timestampHeight, int middleY, int minTicks, int ticksPerMinor, boolean showSubSeconds, int majorSeparatorHeight, int minorSeparatorHeight) {
        int minor = -minorsPerMajor;
        while (true) {
            float h = x + middleX + minorSeparatorWidth * minor;
            int hi = (int) (h + errorOffset);

            if (hi >= x + width - 1) {
                break;
            }

            if (minor % minorsPerMajor == 0) {
                drawList.addLine(hi, y + timestampHeight, hi, y + middleY, -1);

                int ticks = minTicks + minor* ticksPerMinor;
                String timestamp = ticksToTimestamp(ticks);
                drawList.addText(hi, y, -1, timestamp);
                if (showSubSeconds) {
                    float timestampWidth = ImGuiHelper.calcTextWidth(timestamp);
                    drawList.addText(hi+(int)Math.ceil(timestampWidth), y, 0xFF808080, "/"+(ticks % 20));
                }
            } else {
                drawList.addLine(hi, y + timestampHeight +(majorSeparatorHeight - minorSeparatorHeight), hi, y + middleY, -1);
            }

            minor += 1;
        }
    }

    private static void renderPlaybackHead(int cursorX, float x, int middleX, float width, int cursorTicks, int currentReplayTick, ImDrawList drawList, float y, int middleY, int timestampHeight, float height, int zoomBarHeight) {
        if (cursorX > middleX - 10 && cursorX < width +10) {
            int colour = -1;
            if (cursorTicks < currentReplayTick) {
                colour = 0x80FFFFFF;
            }

            int size = ReplayUI.scaleUi(5);
            drawList.addTriangleFilled(x + cursorX, y + middleY, x + cursorX - size*2, y + timestampHeight + size,
                x + cursorX + size*2, y + timestampHeight + size, colour);
            drawList.addRectFilled(x + cursorX -1, y + middleY -2, x + cursorX +1, y + height - zoomBarHeight, colour);
        }
    }

    private static void setVisibleRange(int start, int end) {
        PathEditor.visibleRangeStart = start;
        PathEditor.visibleRangeEnd = end;
    }

    /**
     * Flashback 3.0: an always visible bar above the time labels. Its handles pick the part of the replay whose
     * camera frames are shown in the 3D view. The left side says how many cameras are shown out of all of them.
     */
    private static void renderVisibleRangeRow(ImDrawList drawList, int totalTicks) {
        if (visibleRangeOwner != editorState) {
            visibleRangeOwner = editorState;
            visibleRangeDrag = 0;
            setVisibleRange(-1, -1);
        }

        float top = y - visibleRangeRowHeight;
        float left = x + middleX + 1;
        float right = x + width - 2;
        float handleWidth = ReplayUI.scaleUi(8);
        if (totalTicks <= 0 || right - left < handleWidth * 4) {
            return;
        }

        boolean popupOpen = ImGui.isPopupOpen("", ImGuiPopupFlags.AnyPopup);
        boolean hoveringRow = !popupOpen && ImGui.isWindowHovered() && mouseY >= top && mouseY < y - 1;
        boolean leftClicked = ImGui.isMouseClicked(ImGuiMouseButton.Left);

        // Drag in progress
        if (visibleRangeDrag != 0) {
            if (Math.abs(mouseX - visibleRangeClickX) > 2) {
                visibleRangeMoved = true;
            }
            if (visibleRangeMoved) {
                int tick = Math.max(0, Math.min(totalTicks, timelineXToReplayTick(mouseX - x)));
                int start = PathEditor.hasVisibleRange() ? PathEditor.visibleRangeStart : 0;
                int end = PathEditor.hasVisibleRange() ? PathEditor.visibleRangeEnd : totalTicks;
                switch (visibleRangeDrag) {
                    case 1 -> setVisibleRange(Math.min(tick, end - 1), end);
                    case 2 -> setVisibleRange(start, Math.max(tick, start + 1));
                    case 3 -> setVisibleRange(Math.min(visibleRangeAnchor, tick), Math.max(Math.max(visibleRangeAnchor, tick), Math.min(visibleRangeAnchor, tick) + 1));
                    default -> {
                        int size = end - start;
                        int newStart = Math.max(0, Math.min(totalTicks - size, tick - visibleRangeAnchor));
                        setVisibleRange(newStart, newStart + size);
                    }
                }
            }
            if (!ImGui.isMouseDown(ImGuiMouseButton.Left)) {
                visibleRangeDrag = 0;
                if (PathEditor.visibleRangeStart <= 0 && PathEditor.visibleRangeEnd >= totalTicks) {
                    setVisibleRange(-1, -1);
                }
            }
        }

        boolean active = PathEditor.hasVisibleRange();
        float startX = active ? x + replayTickToTimelineX(PathEditor.visibleRangeStart) : left;
        float endX = active ? x + replayTickToTimelineX(PathEditor.visibleRangeEnd) : right;
        boolean onScreen = endX >= left && startX <= right;
        startX = Math.max(left, Math.min(right - handleWidth * 2, startX));
        endX = Math.max(startX + handleWidth * 2, Math.min(right, endX));

        boolean overStart = hoveringRow && onScreen && mouseX >= startX - 4 && mouseX <= startX + handleWidth;
        boolean overEnd = hoveringRow && onScreen && !overStart && mouseX >= endX - handleWidth && mouseX <= endX + 4;
        boolean overBar = hoveringRow && onScreen && !overStart && !overEnd && mouseX > startX && mouseX < endX;
        boolean overTrack = hoveringRow && mouseX >= left && mouseX <= right;

        if (overTrack && visibleRangeDrag == 0) {
            if (leftClicked) {
                int tick = Math.max(0, Math.min(totalTicks, timelineXToReplayTick(mouseX - x)));
                visibleRangeClickX = mouseX;
                visibleRangeMoved = false;
                if (overStart) {
                    visibleRangeDrag = 1;
                } else if (overEnd) {
                    visibleRangeDrag = 2;
                } else if (active && overBar) {
                    visibleRangeDrag = 4;
                    visibleRangeAnchor = tick - PathEditor.visibleRangeStart;
                } else {
                    visibleRangeDrag = 3;
                    visibleRangeAnchor = tick;
                }
            } else if (active && ImGui.isMouseClicked(ImGuiMouseButton.Right)) {
                setVisibleRange(-1, -1);
            }
        }

        // Count the cameras
        int shown = 0;
        int total = 0;
        for (KeyframeTrack track : editorScene.keyframeTracks) {
            if (!track.enabled || (track.keyframeType != CameraKeyframeType.INSTANCE && track.keyframeType != TrackEntityKeyframeType.INSTANCE)) {
                continue;
            }
            for (int tick : track.keyframesByTick.keySet()) {
                total += 1;
                if (PathEditor.isTickInVisibleRange(tick)) {
                    shown += 1;
                }
            }
        }

        // Bar
        int blue = active ? 0xFFFF9020 : 0xFFB07040;
        float barTop = top + 2;
        float barBottom = y - 3;
        float rounding = ReplayUI.scaleUi(3);
        drawList.addRectFilled(left, barTop, right, barBottom, 0xFF303030, rounding);
        if (onScreen) {
            drawList.addRectFilled(startX, barTop, endX, barBottom, (blue & 0xFFFFFF) | (overBar || visibleRangeDrag == 4 ? 0x90000000 : 0x60000000), rounding);
            for (int side = 0; side < 2; side++) {
                float handleX = side == 0 ? startX : endX - handleWidth;
                boolean lit = side == 0 ? overStart || visibleRangeDrag == 1 : overEnd || visibleRangeDrag == 2;
                drawList.addRectFilled(handleX, barTop, handleX + handleWidth, barBottom, lit ? 0xFFFFFFFF : blue, rounding);
                float gripX = handleX + handleWidth / 2f;
                drawList.addLine(gripX, barTop + 4, gripX, barBottom - 4, lit ? 0xFF303030 : 0xFFFFFFFF, 2);
            }
            String barText = active
                ? ticksToTimestamp(PathEditor.visibleRangeStart) + " - " + ticksToTimestamp(PathEditor.visibleRangeEnd)
                : I18n.get("flashback.visible_range.all");
            float textWidth = ImGuiHelper.calcTextWidth(barText);
            if (textWidth + handleWidth * 2 + 8 < endX - startX) {
                drawList.addText((startX + endX - textWidth) / 2f, top + (visibleRangeRowHeight - 1 - ImGui.getTextLineHeight()) / 2f, -1, barText);
            }
        }
        drawList.addLine(x, y - 1, x + width - 2, y - 1, 0x60FFFFFF);

        // Label on the left, with a button that shows everything again
        float textY = top + (visibleRangeRowHeight - 1 - ImGui.getTextLineHeight()) / 2f;
        drawList.addText(x + 8, textY, active ? 0xFFFFB060 : 0xFFC0C0C0, I18n.get("flashback.visible_range.count", shown, total));
        if (active) {
            float size = ReplayUI.scaleUi(5);
            float crossX = x + middleX - ReplayUI.scaleUi(14);
            float crossY = (barTop + barBottom) / 2f;
            boolean overCross = hoveringRow && Math.abs(mouseX - crossX) <= size * 2;
            int colour = overCross ? 0xFFFFFFFF : 0xFFC0C0C0;
            drawList.addLine(crossX - size, crossY - size, crossX + size, crossY + size, colour, 2);
            drawList.addLine(crossX - size, crossY + size, crossX + size, crossY - size, colour, 2);
            if (overCross) {
                ImGui.setTooltip(I18n.get("flashback.visible_range.clear"));
                if (leftClicked) {
                    setVisibleRange(-1, -1);
                }
            }
        }

        if (overStart || overEnd || visibleRangeDrag == 1 || visibleRangeDrag == 2) {
            ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
        }
        if (overTrack && visibleRangeDrag == 0) {
            ImGui.setTooltip(I18n.get(active ? "flashback.visible_range.edit_hint" : "flashback.visible_range.create_hint"));
        }
    }

    private static int replayTickToTimelineX(int tick) {
        return timelineOffset + (int) ((tickToDisplay(tick) - minTicks) / availableTicks * timelineWidth);
    }

    // ---- Hidden cut pieces: the timeline counts in ticks of the film, the replay in its own ticks ----

    /** Whether what is cut out is hidden, so the pieces around it close up. */
    private static boolean hideCutPieces = true;
    /** What is hidden on the timeline in this frame: from, to, from, to, ... in ticks of the replay. */
    private static int[] hiddenRanges = new int[0];

    /** The empty room between the pieces in this frame: the tick of the replay it is in front of, and how long it is. */
    private static int[] gapTicks = new int[0];
    private static int[] gapLengths = new int[0];
    /** The length of the timeline as it is shown, and the same kept still while a piece is moved with the mouse. */
    private static int shownDisplayTicks = 1;
    private static int frozenDisplayTicks = -1;

    /** @return the length of the timeline as it is shown */
    private static int updateHiddenRanges(ReplayServer replayServer, int totalTicks) {
        var cuts = replayServer.getCuts();
        var gaps = replayServer.getGaps();
        int[] ticks = new int[gaps.count()];
        int[] lengths = new int[gaps.count()];
        int room = 0;
        for (int i = 0; i < ticks.length; i++) {
            ticks[i] = Math.min(totalTicks, gaps.tick(i));
            lengths[i] = gaps.length(i);
            room += lengths[i];
        }
        gapTicks = ticks;
        gapLengths = lengths;
        totalTicks += room;
        if (!hideCutPieces || cuts.isEmpty()) {
            hiddenRanges = new int[0];
            return totalTicks;
        }
        int[] ranges = new int[cuts.count() * 2];
        int hidden = 0;
        for (int i = 0; i < cuts.count(); i++) {
            ranges[i * 2] = Math.min(totalTicks - room, cuts.from(i));
            ranges[i * 2 + 1] = Math.min(totalTicks - room, cuts.to(i));
            hidden += ranges[i * 2 + 1] - ranges[i * 2];
        }
        hiddenRanges = ranges;
        return Math.max(1, totalTicks - hidden);
    }

    /** Where a tick of the replay is on the timeline as it is shown. Everything inside a hidden piece is at its seam. */
    private static int tickToDisplay(int tick) {
        int removed = 0;
        for (int i = 0; i < hiddenRanges.length; i += 2) {
            if (tick >= hiddenRanges[i + 1]) {
                removed += hiddenRanges[i + 1] - hiddenRanges[i];
            } else {
                if (tick > hiddenRanges[i]) {
                    removed += tick - hiddenRanges[i];
                }
                break;
            }
        }
        int added = 0;
        for (int i = 0; i < gapTicks.length && gapTicks[i] <= tick; i++) {
            added += gapLengths[i];
        }
        return tick - removed + added;
    }

    /** Where something that ends with this tick ends on the timeline: in front of the empty room that may follow. */
    private static int tickEndToDisplay(int tick) {
        int display = tickToDisplay(tick);
        for (int i = 0; i < gapTicks.length; i++) {
            if (gapTicks[i] == tick) {
                display -= gapLengths[i];
            }
        }
        return display;
    }

    /**
     * The tick of the replay that is shown at this place of the timeline: at a seam the first one after it, in the
     * empty room between two pieces the first one of the piece that follows.
     */
    private static int displayToTick(int display) {
        int shift = 0;
        int hidden = 0;
        int gap = 0;
        while (hidden < hiddenRanges.length || gap < gapTicks.length) {
            if (gap >= gapTicks.length || (hidden < hiddenRanges.length && hiddenRanges[hidden] < gapTicks[gap])) {
                if (display < hiddenRanges[hidden] + shift) {
                    break;
                }
                shift -= hiddenRanges[hidden + 1] - hiddenRanges[hidden];
                hidden += 2;
            } else {
                if (display < gapTicks[gap] + shift) {
                    break;
                }
                if (display < gapTicks[gap] + shift + gapLengths[gap]) {
                    return gapTicks[gap];
                }
                shift += gapLengths[gap];
                gap += 1;
            }
        }
        return display - shift;
    }

    /** The empty room that is at this place of the timeline: its index, -1 when there is a piece. */
    private static int gapIndexAt(int display) {
        for (int i = 0; i < gapTicks.length; i++) {
            int end = tickToDisplay(gapTicks[i]);
            if (display >= end - gapLengths[i] && display < end) {
                return i;
            }
        }
        return -1;
    }

    private static int timelineXToDisplay(float x) {
        float relativeX = x - timelineOffset;
        float amount = Math.max(0, Math.min(1, relativeX/timelineWidth));
        return minTicks + Math.round(amount * availableTicks);
    }

    private static int replayTickEndToTimelineX(int tick) {
        return timelineOffset + (int) ((tickEndToDisplay(tick) - minTicks) / availableTicks * timelineWidth);
    }

    /** The playback head goes where the mouse is: into the empty room between two pieces when it is over one. */
    private static void seekToMouse(ReplayServer replayServer, int desiredTick, boolean snapped) {
        int display = timelineXToDisplay(mouseX - x);
        int gap = snapped ? -1 : gapIndexAt(display);
        if (gap >= 0) {
            replayServer.goToGap(gapTicks[gap], display - (tickToDisplay(gapTicks[gap]) - gapLengths[gap]));
        } else {
            replayServer.goToReplayTick(desiredTick);
        }
    }

    /** The film is in the empty room between two pieces: the picture is black there. */
    public static boolean filmIsInGap() {
        ReplayServer replayServer = Flashback.getReplayServer();
        return replayServer != null && Flashback.EXPORT_JOB == null && replayServer.getGapTick() >= 0;
    }

    private static int firstShownTick() {
        return displayToTick(Math.max(0, minTicks - 10)) - 10;
    }

    private static int lastShownTick() {
        return displayToTick((int) (minTicks + availableTicks) + 10) + 10;
    }

    /** With the cut pieces hidden, a step with the arrow keys does not end inside one. */
    private static int outOfHiddenCut(ReplayServer replayServer, int tick, boolean forwards) {
        var cuts = replayServer.getCuts();
        if (!hideCutPieces || !cuts.contains(tick)) {
            return tick;
        }
        if (forwards) {
            int after = cuts.skip(tick);
            if (after <= replayServer.getTotalReplayTicks()) {
                return after;
            }
        }
        int before = cuts.before(tick);
        return before >= 0 ? before : tick;
    }

    private static int timelineXToReplayTick(float x) {
        float relativeX = x - timelineOffset;
        float amount = Math.max(0, Math.min(1, relativeX/timelineWidth));
        int numTicks = Math.round(amount * availableTicks);
        return displayToTick(minTicks + numTicks);
    }

    private static int timelineDeltaToReplayTickDelta(float x) {
        return Math.round(x / timelineWidth * availableTicks);
    }

    private static String ticksToTimestamp(int ticks) {
        int seconds = ticks/20;
        int minutes = seconds/60;
        int hours = minutes/60;

        if (hours == 0) {
            return String.format("%02d:%02d", minutes, seconds % 60);
        } else {
            return String.format("%02d:%02d:%02d", hours, minutes % 60, seconds % 60);
        }
    }

}
