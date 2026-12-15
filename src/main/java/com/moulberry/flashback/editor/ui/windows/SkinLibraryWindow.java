package com.moulberry.flashback.editor.ui.windows;

import com.moulberry.flashback.FilePlayerSkin;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.exporting.AsyncFileDialogs;
import com.moulberry.flashback.skins.SkinDisguises;
import com.moulberry.flashback.skins.SkinLibrary;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import imgui.moulberry90.ImDrawList;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.ImGuiViewport;
import imgui.moulberry90.flag.ImGuiCol;
import imgui.moulberry90.flag.ImGuiCond;
import imgui.moulberry90.flag.ImGuiWindowFlags;
import imgui.moulberry90.type.ImBoolean;
import imgui.moulberry90.type.ImString;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.util.Util;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Flashback 3.0: grid of skins (head icon + name) that can be put on the selected player or mob
 */
public class SkinLibraryWindow {

    private static final String ALL = "";

    private static @Nullable UUID target = null;
    private static String category = ALL;
    private static final ImString search = ImGuiHelper.createResizableImString("");
    private static final ImString playerName = ImGuiHelper.createResizableImString("");
    private static String status = null;
    private static boolean statusIsError = false;
    private static boolean downloading = false;

    public static void openFor(Entity entity) {
        target = entity.getUUID();
        WindowType.SKIN_LIBRARY.setOpen(true);
        SkinLibrary.reload();
    }

    public static void render(ImBoolean open, boolean newlyOpened) {
        if (newlyOpened) {
            ImGuiViewport viewport = ImGui.getMainViewport();
            ImGui.setNextWindowPos(viewport.getCenterX(), viewport.getCenterY(), ImGuiCond.Appearing, 0.5f, 0.5f);
        }
        ImGui.setNextWindowSize(ReplayUI.scaleUi(600), ReplayUI.scaleUi(480), ImGuiCond.FirstUseEver);
        ImGui.setNextWindowSizeConstraints(ReplayUI.scaleUi(300), ReplayUI.scaleUi(250), 5000, 5000);

        String title = I18n.get("flashback.skin_library");
        if (ImGui.begin(title + "###SkinLibrary", open, ImGuiWindowFlags.NoFocusOnAppearing)) {
            EditorState editorState = EditorStateManager.getCurrent();
            Entity targetEntity = findTarget();

            renderTargetLine(targetEntity, editorState);
            renderAddRow();
            renderCategories();

            ImGui.separator();

            float footerHeight = ImGui.getFrameHeightWithSpacing() + ImGui.getStyle().getItemSpacingY();
            if (ImGui.beginChild("##SkinGrid", 0, -footerHeight)) {
                renderGrid(targetEntity, editorState);
            }
            ImGui.endChild();

            ImGui.separator();
            renderFooter(targetEntity, editorState);
        }
        ImGui.end();
    }

    private static @Nullable Entity findTarget() {
        if (target == null || Minecraft.getInstance().level == null) {
            return null;
        }
        return Minecraft.getInstance().level.getEntities().get(target);
    }

    private static void renderTargetLine(@Nullable Entity targetEntity, @Nullable EditorState editorState) {
        if (targetEntity == null) {
            ImGui.textWrapped(I18n.get("flashback.skin_library.no_target"));
            return;
        }

        String kind = targetEntity instanceof Player ? I18n.get("flashback.skin_library.player") : I18n.get("flashback.skin_library.mob");
        ImGui.textUnformatted(I18n.get("flashback.skin_library.target", targetEntity.getName().getString(), kind));

        if (editorState != null && editorState.skinOverrideFromFile.get(targetEntity.getUUID()) instanceof FilePlayerSkin current) {
            ImGui.sameLine();
            ImGui.textDisabled(I18n.get("flashback.skin_library.current", nameOf(current)));
        }
    }

