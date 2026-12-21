package com.moulberry.flashback.screen.project_hub;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.FlashbackSystemToasts;
import com.moulberry.flashback.project.ProjectCopies;
import com.moulberry.flashback.project.ReplayProject;
import com.moulberry.flashback.project.TikToks;
import com.moulberry.flashback.review.ReviewMode;
import com.moulberry.flashback.review.ReviewNote;
import com.moulberry.flashback.review.ReviewNotes;
import com.moulberry.flashback.review.ReviewShots;
import com.moulberry.flashback.state.EditorStateManager;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.LoadingDotsText;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * One TikTok: its versions on the left, the newest on top, and on the right what is in the chosen one: the shots in
 * the order they play, the takes and other things added to the world, and the camera, time and sound.
 */
public class TikTokScreen extends Screen {
    private static final int HEADER_HEIGHT = 30;
    private static final int FOOTER_HEIGHT = 32;
    private static final int BUTTON_HEIGHT = 20;
    private static final int GAP = 6;
    private static final int VERSION_HEIGHT = 44;
    private static final int LINE_HEIGHT = 18;
    private static final int CUT_WIDTH = 44;
    private static final int CUT_HEIGHT = 26;

    /** A shot of the video that can be clicked: where it is drawn, and its first tick. */
    private record Cut(int x, int y, int tick) {}

    private final ProjectHubScreen hub;
    private final TikToks.TikTok tiktok;
    /** The projects of the versions as they were read, without those that are gone. */
    private final Map<UUID, HubEntry> projects;
    @Nullable
    private UUID chosen;
    /** What is in each version, read the first time it is chosen. */
    private final Map<UUID, VersionContent> contents = new HashMap<>();
    private List<HubEntry> shots = List.of();
    private HubThumbnails thumbnails = new HubThumbnails();
    private boolean copying = false;

    private HubButton leaveButton;
    private HubButton renameButton;
    private HubButton newButton;
    private HubButton backButton;
    private HubButton openButton;
    private HubButton reviewButton;
    private HubButton copyButton;
    private HubButton shotsButton;
    private HubButton noteButton;
    private HubButton asideButton;

    private int margin;
    private int listWidth;
    private int top;
    private int footerTop;
    private int detailX;
    private int detailWidth;
    private int titleWidth;
    /** Where the part of the right side that scrolls begins. */
    private int bodyY;
    private int nameX;
    private int nameRight;
    private final List<Cut> cuts = new ArrayList<>();
    private double listScroll;
    private double bodyScroll;
    private int bodyHeight;
    private final long openedAt = Util.getMillis();

    TikTokScreen(ProjectHubScreen hub, TikToks.TikTok tiktok, Map<UUID, HubEntry> projects, @Nullable UUID chosen) {
        super(Component.literal(tiktok.name()));
        this.hub = hub;
        this.tiktok = tiktok;
        this.projects = projects;
        this.choose(tiktok.version(chosen) != null ? chosen : this.newest());
    }

    @Nullable
    private UUID newest() {
        return this.tiktok.versions().isEmpty() ? null : this.tiktok.versions().getFirst().project();
    }

    // ---- Setup ----

