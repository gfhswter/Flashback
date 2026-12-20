package com.moulberry.flashback.editor.ui.windows;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.editor.ui.UiKit;
import com.moulberry.flashback.worldbuild.BuildTools;
import com.moulberry.flashback.worldbuild.SchematicLibrary;
import com.moulberry.flashback.worldbuild.WorldEditBridge;
import imgui.moulberry90.ImDrawList;
import imgui.moulberry90.ImGui;
import imgui.moulberry90.ImGuiViewport;
import imgui.moulberry90.flag.ImGuiCol;
import imgui.moulberry90.flag.ImGuiCond;
import imgui.moulberry90.flag.ImGuiInputTextFlags;
import imgui.moulberry90.flag.ImGuiWindowFlags;
import imgui.moulberry90.type.ImBoolean;
import imgui.moulberry90.type.ImString;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.util.Util;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;

/** Saved buildings: a grid of WorldEdit's schematics with pictures. One click picks a card, its buttons are at the bottom. */
public class SchematicsWindow {

    private static final ImString search = ImGuiHelper.createResizableImString("");
    private static final ImString saveName = ImGuiHelper.createResizableImString("");
    private static final ImString newName = ImGuiHelper.createResizableImString("");
    private static SchematicLibrary.@Nullable Entry selected;
    private static @Nullable String status;
    private static boolean statusIsError, saving;

    public static void render(ImBoolean open, boolean newlyOpened) {
        if (newlyOpened) {
            ImGuiViewport viewport = ImGui.getMainViewport();
            ImGui.setNextWindowPos(viewport.getCenterX(), viewport.getCenterY(), ImGuiCond.Appearing, 0.5f, 0.5f);
        }
        ImGui.setNextWindowSize(UiKit.s(620), UiKit.s(500), ImGuiCond.FirstUseEver);
        ImGui.setNextWindowSizeConstraints(UiKit.s(380), UiKit.s(300), 5000, 5000);
        if (ImGui.begin(I18n.get("flashback.schematics") + "###Schematics", open, ImGuiWindowFlags.NoFocusOnAppearing)) {
            if (!BuildTools.hasWorldEdit()) {
                ImGui.textWrapped(I18n.get("flashback.schematics.no_worldedit"));
            } else {
                if (newlyOpened || ImGui.isWindowAppearing()) SchematicLibrary.reload();
                renderSave();
                ImGui.separator();
                renderSearch();
                if (ImGui.beginChild("##SchematicGrid", 0, -(ImGui.getFrameHeightWithSpacing() + ImGui.getTextLineHeightWithSpacing() + ImGui.getStyle().getItemSpacingY() * 2))) {
                    renderGrid();
                }
                ImGui.endChild();
                ImGui.separator();
                renderFooter();
            }
        }
        ImGui.end();
    }

    private static void renderSave() {
        String size = BuildTools.selectionSize();
        ImGui.setNextItemWidth(UiKit.s(200));
        boolean enter = ImGui.inputTextWithHint("##SchematicName", I18n.get("flashback.schematics.name_hint"), saveName, ImGuiInputTextFlags.EnterReturnsTrue);
        ImGui.sameLine();
        boolean off = size == null || saving;
        if (off) ImGui.beginDisabled();
        boolean clicked = UiKit.primaryButton(I18n.get("flashback.schematics.save") + "##SaveSchematic");
        if (off) ImGui.endDisabled();
        ImGui.sameLine();
        ImGui.textDisabled(size == null ? I18n.get("flashback.schematics.no_selection") : size);
        if (size == null) {
            UiKit.hint(I18n.get("flashback.schematics.selection_hint"));
        }
        if (off || !clicked && !enter) return;

        String name = SchematicLibrary.cleanName(ImGuiHelper.getString(saveName));
        if (name == null) {
            setStatus(I18n.get("flashback.schematics.needs_name"), true);
        } else if (SchematicLibrary.exists(name)) {
            setStatus(I18n.get("flashback.schematics.exists", name), true);
        } else {
            saving = true;
            SchematicLibrary.saveSelection(name, problem -> {
                saving = false;
                if (problem != null) {
                    setStatus(I18n.get("flashback.schematics.failed", problem), true);
                    return;
                }
                saveName.set("");
                search.set("");
                selected = SchematicLibrary.entries().stream().filter(entry -> entry.name.equals(name)).findFirst().orElse(null);
                setStatus(I18n.get("flashback.schematics.saved", name), false);
            });
        }
    }

