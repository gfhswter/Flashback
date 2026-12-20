package com.moulberry.flashback.editor.ui.windows;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.moulberry.flashback.editor.keybinds.Keybinds;
import com.moulberry.flashback.editor.ui.DualCamera;
import com.moulberry.flashback.editor.ui.ReplayUI;
import imgui.moulberry90.ImDrawList;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.flag.ImGuiDir;
import imgui.moulberry90.flag.ImGuiWindowFlags;
import imgui.moulberry90.type.ImInt;
import net.minecraft.client.resources.language.I18n;

/**
 * Flashback 3.0: the "Render" window. Shows what the render camera (the keyframed, exported camera) sees, next to
 * the free camera view. It is a normal ImGui window: drag its tab out to detach it, or use the detach button.
 */
public class RenderCameraWindow {

    public static final String WINDOW_ID = "###FlashbackRenderCamera";

    /** Set by ReplayUI when imgui.ini has never seen this window, so we dock it next to the free view once. */
    public static boolean needsDockSetup = false;

    private static boolean visibleLastFrame = false;
    private static int lastDockId = 0;
    private static int requestDock = -1; // -1 = nothing, 0 = undock, >0 = dock into that node

    public static boolean isVisible() {
        return visibleLastFrame;
    }

    /**
     * Splits the central (free camera) node and docks the render window on its right, like Blender's two viewports.
     */
    public static void setupDock(int mainDock) {
        if (!needsDockSetup) {
            return;
        }
        needsDockSetup = false;

        var centralNode = imgui.moulberry90.internal.ImGui.dockBuilderGetCentralNode(mainDock);
        if (centralNode == null) {
            return;
        }

        ImInt rightId = new ImInt();
        ImInt leftId = new ImInt();
        imgui.moulberry90.internal.ImGui.dockBuilderSplitNode(centralNode.getID(), ImGuiDir.Right, 0.5f, rightId, leftId);
        imgui.moulberry90.internal.ImGui.dockBuilderDockWindow(WINDOW_ID, rightId.get());
        imgui.moulberry90.internal.ImGui.dockBuilderFinish(mainDock);
        lastDockId = rightId.get();
    }

    public static void render() {
        if (requestDock == 0) {
            ImGui.setNextWindowDockID(0);
            ImGui.setNextWindowSize(ReplayUI.scaleUi(640), ReplayUI.scaleUi(420));
            ImGui.setNextWindowPos(ImGui.getMainViewport().getCenterX(), ImGui.getMainViewport().getCenterY(),
                imgui.moulberry90.flag.ImGuiCond.Always, 0.5f, 0.5f);
        } else if (requestDock > 0) {
            ImGui.setNextWindowDockID(requestDock);
        }
        requestDock = -1;

        String title = I18n.get("flashback.dual_camera.render_window") + WINDOW_ID;
        boolean visible = ImGui.begin(title, ImGuiWindowFlags.NoScrollbar | ImGuiWindowFlags.NoScrollWithMouse);
        visibleLastFrame = visible && !ImGui.isWindowCollapsed();

        if (visible) {
            boolean docked = ImGui.isWindowDocked();
            if (docked) {
                lastDockId = ImGui.getWindowDockID();
            }
            renderContents(docked);
        }
        ImGui.end();
    }