    @Override
    protected void init() {
        this.leaveButton = this.add(HubButton.Style.TAB, Component.translatable("flashback.tiktok.leave"), this::onClose);
        this.renameButton = this.add(HubButton.Style.SECONDARY, Component.translatable("flashback.tiktok.rename"), this::rename);
        this.newButton = this.add(HubButton.Style.SECONDARY, Component.translatable("flashback.tiktok.new_version"), this::newVersion);
        this.backButton = this.add(HubButton.Style.SECONDARY, CommonComponents.GUI_BACK, this::onClose);
        this.shotsButton = this.add(HubButton.Style.SECONDARY, Component.translatable("flashback.tiktok.edit_shots"), this::editShots);
        this.noteButton = this.add(HubButton.Style.SECONDARY, Component.translatable("flashback.tiktok.edit_note"), this::editNote);
        this.asideButton = this.add(HubButton.Style.SECONDARY, Component.translatable("flashback.tiktok.aside"), this::putAside);
        this.copyButton = this.add(HubButton.Style.SECONDARY, CommonComponents.EMPTY, this::copy);
        this.openButton = this.add(HubButton.Style.SECONDARY, CommonComponents.EMPTY, this::open);
        this.reviewButton = this.add(HubButton.Style.PRIMARY, Component.translatable("flashback.review"), () -> this.review(0));
        this.reviewButton.setTooltip(Tooltip.create(Component.translatable("flashback.review.tooltip")));
        this.newButton.setTooltip(Tooltip.create(Component.translatable("flashback.tiktok.new_version.hint")));
        this.copyButton.setTooltip(Tooltip.create(Component.translatable("flashback.tiktok.copy.hint")));
        this.asideButton.setTooltip(Tooltip.create(Component.translatable("flashback.tiktok.aside.hint")));
        this.placeWidgets();
    }

    private HubButton add(HubButton.Style style, Component label, Runnable action) {
        return this.addRenderableWidget(new HubButton(style, label, action));
    }

    @Override
    public void added() {
        this.thumbnails.close();
        this.thumbnails = new HubThumbnails();
    }

    @Override
    public void tick() {
        super.tick();
        if (this.hub.tiktoksChanged()) {
            // The list is read again and comes back here
            this.hub.returnTo(this.tiktok.id, this.chosen);
            this.minecraft.gui.setScreen(this.hub);
        }
    }