    private static void renderSearch() {
        String folder = I18n.get("flashback.schematics.open_folder"), refresh = I18n.get("flashback.schematics.refresh");
        float buttons = ImGuiHelper.calcTextWidth(folder) + ImGuiHelper.calcTextWidth(refresh) + ImGui.getStyle().getFramePaddingX() * 4 + ImGui.getStyle().getItemSpacingX() * 2;
        ImGui.setNextItemWidth(Math.max(UiKit.s(100), ImGui.getContentRegionAvailX() - buttons));
        ImGui.inputTextWithHint("##SchematicSearch", I18n.get("flashback.schematics.search"), search);
        ImGui.sameLine();
        if (ImGui.button(refresh)) SchematicLibrary.reload();
        ImGui.sameLine();
        if (ImGui.button(folder)) {
            try {
                Files.createDirectories(WorldEditBridge.schematicsFolder());
                Util.getPlatform().openPath(WorldEditBridge.schematicsFolder());
            } catch (IOException exception) {
                Flashback.LOGGER.error("Can't open the folder of schematics", exception);
            }
        }
    }

    private static void renderGrid() {
        String wanted = ImGuiHelper.getString(search).trim().toLowerCase(Locale.ROOT);
        List<SchematicLibrary.Entry> all = SchematicLibrary.entries();
        List<SchematicLibrary.Entry> visible = all.stream().filter(entry -> entry.name.toLowerCase(Locale.ROOT).contains(wanted)).toList();
        if (selected != null && !all.contains(selected)) selected = null;
        if (visible.isEmpty()) {
            ImGui.textWrapped(I18n.get(all.isEmpty() ? "flashback.schematics.empty" : "flashback.schematics.nothing_found"));
            return;
        }
        float width = UiKit.s(124), height = UiKit.s(152), picture = UiKit.s(108);
        int columns = Math.max(1, (int) ((ImGui.getContentRegionAvailX() + ImGui.getStyle().getItemSpacingX()) / (width + ImGui.getStyle().getItemSpacingX())));
        ImDrawList drawList = ImGui.getWindowDrawList();
        int text = ImGui.getColorU32(ImGuiCol.Text), dim = ImGui.getColorU32(ImGuiCol.TextDisabled);
        for (int i = 0; i < visible.size(); i++) {
            SchematicLibrary.Entry entry = visible.get(i);
            if (i % columns != 0) ImGui.sameLine();
            boolean current = entry == selected;
            ImGui.pushID(entry.file.toString());
            if (ImGui.selectable("##SchematicCard", current, imgui.moulberry90.flag.ImGuiSelectableFlags.AllowDoubleClick, width, height)) {
                selected = entry;
                if (ImGui.isMouseDoubleClicked(0)) SchematicLibrary.paste(entry);
            }
            ImGui.popID();
            // Off the screen: no picture is read for it
            if (!ImGui.isItemVisible()) continue;
            if (ImGui.isItemHovered()) ImGuiHelper.tooltip(entry.name + "\n" + (entry.size() == null ? "" : entry.size() + ", ") + entry.bytesText() + "\n" + I18n.get("flashback.schematics.card_hint"));

            float x0 = ImGui.getItemRectMinX(), y0 = ImGui.getItemRectMinY();
            drawList.addRect(x0, y0, x0 + width, y0 + height, ImGui.getColorU32(current ? ImGuiCol.CheckMark : ImGuiCol.Border), UiKit.s(4), 0, current ? 2 : 1);
            float left = x0 + (width - picture) / 2, top = y0 + UiKit.s(4);
            long texture = entry.picture();
            if (texture != 0) {
                drawList.addImage(texture, left, top, left + picture, top + picture);
            } else {
                centered(drawList, I18n.get(entry.isBroken() ? "flashback.schematics.unreadable" : "flashback.schematics.loading"), x0, width, top + picture / 2, dim);
            }
            centered(drawList, entry.name, x0, width, top + picture + UiKit.s(2), text);
            if (entry.size() != null) centered(drawList, entry.size(), x0, width, top + picture + UiKit.s(2) + ImGui.getTextLineHeight(), dim);
        }
    }