    private static void renderAddRow() {
        String searchHint = I18n.get("flashback.skin_library.search");
        float buttonsWidth = ImGuiHelper.calcTextWidth(I18n.get("flashback.skin_library.add_png")) + ImGuiHelper.calcTextWidth(I18n.get("flashback.skin_library.open_folder"))
            + ImGui.getStyle().getFramePaddingX() * 4 + ImGui.getStyle().getItemSpacingX() * 2;
        ImGui.setNextItemWidth(Math.max(ReplayUI.scaleUi(100), ImGui.getContentRegionAvailX() - buttonsWidth));
        ImGui.inputTextWithHint("##SkinSearch", searchHint, search);

        ImGui.sameLine();
        if (ImGui.button(I18n.get("flashback.skin_library.add_png"))) {
            Path gameDir = Minecraft.getInstance().gameDirectory.toPath();
            AsyncFileDialogs.openFileDialog(gameDir.toString(), "Skin", "png").thenAccept(pathStr -> {
                if (pathStr == null) return;
                Minecraft.getInstance().execute(() -> {
                    try {
                        Path added = SkinLibrary.addFromFile(Path.of(pathStr));
                        category = SkinLibrary.OWN_CATEGORY;
                        setStatus(I18n.get("flashback.skin_library.added", nameOf(added)), false);
                    } catch (Exception e) {
                        setStatus(I18n.get("flashback.skin_library.add_failed", e.getMessage()), true);
                    }
                });
            });
        }
        ImGui.sameLine();
        if (ImGui.button(I18n.get("flashback.skin_library.open_folder"))) {
            try {
                Files.createDirectories(SkinLibrary.getFolder());
            } catch (Exception ignored) {}
            Util.getPlatform().openPath(SkinLibrary.getFolder());
        }

        String nameHint = I18n.get("flashback.skin_library.player_name");
        String downloadLabel = I18n.get("flashback.skin_library.download");
        ImGui.setNextItemWidth(ReplayUI.scaleUi(180));
        boolean enter = ImGui.inputTextWithHint("##SkinPlayerName", nameHint, playerName, imgui.moulberry90.flag.ImGuiInputTextFlags.EnterReturnsTrue);
        ImGui.sameLine();
        if (downloading) ImGui.beginDisabled();
        if ((ImGui.button(downloadLabel) || enter) && !downloading && !ImGuiHelper.getString(playerName).isBlank()) {
            String name = ImGuiHelper.getString(playerName).trim();
            downloading = true;
            setStatus(I18n.get("flashback.skin_library.downloading", name), false);
            SkinLibrary.addFromPlayerName(name).whenComplete((path, error) -> Minecraft.getInstance().execute(() -> {
                downloading = false;
                if (error != null) {
                    Throwable cause = error.getCause() != null ? error.getCause() : error;
                    setStatus(I18n.get("flashback.skin_library.add_failed", cause.getMessage()), true);
                } else {
                    SkinLibrary.reload();
                    category = SkinLibrary.OWN_CATEGORY;
                    playerName.set("");
                    setStatus(I18n.get("flashback.skin_library.added", nameOf(path)), false);
                }
            }));
        }
        if (downloading) ImGui.endDisabled();
        ImGui.sameLine();
        if (ImGui.button(I18n.get("flashback.skin_library.refresh"))) {
            SkinLibrary.reload();
        }
    }

    private static void renderCategories() {
        List<String> categories = new ArrayList<>();
        categories.add(ALL);
        categories.addAll(SkinLibrary.getCategories());

        float maxX = ImGui.getCursorScreenPosX() + ImGui.getContentRegionAvailX();
        boolean first = true;
        for (String cat : categories) {
            String label = cat.equals(ALL) ? I18n.get("flashback.skin_library.all") : cat;
            float width = ImGuiHelper.calcTextWidth(label) + ImGui.getStyle().getFramePaddingX() * 2;
            if (!first) {
                float nextX = ImGui.getItemRectMaxX() + ImGui.getStyle().getItemSpacingX();
                if (nextX + width < maxX) {
                    ImGui.sameLine();
                }
            }
            first = false;

            boolean selected = cat.equals(category);
            if (selected) {
                ImGui.pushStyleColor(ImGuiCol.Button, ImGui.getColorU32(ImGuiCol.ButtonActive));
            }
            if (ImGui.button(label + "##Category" + cat)) {
                category = cat;
            }
            if (selected) {
                ImGui.popStyleColor();
            }
        }
    }