    @Override
    public void removed() {
        this.thumbnails.close();
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.hub);
    }

    private int widthOf(HubButton button) {
        return this.font.width(button.getMessage()) + (button == this.reviewButton ? 26 : 14);
    }

    private void placeWidgets() {
        this.margin = this.width < 420 ? 6 : 12;
        this.top = HEADER_HEIGHT + 1;
        this.footerTop = this.height - FOOTER_HEIGHT;
        this.listWidth = Mth.clamp(this.width * 28 / 100, 110, 230);
        this.detailX = this.listWidth + this.margin;
        this.detailWidth = this.width - this.margin - this.detailX;

        int leaveWidth = this.font.width(this.leaveButton.getMessage()) + 16;
        this.leaveButton.place(this.margin - 4, 4, leaveWidth, 22);
        this.nameX = this.margin + leaveWidth + 4;
        this.nameRight = this.placeRight((HEADER_HEIGHT - BUTTON_HEIGHT) / 2, this.newButton, this.renameButton) - 4;

        int footerY = this.footerTop + (FOOTER_HEIGHT - BUTTON_HEIGHT) / 2;
        this.backButton.place(this.margin, footerY, this.widthOf(this.backButton), BUTTON_HEIGHT);
        this.placeRight(footerY, this.asideButton, this.noteButton, this.shotsButton);

        TikToks.Version version = this.version();
        this.openButton.visible = version != null;
        this.reviewButton.visible = version != null;
        this.copyButton.visible = version != null;
        int titleY = this.top + 8;
        this.titleWidth = this.detailWidth;
        this.bodyY = titleY + this.font.lineHeight * 2 + 12;
        if (version != null) {
            this.openButton.setMessage(Component.translatable("flashback.tiktok.open", version.number()));
            this.copyButton.setMessage(Component.translatable("flashback.tiktok.copy", this.tiktok.nextNumber()));
            int needed = this.widthOf(this.reviewButton) + this.widthOf(this.openButton) + this.widthOf(this.copyButton) + GAP * 3;
            if (this.detailWidth - needed >= 110) {
                this.placeRight(titleY, this.reviewButton, this.openButton, this.copyButton);
                this.titleWidth = this.detailWidth - needed;
            } else {
                // Not enough room next to the name: the main actions get their own row
                this.placeRight(this.bodyY - 2, this.reviewButton, this.openButton, this.copyButton);
                this.bodyY += BUTTON_HEIGHT + 6;
            }
        }
        this.updateActions();
        this.scrollList(this.listScroll);
    }

    /** From the right edge; returns the free place left of them. */
    private int placeRight(int y, HubButton... buttons) {
        int right = this.width - this.margin;
        for (HubButton button : buttons) {
            int width = this.widthOf(button);
            button.place(right - width, y, width, BUTTON_HEIGHT);
            right -= width + GAP;
        }
        return right;
    }

    private void updateActions() {
        HubEntry entry = this.entry();
        this.openButton.active = entry != null && entry.canRunPrimary() && !this.copying;
        this.reviewButton.active = this.openButton.active;
        this.copyButton.active = entry != null && !this.copying;
        this.shotsButton.active = entry != null && !this.copying;
        this.noteButton.active = this.version() != null;
        this.asideButton.active = this.version() != null && !this.copying;
        this.newButton.active = !this.copying;
    }

    // ---- The chosen version ----

    @Nullable
    private TikToks.Version version() {
        return this.tiktok.version(this.chosen);
    }

    /** The project of the chosen version, null when there is none or its files are gone. */
    @Nullable
    private HubEntry entry() {
        return this.chosen == null ? null : this.projects.get(this.chosen);
    }

    private void choose(@Nullable UUID project) {
        this.chosen = project;
        this.bodyScroll = 0;
        HubEntry entry = this.entry();
        List<HubEntry> list = new ArrayList<>();
        if (entry != null) {
            ReplayProject read = entry.project.project();
            for (int i = 0; i < read.recordings.size(); i++) {
                list.add(HubEntry.ofSlot(read, i, entry.project.summaries().get(i)));
            }
            if (!this.contents.containsKey(project)) {
                CompletableFuture.supplyAsync(() -> VersionContent.read(project, read.totalTicks()), Util.backgroundExecutor())
                    .thenAcceptAsync(content -> this.contents.put(project, content), net.minecraft.client.Minecraft.getInstance());
            }
        }
        this.shots = list;
        if (this.openButton != null) {
            this.placeWidgets();
        }
    }

    private void step(int delta) {
        List<TikToks.Version> versions = this.tiktok.versions();
        if (versions.isEmpty()) {
            return;
        }
        int index = Mth.clamp(versions.indexOf(this.version()) + delta, 0, versions.size() - 1);
        this.choose(versions.get(index).project());
        // Scrolled into sight
        int y = index * (VERSION_HEIGHT + GAP);
        int bottom = y + VERSION_HEIGHT + GAP * 2;
        if (y < this.listScroll) {
            this.scrollList(y);
        } else if (bottom > this.listScroll + this.listHeight()) {
            this.scrollList(bottom - this.listHeight());
        }
    }

    // ---- Actions ----

    private void open() {
        HubEntry entry = this.entry();
        if (entry != null && this.openButton.active) {
            this.hub.openVersion(this, entry);
        }
    }

    /** Opens the version right inside its world, to draw on it what should change. */
    private void review(int tick) {
        HubEntry entry = this.entry();
        if (entry != null && this.reviewButton.active) {
            ReviewMode.whenOpened(entry.project.project().uuid, tick);
            this.hub.openVersion(this, entry);
        }
    }

    private void newVersion() {
        this.hub.returnTo(this.tiktok.id, this.chosen);
        this.minecraft.gui.setScreen(ProjectEditScreen.createVersion(this.hub, this.tiktok, List.of()));
    }

    private void editShots() {
        HubEntry entry = this.entry();
        TikToks.Version version = this.version();
        if (entry != null && version != null) {
            this.hub.returnTo(this.tiktok.id, this.chosen);
            this.minecraft.gui.setScreen(ProjectEditScreen.editVersion(this.hub, entry.project.project(), this.tiktok, version));
        }
    }

    private void rename() {
        this.hub.renameTikTok(this, this.tiktok);
    }

    private void editNote() {
        TikToks.Version version = this.version();
        if (version == null) {
            return;
        }
        this.minecraft.gui.setScreen(new GroupNameScreen(this, Component.translatable("flashback.tiktok.note_title", version.number()), version.note(), note -> {
            this.hub.tiktoks().setNote(version.project(), note);
            this.hub.saveTikToks();
            this.minecraft.gui.setScreen(this);
            return null;
        }, "flashback.tiktok.note", TikToks.MAX_NOTE_LENGTH, true));
    }

    /** Out of the TikTok and into "To check". The project and everything in it stay on the disk. */
    private void putAside() {
        TikToks.Version version = this.version();
        if (version == null) {
            return;
        }
        TikToks tiktoks = this.hub.tiktoks();
        tiktoks.removeVersion(version.project());
        tiktoks.setReview(TikToks.projectKey(version.project()), true);
        this.hub.saveTikToks();
        this.toast(Component.translatable("flashback.tiktok.aside.done", version.number()), Component.translatable("flashback.tiktok.aside.where"));
        this.choose(this.newest());
    }

    private void copy() {
        HubEntry entry = this.entry();
        TikToks.Version version = this.version();
        if (entry == null || version == null || this.copying) {
            return;
        }
        this.copying = true;
        this.updateActions();
        // What the editor still holds of it goes to the disk first
        EditorStateManager.reset();
        ReplayProject source = entry.project.project();
        String name = projectName(this.tiktok, this.tiktok.nextNumber());
        CompletableFuture.supplyAsync(() -> {
            try {
                return ProjectCopies.copy(source, name);
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        }, Util.backgroundExecutor()).whenCompleteAsync((copy, error) -> {
            this.copying = false;
            if (error != null) {
                Flashback.LOGGER.error("Unable to copy project {}", source.uuid, error);
                this.toast(Component.translatable("flashback.tiktok.copy.failed"), Component.literal(String.valueOf(error.getCause())));
                this.updateActions();
                return;
            }
            this.hub.saveVersion(this.tiktok.id, copy.uuid, I18n.get("flashback.tiktok.copy.note", version.number()));
            if (this.minecraft.gui.screen() == this) {
                this.hub.returnTo(this.tiktok.id, copy.uuid);
                this.minecraft.gui.setScreen(this.hub);
            }
        }, this.minecraft);
    }

    /** The name of the project of a version, for everywhere projects are listed on their own. */
    static String projectName(TikToks.TikTok tiktok, int number) {
        String name = I18n.get("flashback.tiktok.project_name", tiktok.name(), number);
        return name.length() > ReplayProject.MAX_NAME_LENGTH ? name.substring(0, ReplayProject.MAX_NAME_LENGTH) : name;
    }

    private void toast(Component title, @Nullable Component message) {
        SystemToast.add(this.minecraft.gui.toastManager(), FlashbackSystemToasts.RECORDING_TOAST, title, message);
    }

    // ---- Input ----

    @Override
    public boolean keyPressed(KeyEvent event) {
        boolean enter = event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER;
        if (enter && !(this.getFocused() instanceof AbstractButton)) {
            this.open();
            return true;
        }
        if (event.key() == GLFW.GLFW_KEY_BACKSPACE) {
            this.onClose();
            return true;
        }
        if (event.isUp() || event.isDown()) {
            this.step(event.isUp() ? -1 : 1);
            return true;
        }
        return super.keyPressed(event);
    }

    private int listHeight() {
        return this.footerTop - this.top;
    }

    private void scrollList(double value) {
        int content = GAP + this.tiktok.versions().size() * (VERSION_HEIGHT + GAP);
        this.listScroll = Mth.clamp(value, 0, Math.max(0, content - this.listHeight()));
    }

    /** The version under the mouse, -1 when there is none. */
    private int versionAt(double x, double y) {
        if (x < this.margin || x >= this.listWidth - GAP || y < this.top || y >= this.footerTop) {
            return -1;
        }
        double inside = y - this.top - GAP + this.listScroll;
        int index = (int) Math.floor(inside / (VERSION_HEIGHT + GAP));
        return index >= 0 && index < this.tiktok.versions().size() && inside - index * (VERSION_HEIGHT + GAP) < VERSION_HEIGHT ? index : -1;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        // The second half of a double click on the card that opened this screen
        if (Util.getMillis() - this.openedAt < 300) {
            return true;
        }
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            Cut cut = this.cutAt(event.x(), event.y());
            if (cut != null) {
                this.review(cut.tick);
                return true;
            }
        }
        int index = event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT ? this.versionAt(event.x(), event.y()) : -1;
        if (index < 0) {
            return false;
        }
        UUID project = this.tiktok.versions().get(index).project();
        // Enter then opens the version instead of pressing the last clicked button
        this.setFocused(null);
        if (!project.equals(this.chosen)) {
            this.choose(project);
        } else if (doubleClick) {
            this.open();
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        if (x < this.listWidth) {
            this.scrollList(this.listScroll - scrollY * (VERSION_HEIGHT + GAP) / 2.0);
        } else {
            this.bodyScroll = Mth.clamp(this.bodyScroll - scrollY * 30, 0, this.maxBodyScroll());
        }
        return true;
    }

    private int maxBodyScroll() {
        return Math.max(0, this.bodyHeight - (this.footerTop - this.bodyY));
    }

    // ---- Drawing ----

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, this.width, this.height, HubStyle.BACKGROUND_TOP, HubStyle.BACKGROUND_BOTTOM);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, this.width, HEADER_HEIGHT, HubStyle.BAR);
        graphics.fill(0, HEADER_HEIGHT, this.width, HEADER_HEIGHT + 1, HubStyle.LINE);
        graphics.fill(0, this.top, this.listWidth, this.footerTop, HubStyle.BAR);
        graphics.fill(this.listWidth, this.top, this.listWidth + 1, this.footerTop, HubStyle.LINE);
        // Bold letters are wider than the ones it is measured with
        String name = HubStyle.fit(this.font, this.tiktok.name(), (this.nameRight - this.nameX) * 85 / 100);
        graphics.text(this.font, Component.literal(name).withStyle(ChatFormatting.BOLD), this.nameX,
            (HEADER_HEIGHT - this.font.lineHeight) / 2 + 1, HubStyle.TEXT, false);

        this.drawVersions(graphics, mouseX, mouseY);
        this.drawDetails(graphics, mouseX, mouseY);

        graphics.fill(0, this.footerTop - 1, this.width, this.footerTop, HubStyle.LINE);
        graphics.fill(0, this.footerTop, this.width, this.height, HubStyle.BAR);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    private void drawVersions(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int hovered = this.versionAt(mouseX, mouseY);
        int x = this.margin;
        int width = this.listWidth - GAP - x;
        List<TikToks.Version> versions = this.tiktok.versions();
        graphics.enableScissor(0, this.top, this.listWidth, this.footerTop - 1);
        for (int i = 0; i < versions.size(); i++) {
            int y = this.top + GAP + i * (VERSION_HEIGHT + GAP) - (int) this.listScroll;
            if (y + VERSION_HEIGHT <= this.top || y >= this.footerTop) {
                continue;
            }
            TikToks.Version version = versions.get(i);
            HubEntry entry = this.projects.get(version.project());
            boolean selected = version.project().equals(this.chosen);
            graphics.fill(x, y, x + width, y + VERSION_HEIGHT, selected ? HubStyle.CARD_SELECTED : i == hovered ? HubStyle.CARD_HOVER : HubStyle.CARD);
            HubStyle.border(graphics, x, y, width, VERSION_HEIGHT, selected ? HubStyle.ACCENT : i == hovered ? 0xFF565A65 : 0xFF22242C);
            int thumbHeight = VERSION_HEIGHT - 8;
            int thumbWidth = thumbHeight * 3 / 4;
            this.drawThumbnail(graphics, entry, x + 4, y + 4, thumbWidth, thumbHeight);

            int textX = x + thumbWidth + 10;
            int textWidth = x + width - 4 - textX;
            graphics.text(this.font, Component.translatable("flashback.tiktok.version", version.number()).withStyle(ChatFormatting.BOLD),
                textX, y + 6, HubStyle.TEXT, false);
            boolean broken = entry == null || entry.isBroken();
            ReviewNotes.Count notes = ReviewNotes.count(version.project());
            if (notes.todo() + notes.check() > 0) {
                // To look at first: that is the user's turn
                boolean check = notes.check() > 0;
                HubStyle.badge(graphics, this.font, I18n.get(check ? "flashback.review.count.check" : "flashback.review.count.todo",
                    check ? notes.check() : notes.todo()), x + width - 4, y + 4, true, check ? 0xFF8BE08F : HubStyle.ACCENT);
            }
            String note = entry == null ? I18n.get("flashback.tiktok.missing") : broken ? I18n.get("flashback.project_hub.badge.broken") : version.note();
            // Two lines for the note: it is what tells the versions apart
            List<FormattedCharSequence> lines = this.font.split(Component.literal(note), Math.max(20, textWidth));
            for (int line = 0; line < Math.min(2, lines.size()); line++) {
                graphics.text(this.font, lines.get(line), textX, y + 18 + line * 10, broken ? HubStyle.ERROR : HubStyle.MUTED, false);
            }
            if (i == hovered) {
                Component hint = entry != null && entry.hoverInfo() != null ? entry.hoverInfo() : lines.size() > 2 ? Component.literal(note) : null;
                if (hint != null) {
                    graphics.setTooltipForNextFrame(this.font, this.font.split(hint, 240), mouseX, mouseY);
                }
            }
        }
        graphics.disableScissor();
    }

    private void drawThumbnail(GuiGraphicsExtractor graphics, @Nullable HubEntry entry, int x, int y, int width, int height) {
        if (entry == null || !this.thumbnails.draw(graphics, entry, x, y, width, height)) {
            graphics.fillGradient(x, y, x + width, y + height, HubStyle.THUMB_EMPTY_TOP, HubStyle.THUMB_EMPTY_BOTTOM);
        }
    }

    private void drawMessage(GuiGraphicsExtractor graphics, Component message, int y, int colour) {
        for (FormattedCharSequence line : this.font.split(message, Mth.clamp(this.detailWidth, 40, 320))) {
            graphics.text(this.font, line, this.detailX, y, colour, false);
            y += this.font.lineHeight + 2;
        }
    }

    private void drawDetails(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        this.cuts.clear();
        int x = this.detailX;
        int y = this.top + 8;
        TikToks.Version version = this.version();
        if (version == null) {
            this.drawMessage(graphics, Component.translatable("flashback.tiktok.empty"), y, HubStyle.MUTED);
            return;
        }
        HubEntry entry = this.entry();
        graphics.text(this.font, Component.translatable("flashback.tiktok.version", version.number()).withStyle(ChatFormatting.BOLD), x, y, HubStyle.TEXT, false);
        String detail = version.note();
        if (this.copying) {
            detail = I18n.get("flashback.tiktok.copy.running") + " " + LoadingDotsText.get(Util.getMillis());
        } else if (entry != null && entry.duration != null) {
            detail += (detail.isEmpty() ? "" : "  ·  ") + entry.duration;
        }
        graphics.text(this.font, HubStyle.fit(this.font, detail, this.titleWidth), x, y + this.font.lineHeight + 3,
            this.copying ? HubStyle.ACCENT : HubStyle.MUTED, false);
        if (entry == null) {
            this.drawMessage(graphics, Component.translatable("flashback.tiktok.missing.long"), this.bodyY, HubStyle.ERROR);
            return;
        }

        this.bodyScroll = Mth.clamp(this.bodyScroll, 0, this.maxBodyScroll());
        int start = this.bodyY - (int) this.bodyScroll;
        graphics.enableScissor(x, this.bodyY, x + this.detailWidth, this.footerTop - 1);
        VersionContent content = this.contents.get(this.chosen);
        int bottom = start;
        if (content != null && content.shots() != null && !this.shots.isEmpty()) {
            bottom = this.drawCuts(graphics, content.shots(), version.project(), x, bottom, mouseX, mouseY);
        }
        bottom = this.drawShots(graphics, x, bottom);
        if (content == null) {
            graphics.text(this.font, LoadingDotsText.get(Util.getMillis()), x, bottom, HubStyle.MUTED, false);
            bottom += LINE_HEIGHT;
        } else if (this.detailWidth >= 260) {
            int half = (this.detailWidth - 12) / 2;
            int left = this.drawItems(graphics, "flashback.tiktok.elements", content.elements(), x, bottom, half);
            int right = this.drawItems(graphics, "flashback.tiktok.edits", content.edits(), x + half + 12, bottom, half);
            bottom = Math.max(left, right);
        } else {
            bottom = this.drawItems(graphics, "flashback.tiktok.elements", content.elements(), x, bottom, this.detailWidth) + GAP;
            bottom = this.drawItems(graphics, "flashback.tiktok.edits", content.edits(), x, bottom, this.detailWidth);
        }
        graphics.disableScissor();

        this.bodyHeight = bottom - start + GAP;
        int max = this.maxBodyScroll();
        if (max > 0) {
            int room = this.footerTop - this.bodyY;
            int handle = Math.min(room, Math.max(16, room * room / this.bodyHeight));
            int handleY = this.bodyY + (int) ((room - handle) * (this.bodyScroll / max));
            graphics.fill(this.width - 5, handleY, this.width - 2, handleY + handle, 0xFF62666F);
        }
    }

    private int drawHeading(GuiGraphicsExtractor graphics, String key, int count, int x, int y) {
        Component heading = Component.translatable(key).withStyle(ChatFormatting.BOLD);
        graphics.text(this.font, heading, x, y, HubStyle.TEXT, false);
        graphics.text(this.font, String.valueOf(count), x + this.font.width(heading) + 6, y, HubStyle.MUTED, false);
        return y + this.font.lineHeight + 5;
    }

    @Nullable
    private Cut cutAt(double x, double y) {
        if (y < this.bodyY || y >= this.footerTop - 1 || !this.reviewButton.active) {
            return null;
        }
        for (Cut cut : this.cuts) {
            if (x >= cut.x && x < cut.x + CUT_WIDTH && y >= cut.y && y < cut.y + CUT_HEIGHT) {
                return cut;
            }
        }
        return null;
    }

    /** The shots of the video, with the notes on them. A click goes into the world at that moment. */
    private int drawCuts(GuiGraphicsExtractor graphics, ReviewShots shots, UUID project, int x, int y, int mouseX, int mouseY) {
        y = this.drawHeading(graphics, "flashback.review.shots", shots.count(), x, y);
        List<ReviewNote> notes = ReviewNotes.count(project).shown();
        int columns = Math.max(1, (this.detailWidth + 4) / (CUT_WIDTH + 4));
        for (int i = 0; i < shots.count(); i++) {
            Cut cut = new Cut(x + i % columns * (CUT_WIDTH + 4), y + i / columns * (CUT_HEIGHT + 4), shots.start(i));
            this.cuts.add(cut);
            boolean hovered = cut.equals(this.cutAt(mouseX, mouseY));
            graphics.fill(cut.x, cut.y, cut.x + CUT_WIDTH, cut.y + CUT_HEIGHT, hovered ? HubStyle.CARD_HOVER : HubStyle.CARD);
            HubStyle.border(graphics, cut.x, cut.y, CUT_WIDTH, CUT_HEIGHT, hovered ? HubStyle.ACCENT : 0xFF22242C);
            graphics.text(this.font, String.valueOf(i + 1), cut.x + 5, cut.y + 4, HubStyle.TEXT, false);
            graphics.text(this.font, String.format(java.util.Locale.ROOT, "%.1f s", cut.tick / 20.0), cut.x + 5, cut.y + 15, HubStyle.FAINT, false);
            int flag = cut.x + CUT_WIDTH - 8;
            for (ReviewNote note : notes) {
                if (note.status != ReviewNote.Status.OK && shots.at(note.tick) == i && flag > cut.x + 14) {
                    graphics.fill(flag, cut.y + 4, flag + 5, cut.y + 11, note.kind.colour);
                    flag -= 7;
                }
            }
            if (hovered) {
                List<Component> lines = new ArrayList<>();
                for (ReviewNote note : notes) {
                    if (note.status != ReviewNote.Status.OK && shots.at(note.tick) == i) {
                        lines.add(Component.literal(HubStyle.fit(this.font, note.number + ". " + (note.latest().isBlank() ? I18n.get(note.kind.key()) : note.latest()), 240)));
                    }
                }
                lines.add(Component.translatable("flashback.review.shots.hint").withStyle(ChatFormatting.GRAY));
                graphics.setComponentTooltipForNextFrame(this.font, lines, mouseX, mouseY);
            }
        }
        return y + (shots.count() + columns - 1) / columns * (CUT_HEIGHT + 4) + 6;
    }

    /** Returns where the next thing goes. */
    private int drawShots(GuiGraphicsExtractor graphics, int x, int y) {
        y = this.drawHeading(graphics, "flashback.tiktok.shots", this.shots.size(), x, y);
        if (this.shots.isEmpty()) {
            graphics.text(this.font, HubStyle.fit(this.font, I18n.get("flashback.tiktok.shots.none"), this.detailWidth), x, y, HubStyle.FAINT, false);
            return y + LINE_HEIGHT;
        }
        int columns = Mth.clamp((this.detailWidth + GAP) / (96 + GAP), 1, 8);
        int width = (this.detailWidth - GAP * (columns - 1)) / columns;
        int thumbHeight = width * 9 / 16;
        int rowHeight = thumbHeight + this.font.lineHeight + 10;
        for (int i = 0; i < this.shots.size(); i++) {
            HubEntry shot = this.shots.get(i);
            int shotX = x + i % columns * (width + GAP);
            int shotY = y + i / columns * rowHeight;
            if (shotY + rowHeight < this.bodyY || shotY >= this.footerTop) {
                continue;
            }
            boolean broken = shot.isBroken();
            this.drawThumbnail(graphics, shot, shotX, shotY, width, thumbHeight);
            HubStyle.border(graphics, shotX, shotY, width, thumbHeight, broken ? HubStyle.ERROR : 0xFF22242C);
            if (broken) {
                HubStyle.badge(graphics, this.font, HubStyle.fit(this.font, I18n.get(shot.missing
                    ? "flashback.project_hub.badge.missing" : "flashback.project_hub.badge.incompatible"), width - 12), shotX + 3, shotY + 3, false, HubStyle.ERROR);
            } else if (shot.duration != null) {
                HubStyle.badge(graphics, this.font, shot.duration, shotX + width - 3, shotY + thumbHeight - this.font.lineHeight - 4, true, HubStyle.TEXT);
            }
            graphics.text(this.font, HubStyle.fit(this.font, (i + 1) + ". " + shot.shotName(), width), shotX, shotY + thumbHeight + 3,
                broken ? HubStyle.ERROR : HubStyle.TEXT, false);
        }
        return y + (this.shots.size() + columns - 1) / columns * rowHeight + 4;
    }

    private int drawItems(GuiGraphicsExtractor graphics, String headingKey, List<VersionContent.Item> items, int x, int y, int width) {
        y = this.drawHeading(graphics, headingKey, items.size(), x, y);
        if (items.isEmpty()) {
            graphics.text(this.font, HubStyle.fit(this.font, I18n.get(headingKey + ".none"), width), x, y, HubStyle.FAINT, false);
            return y + LINE_HEIGHT;
        }
        for (VersionContent.Item item : items) {
            graphics.fill(x, y, x + width, y + LINE_HEIGHT - 2, HubStyle.CARD);
            graphics.fill(x + 5, y + 5, x + 11, y + 11, item.on() ? item.colour() : HubStyle.FAINT);
            String name = item.on() ? item.name() : I18n.get("flashback.tiktok.off", item.name());
            graphics.text(this.font, HubStyle.fit(this.font, name, width - 22), x + 17, y + 4, item.on() ? HubStyle.TEXT : HubStyle.FAINT, false);
            y += LINE_HEIGHT;
        }
        return y;
    }
}