    private static void renderContents(boolean docked) {
        // Toolbar
        if (ImGui.checkbox(I18n.get("flashback.dual_camera.enabled") + "##DualCameraEnabled", DualCamera.enabled)) {
            DualCamera.enabled = !DualCamera.enabled;
        }
        ImGui.sameLine();
        if (!DualCamera.enabled) ImGui.beginDisabled();
        if (ImGui.checkbox(I18n.get("flashback.dual_camera.live_preview") + "##DualCameraLive", DualCamera.livePreview)) {
            DualCamera.livePreview = !DualCamera.livePreview;
        }
        ImGui.sameLine();
        if (ImGui.button(" " + I18n.get("flashback.dual_camera.sync") + "##SyncFreeToRender")) {
            DualCamera.syncFreeCameraToRenderCamera();
        }
        if (!DualCamera.enabled) ImGui.endDisabled();
        ImGuiHelperTooltip(I18n.get("flashback.dual_camera.sync_tooltip"));
        ImGui.sameLine();
        if (docked) {
            if (ImGui.button(I18n.get("flashback.dual_camera.detach") + "##DetachRender")) {
                requestDock = 0;
            }
        } else if (lastDockId != 0) {
            if (ImGui.button(I18n.get("flashback.dual_camera.attach") + "##AttachRender")) {
                requestDock = lastDockId;
            }
        }

        if (ImGui.checkbox(I18n.get("flashback.path_editor.enabled") + "##PathEditorEnabled", com.moulberry.flashback.editor.ui.PathEditor.enabled)) {
            com.moulberry.flashback.editor.ui.PathEditor.enabled = !com.moulberry.flashback.editor.ui.PathEditor.enabled;
        }
        ImGui.sameLine();
        ImGui.textDisabled("(?)");
        ImGuiHelperTooltip(I18n.get("flashback.path_editor.help"));

        // 9:16 (TikTok) preview: switches the replay to the 9:16 aspect ratio, which the export uses too
        com.moulberry.flashback.state.EditorState editorState = com.moulberry.flashback.state.EditorStateManager.getCurrent();
        if (editorState != null) {
            var visuals = editorState.replayVisuals;
            boolean vertical = visuals.sizing == com.moulberry.flashback.combo_options.Sizing.CHANGE_ASPECT_RATIO
                && visuals.changeAspectRatio == com.moulberry.flashback.combo_options.AspectRatio.ASPECT_9_16;
            ImGui.sameLine();
            if (ImGui.checkbox(I18n.get("flashback.dual_camera.vertical") + "##Vertical916", vertical)) {
                if (vertical) {
                    visuals.sizing = com.moulberry.flashback.combo_options.Sizing.KEEP_ASPECT_RATIO;
                } else {
                    visuals.sizing = com.moulberry.flashback.combo_options.Sizing.CHANGE_ASPECT_RATIO;
                    visuals.changeAspectRatio = com.moulberry.flashback.combo_options.AspectRatio.ASPECT_9_16;
                }
                editorState.markDirty();
            }
            ImGuiHelperTooltip(I18n.get("flashback.dual_camera.vertical_tooltip"));
        }

        // Leave room at the bottom for the quick keyframe editor
        float quickEditorHeight = ImGui.getFrameHeightWithSpacing() * 3 + ImGui.getStyle().getItemSpacingY() * 2;
        float availableX = ImGui.getContentRegionAvailX();
        float availableY = Math.max(1, ImGui.getContentRegionAvailY() - quickEditorHeight);

        float startX = ImGui.getCursorScreenPosX();
        float startY = ImGui.getCursorScreenPosY();

        ImDrawList drawList = ImGui.getWindowDrawList();
        drawList.addRectFilled(startX, startY, startX + availableX, startY + availableY, 0xFF101010);

        RenderTarget renderTarget = DualCamera.getRenderTarget();
        GpuTextureView view = renderTarget == null ? null : renderTarget.getColorTextureView();

        if (DualCamera.enabled && DualCamera.livePreview && view != null && !view.isClosed()) {
            // Keep the free view's aspect ratio (the render target has the same size), letterbox the rest
            float targetAspect = (float) renderTarget.width / Math.max(1, renderTarget.height);
            float aspect = targetAspect;
            // With a changed aspect ratio (e.g. 9:16) show only the part that ends up in the video
            float u0 = 0, u1 = 1, v0 = 1, v1 = 0;
            if (editorState != null && editorState.replayVisuals.sizing == com.moulberry.flashback.combo_options.Sizing.CHANGE_ASPECT_RATIO) {
                aspect = editorState.replayVisuals.changeAspectRatio.aspectRatio();
                if (aspect < targetAspect) {
                    float keep = aspect / targetAspect;
                    u0 = (1 - keep) / 2;
                    u1 = 1 - u0;
                } else if (aspect > targetAspect) {
                    float keep = targetAspect / aspect;
                    v1 = (1 - keep) / 2;
                    v0 = 1 - v1;
                }
            }
            float imageWidth = availableX;
            float imageHeight = imageWidth / aspect;
            if (imageHeight > availableY) {
                imageHeight = availableY;
                imageWidth = imageHeight * aspect;
            }
            float imageX = startX + (availableX - imageWidth) / 2;
            float imageY = startY + (availableY - imageHeight) / 2;

            long textureId = ReplayUI.imguiRenderer.getTextureId(view);
            // Render targets are stored bottom-up, flip V
            drawList.addImage(textureId, imageX, imageY, imageX + imageWidth, imageY + imageHeight, u0, v0, u1, v1);
            if (TimelineWindow.filmIsInGap()) {
                // The empty room between two pieces of the film: black, as in the render
                drawList.addRectFilled(imageX, imageY, imageX + imageWidth, imageY + imageHeight, 0xFF000000);
            }
            drawList.addRect(imageX, imageY, imageX + imageWidth, imageY + imageHeight, 0xFF2090FF, 0, 0, 2);
        } else {
            String message;
            if (!DualCamera.enabled) {
                message = I18n.get("flashback.dual_camera.disabled_hint");
            } else if (!DualCamera.livePreview) {
                message = I18n.get("flashback.dual_camera.preview_off_hint");
            } else {
                message = I18n.get("flashback.dual_camera.no_keyframes_hint", Keybinds.QUICK_KEYFRAME.longKeyIdentifier());
            }
            ImGui.setCursorScreenPos(startX + ImGui.getStyle().getWindowPaddingX(), startY + ImGui.getStyle().getWindowPaddingY());
            ImGui.pushTextWrapPos(ImGui.getCursorPosX() + availableX - ImGui.getStyle().getWindowPaddingX() * 2);
            ImGui.textWrapped(message);
            ImGui.popTextWrapPos();
        }

        ImGui.setCursorScreenPos(startX, startY + availableY + ImGui.getStyle().getItemSpacingY());
        ImGui.separator();
        TimelineWindow.renderQuickEditor();
    }

    private static void ImGuiHelperTooltip(String text) {
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(text);
        }
    }

}