    private static void centered(ImDrawList drawList, String text, float x, float width, float y, int color) {
        String shown = text;
        while (shown.length() > 1 && ImGuiHelper.calcTextWidth(shown) > width - UiKit.s(8)) {
            shown = shown.substring(0, shown.length() - (shown.endsWith("...") ? 4 : 1)) + "...";
            if (shown.length() <= 4) break;
        }
        drawList.addText(x + (width - ImGuiHelper.calcTextWidth(shown)) / 2, y, color, shown);
    }

    private static void renderFooter() {
        boolean off = selected == null;
        if (off) ImGui.beginDisabled();
        if (UiKit.primaryButton(I18n.get("flashback.schematics.paste") + "##PasteSchematic")) {
            SchematicLibrary.paste(selected);
            setStatus(null, false);
        }
        ImGui.sameLine();
        if (ImGui.button(I18n.get("flashback.schematics.rename") + "##RenameSchematic")) {
            newName.set(selected.name.substring(selected.name.lastIndexOf('/') + 1));
            ImGui.openPopup("###SchematicRename");
        }
        ImGui.sameLine();
        if (ImGui.button(I18n.get("flashback.schematics.delete") + "##DeleteSchematic")) ImGui.openPopup("###SchematicDelete");
        if (off) ImGui.endDisabled();

        if (ImGuiHelper.beginPopupModalCloseable(I18n.get("flashback.schematics.rename") + "###SchematicRename", ImGuiWindowFlags.AlwaysAutoResize)) {
            if (selected == null) ImGui.closeCurrentPopup();
            else {
                ImGui.setNextItemWidth(UiKit.s(260));
                boolean enter = ImGui.inputText("##NewSchematicName", newName, ImGuiInputTextFlags.EnterReturnsTrue);
                if (ImGui.button(I18n.get("flashback.schematics.rename") + "##ConfirmRename") || enter) {
                    rename(selected);
                    ImGui.closeCurrentPopup();
                }
                ImGui.sameLine();
                if (ImGui.button(I18n.get("gui.cancel"))) ImGui.closeCurrentPopup();
            }
            ImGuiHelper.endPopupModalCloseable();
        }
        if (ImGuiHelper.beginPopupModalCloseable(I18n.get("flashback.schematics.delete") + "###SchematicDelete", ImGuiWindowFlags.AlwaysAutoResize)) {
            if (selected == null) ImGui.closeCurrentPopup();
            else {
                ImGui.text(I18n.get("flashback.schematics.delete_ask", selected.name));
                if (UiKit.primaryButton(I18n.get("flashback.schematics.delete") + "##ConfirmDelete")) {
                    String name = selected.name;
                    try {
                        SchematicLibrary.delete(selected);
                        selected = null;
                        setStatus(I18n.get("flashback.schematics.deleted", name), false);
                    } catch (IOException exception) {
                        setStatus(I18n.get("flashback.schematics.failed", exception.getMessage()), true);
                    }
                    ImGui.closeCurrentPopup();
                }
                ImGui.sameLine();
                if (ImGui.button(I18n.get("gui.cancel"))) ImGui.closeCurrentPopup();
            }
            ImGuiHelper.endPopupModalCloseable();
        }

        if (status == null) ImGui.textDisabled(I18n.get("flashback.schematics.hint"));
        else if (statusIsError) ImGui.textColored(0xFF5555FF, status);
        else ImGui.textUnformatted(status);
    }

    private static void rename(SchematicLibrary.Entry entry) {
        String name = SchematicLibrary.cleanName(ImGuiHelper.getString(newName));
        if (name == null) {
            setStatus(I18n.get("flashback.schematics.needs_name"), true);
            return;
        }
        try {
            SchematicLibrary.rename(entry, name);
            selected = SchematicLibrary.entries().stream().filter(other -> other.name.equals(entry.name.substring(0, entry.name.lastIndexOf('/') + 1) + name)).findFirst().orElse(null);
            setStatus(I18n.get("flashback.schematics.renamed", name), false);
        } catch (java.nio.file.FileAlreadyExistsException taken) {
            setStatus(I18n.get("flashback.schematics.exists", name), true);
        } catch (IOException exception) {
            setStatus(I18n.get("flashback.schematics.failed", exception.getMessage()), true);
        }
    }

    private static void setStatus(@Nullable String text, boolean error) {
        status = text;
        statusIsError = error;
    }
}