    private static void renderGrid(@Nullable Entity targetEntity, @Nullable EditorState editorState) {
        List<SkinLibrary.Entry> entries = SkinLibrary.getEntries();
        if (entries.isEmpty()) {
            ImGui.textWrapped(I18n.get("flashback.skin_library.empty", SkinLibrary.getFolder().toString()));
            return;
        }

        String searchLower = ImGuiHelper.getString(search).trim().toLowerCase(Locale.ROOT);
        List<SkinLibrary.Entry> visible = new ArrayList<>();
        for (SkinLibrary.Entry entry : entries) {
            if ((category.equals(ALL) || entry.category.equals(category)) && entry.matches(searchLower)) {
                visible.add(entry);
            }
        }
        if (visible.isEmpty()) {
            ImGui.textDisabled(I18n.get("flashback.skin_library.nothing_found"));
            return;
        }

        Path currentPath = null;
        if (targetEntity != null && editorState != null && editorState.skinOverrideFromFile.get(targetEntity.getUUID()) instanceof FilePlayerSkin current) {
            currentPath = pathOf(current);
        }

        float cardWidth = ReplayUI.scaleUi(92);
        float cardHeight = ReplayUI.scaleUi(92);
        float headSize = ReplayUI.scaleUi(52);
        float spacing = ImGui.getStyle().getItemSpacingX();
        int columns = Math.max(1, (int) ((ImGui.getContentRegionAvailX() + spacing) / (cardWidth + spacing)));

        // Only load the heads that are on screen (a few per frame)
        float scrollY = ImGui.getScrollY();
        float windowHeight = ImGui.getWindowHeight();
        float rowHeight = cardHeight + ImGui.getStyle().getItemSpacingY();
        int firstRow = Math.max(0, (int) (scrollY / rowHeight) - 1);
        int lastRow = (int) ((scrollY + windowHeight) / rowHeight) + 1;
        int from = Math.min(visible.size(), firstRow * columns);
        int to = Math.min(visible.size(), (lastRow + 1) * columns);
        SkinLibrary.loadHeads(visible.subList(from, to), 6);

        ImDrawList drawList = ImGui.getWindowDrawList();
        int textColour = ImGui.getColorU32(ImGuiCol.Text);
        int dimColour = ImGui.getColorU32(ImGuiCol.TextDisabled);
        int borderColour = ImGui.getColorU32(ImGuiCol.Border);
        int selectedColour = ImGui.getColorU32(ImGuiCol.CheckMark);

        for (int i = 0; i < visible.size(); i++) {
            SkinLibrary.Entry entry = visible.get(i);
            if (i % columns != 0) {
                ImGui.sameLine();
            }

            boolean isCurrent = entry.path.equals(currentPath);
            ImGui.pushID(i);
            boolean clicked = ImGui.selectable("##SkinCard", isCurrent, 0, cardWidth, cardHeight);
            boolean hovered = ImGui.isItemHovered();
            ImGui.popID();

            float x0 = ImGui.getItemRectMinX();
            float y0 = ImGui.getItemRectMinY();
            float x1 = ImGui.getItemRectMaxX();
            float y1 = ImGui.getItemRectMaxY();
            drawList.addRect(x0, y0, x1, y1, isCurrent ? selectedColour : borderColour, ReplayUI.scaleUi(4), 0, isCurrent ? 2 : 1);

            float headX = x0 + (cardWidth - headSize) / 2f;
            float headY = y0 + ReplayUI.scaleUi(6);
            long textureId = entry.getHeadTextureId();
            if (textureId != 0) {
                drawList.addImage(textureId, headX, headY, headX + headSize, headY + headSize);
            } else {
                drawList.addRect(headX, headY, headX + headSize, headY + headSize, dimColour);
            }

            String name = fitText(entry.name, cardWidth - ReplayUI.scaleUi(8));
            float nameWidth = ImGuiHelper.calcTextWidth(name);
            drawList.addText(x0 + (cardWidth - nameWidth) / 2f, headY + headSize + ReplayUI.scaleUi(4), textColour, name);

            if (hovered) {
                ImGuiHelper.tooltip(entry.name + "\n" + entry.category);
            }

            if (clicked) {
                applySkin(targetEntity, editorState, entry);
            }
        }
    }

    private static void renderFooter(@Nullable Entity targetEntity, @Nullable EditorState editorState) {
        if (status != null) {
            if (statusIsError) {
                ImGui.textColored(0xFF5555FF, status);
            } else {
                ImGui.textUnformatted(status);
            }
        } else {
            ImGui.textDisabled(I18n.get("flashback.skin_library.hint"));
        }

        if (targetEntity != null && editorState != null && editorState.skinOverrideFromFile.containsKey(targetEntity.getUUID())) {
            String reset = I18n.get("flashback.reset_skin");
            float width = ImGuiHelper.calcTextWidth(reset) + ImGui.getStyle().getFramePaddingX() * 2;
            ImGui.sameLine(Math.max(ImGui.getCursorPosX(), ImGui.getWindowContentRegionMaxX() - width));
            if (ImGui.button(reset + "##ResetSkinLibrary")) {
                editorState.skinOverrideFromFile.remove(targetEntity.getUUID());
                editorState.skinOverride.remove(targetEntity.getUUID());
                editorState.markDirty();
                setStatus(null, false);
            }
        }
    }

    private static void applySkin(@Nullable Entity targetEntity, @Nullable EditorState editorState, SkinLibrary.Entry entry) {
        if (targetEntity == null || editorState == null) {
            setStatus(I18n.get("flashback.skin_library.no_target"), true);
            return;
        }
        if (!(targetEntity instanceof Player) && !SkinDisguises.canDisguise(targetEntity)) {
            setStatus(I18n.get("flashback.skin_library.cant_apply"), true);
            return;
        }
        editorState.skinOverride.remove(targetEntity.getUUID());
        editorState.skinOverrideFromFile.put(targetEntity.getUUID(), new FilePlayerSkin(entry.path.toString()));
        editorState.markDirty();
        setStatus(I18n.get("flashback.skin_library.applied", entry.name, targetEntity.getName().getString()), false);
    }

    private static void setStatus(@Nullable String text, boolean error) {
        status = text;
        statusIsError = error;
    }

    private static String fitText(String text, float maxWidth) {
        if (ImGuiHelper.calcTextWidth(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "...";
        int length = text.length();
        while (length > 1 && ImGuiHelper.calcTextWidth(text.substring(0, length) + ellipsis) > maxWidth) {
            length -= 1;
        }
        return text.substring(0, length).trim() + ellipsis;
    }

    private static @Nullable Path pathOf(FilePlayerSkin skin) {
        try {
            return Path.of(skin.getPath());
        } catch (Exception e) {
            return null;
        }
    }

    private static String nameOf(FilePlayerSkin skin) {
        Path path = pathOf(skin);
        return path == null ? "?" : nameOf(path);
    }

    private static String nameOf(Path path) {
        String fileName = path.getFileName().toString();
        return fileName.toLowerCase(Locale.ROOT).endsWith(".png") ? fileName.substring(0, fileName.length() - 4) : fileName;
    }

}
