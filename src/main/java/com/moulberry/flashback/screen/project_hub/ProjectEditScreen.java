package com.moulberry.flashback.screen.project_hub;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.FlashbackSystemToasts;
import com.moulberry.flashback.RegistryMetaHelper;
import com.moulberry.flashback.project.ProjectEditorState;
import com.moulberry.flashback.project.ProjectTimeline;
import com.moulberry.flashback.convert.ReplayConversion;
import com.moulberry.flashback.project.ItemTags;
import com.moulberry.flashback.project.ReplayProject;
import com.moulberry.flashback.project.TikToks;
import com.moulberry.flashback.screen.ReplaySummary;
import com.moulberry.flashback.screen.select_replay.PendingSelectionEntry;
import com.moulberry.flashback.screen.select_replay.ReplaySelectionList;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.LoadingDotsText;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Makes or changes a project: its name and which recordings it has, in which order. On the left what is in the
 * project, on the right every recording; a click on one puts it in or takes it out.
 */
public class ProjectEditScreen extends Screen {
    private static final int ROW_HEIGHT = 24;
    private static final int BUTTON_HEIGHT = 20;
    private static final int ICON_WIDTH = 15;
    private static final int GAP = 8;

    /** A recording in the project. {@code origin}: its place in the saved project, -1 when just added. */
    private record Item(ReplayProject.Recording recording, @Nullable ReplaySummary summary, int origin) {
        boolean is(ReplaySummary other) {
            return this.summary != null ? this.summary.getPath().equals(other.getPath())
                : this.recording.uuid() != null && this.recording.uuid().equals(other.getReplayMetadata().replayIdentifier);
        }
    }

    private final ProjectHubScreen hub;
    private final ReplayProject project;
    private final boolean isNew;
    private final LinkedHashMap<String, LinkedHashSet<String>> currentNamespaces;
    private final List<ReplaySummary> startWith;
    /** The TikTok this project is a version of. The name follows from it, so its field takes the version's note instead. */
    @Nullable
    private final TikToks.TikTok tiktok;
    private final String note;

    private final List<Item> items = new ArrayList<>();
    private List<HubEntry> recordings = List.of();
    private Map<UUID, HubEntry> recordingsById = Map.of();
    private List<HubEntry> found = List.of();
    private boolean loading = true;
    private boolean started = false;
    /** The copy of a recording from an older version that was just made, to add once the list has been read again. */
    @Nullable
    private Path addWhenListed;

    private EditBox nameBox;
    private EditBox searchBox;
    private HubButton saveButton;
    private HubButton saveAndOpenButton;
    private HubButton cancelButton;
    private HubThumbnails thumbnails = new HubThumbnails();

    private int margin;
    private int columnWidth;
    private int rightX;
    private int listY;
    private int listHeight;
    private int footerTop;
    private double leftScroll;
    private double rightScroll;
    /** A row of the project that is being dragged to another place, -1 when none is. */
    private int draggedRow = -1;

    private ProjectEditScreen(ProjectHubScreen hub, ReplayProject project, boolean isNew, List<ReplaySummary> startWith,
                              Component title, @Nullable TikToks.TikTok tiktok, String note) {
        super(title);
        this.tiktok = tiktok;
        this.note = note;
        this.hub = hub;
        this.project = project;
        this.isNew = isNew;
        this.startWith = startWith;
        this.currentNamespaces = RegistryMetaHelper.calculateNamespacesForRegistries();
    }

    /** {@code project} may be a version of a TikTok: it is edited as one then. */
    public static ProjectEditScreen edit(ProjectHubScreen hub, ReplayProject project) {
        TikToks.TikTok tiktok = hub.tiktoks().of(project.uuid);
        if (tiktok != null) {
            return editVersion(hub, project, tiktok, tiktok.version(project.uuid));
        }
        return new ProjectEditScreen(hub, project, false, List.of(), Component.translatable("flashback.project.edit.title"), null, "");
    }

    static ProjectEditScreen editVersion(ProjectHubScreen hub, ReplayProject project, TikToks.TikTok tiktok, TikToks.Version version) {
        return new ProjectEditScreen(hub, project, false, List.of(),
            Component.translatable("flashback.tiktok.edit_title", tiktok.name(), version.number()), tiktok, version.note());
    }

    /** The next version of a TikTok. It only becomes one when it is saved. */
    static ProjectEditScreen createVersion(ProjectHubScreen hub, TikToks.TikTok tiktok, List<ReplaySummary> startWith) {
        int number = tiktok.nextNumber();
        return new ProjectEditScreen(hub, ReplayProject.create(TikTokScreen.projectName(tiktok, number)), true, startWith,
            Component.translatable("flashback.tiktok.edit_title", tiktok.name(), number), tiktok, "");
    }

    // ---- What projects and recordings have in common ----

    static boolean sameVersion(ReplaySummary a, ReplaySummary b) {
        return a.getReplayMetadata().protocolVersion == b.getReplayMetadata().protocolVersion
            && a.getReplayMetadata().dataVersion == b.getReplayMetadata().dataVersion;
    }

    @Nullable
    static LinkedHashMap<String, LinkedHashSet<String>> mismatchedNamespaces(List<ReplaySummary> summaries) {
        for (ReplaySummary summary : summaries) {
            if (summary != null && summary.hasNamespaceMismatch()) {
                return summary.getReplayMetadata().namespacesForRegistries;
            }
        }
        return null;
    }

    /** The recordings of a project in order, null for one that is gone. Reads the disk for those not in {@code known}. */
    static List<ReplaySummary> findRecordings(ReplayProject project, List<ReplaySummary> known,
                                              LinkedHashMap<String, LinkedHashSet<String>> namespaces) {
        List<ReplaySummary> list = new ArrayList<>();
        for (ReplayProject.Recording recording : project.recordings) {
            Path path = recording.path();
            ReplaySummary match = null;
            for (ReplaySummary summary : known) {
                if (summary.getPath().normalize().equals(path)) {
                    match = summary;
                    break;
                }
            }
            if (match == null && Files.isRegularFile(path)) {
                match = ReplaySelectionList.readReplay(path, namespaces);
            }
            if (match == null && recording.uuid() != null) {
                // Renamed or moved outside the game
                for (ReplaySummary summary : known) {
                    if (recording.uuid().equals(summary.getReplayMetadata().replayIdentifier)) {
                        match = summary;
                        break;
                    }
                }
            }
            list.add(match);
        }
        return list;
    }

    // ---- Setup ----

    @Override
    protected void init() {
        if (!this.started) {
            this.started = true;
            this.load();
        }

        this.margin = this.width < 420 ? 6 : 12;
        this.columnWidth = (this.width - this.margin * 2 - GAP) / 2;
        this.rightX = this.margin + this.columnWidth + GAP;
        this.footerTop = this.height - 30;
        this.listY = 64;
        this.listHeight = Math.max(ROW_HEIGHT, this.footerTop - 6 - this.listY);

        int fieldY = 24;
        EditBox previousName = this.nameBox;
        this.nameBox = new EditBox(this.font, this.margin + 6, fieldY + 5, this.columnWidth - 12, 10, previousName, Component.translatable(this.nameKey()));
        this.nameBox.setBordered(false);
        this.nameBox.setTextColor(HubStyle.TEXT);
        this.nameBox.setMaxLength(this.tiktok != null ? TikToks.MAX_NOTE_LENGTH : ReplayProject.MAX_NAME_LENGTH);
        if (previousName == null) {
            this.nameBox.setValue(this.tiktok != null ? this.note : this.project.name);
            if (this.isNew) {
                // Typing right away replaces the suggested name
                this.nameBox.moveCursorToEnd(false);
                this.nameBox.setHighlightPos(0);
            }
        }
        this.nameBox.setResponder(text -> this.updateButtons());
        this.addRenderableWidget(this.nameBox);

        this.searchBox = new EditBox(this.font, this.rightX + 6, fieldY + 5, this.columnWidth - 12, 10, this.searchBox, Component.translatable("flashback.project.edit.search"));
        this.searchBox.setBordered(false);
        this.searchBox.setTextColor(HubStyle.TEXT);
        this.searchBox.setMaxLength(64);
        this.searchBox.setResponder(text -> this.updateFound());
        this.addRenderableWidget(this.searchBox);

        this.cancelButton = this.addRenderableWidget(new HubButton(HubButton.Style.SECONDARY, CommonComponents.GUI_CANCEL, this::onClose));
        this.saveButton = this.addRenderableWidget(new HubButton(HubButton.Style.SECONDARY, Component.translatable("flashback.project.edit.save"), () -> this.save(false)));
        this.saveAndOpenButton = this.addRenderableWidget(new HubButton(HubButton.Style.PRIMARY, Component.translatable("flashback.project.edit.save_and_open"), () -> this.save(true)));
        int y = this.footerTop + 5;
        int right = this.width - this.margin;
        int openWidth = this.font.width(this.saveAndOpenButton.getMessage()) + 22;
        int saveWidth = this.font.width(this.saveButton.getMessage()) + 18;
        this.saveAndOpenButton.place(right - openWidth, y, openWidth, BUTTON_HEIGHT);
        this.saveButton.place(right - openWidth - 6 - saveWidth, y, saveWidth, BUTTON_HEIGHT);
        this.cancelButton.place(this.margin, y, this.font.width(this.cancelButton.getMessage()) + 18, BUTTON_HEIGHT);

        this.updateFound();
        this.updateButtons();
    }

    private String nameKey() {
        return this.tiktok != null ? "flashback.tiktok.note" : "flashback.project.edit.name";
    }

    @Override
    protected void setInitialFocus() {
        this.setInitialFocus(this.isNew ? this.nameBox : this.searchBox);
    }

    @Override
    public void added() {
        this.thumbnails.close();
        this.thumbnails = new HubThumbnails();
        if (this.addWhenListed != null) {
            this.listAgain();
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

    /** Every recording, also those in folders inside the replays folder. */
    private void load() {
        for (ReplaySummary summary : this.startWith) {
            this.items.add(new Item(ReplayProject.Recording.of(summary.getPath(), summary.getReplayMetadata()), summary, -1));
        }
        LinkedHashMap<String, LinkedHashSet<String>> namespaces = this.currentNamespaces;
        record Loaded(List<HubEntry> recordings, List<ReplaySummary> inProject) {}
        this.listRecordings().thenApplyAsync(entries ->
            new Loaded(entries, findRecordings(this.project, entries.stream().map(entry -> entry.summary).toList(), namespaces)),
            Util.backgroundExecutor()).whenCompleteAsync((loaded, error) -> {
            this.loading = false;
            if (error != null) {
                Flashback.LOGGER.error("Failed to read the recordings", error);
                // Saving must never drop recordings only because they could not be read
                for (int i = 0; i < this.project.recordings.size(); i++) {
                    this.items.add(i, new Item(this.project.recordings.get(i), null, i));
                }
            } else {
                this.setRecordings(loaded.recordings());
                List<Item> saved = new ArrayList<>();
                for (int i = 0; i < this.project.recordings.size(); i++) {
                    ReplaySummary summary = loaded.inProject().get(i);
                    ReplayProject.Recording recording = this.project.recordings.get(i);
                    // What was trimmed in the editor stays trimmed
                    saved.add(new Item(summary == null ? recording
                        : ReplayProject.Recording.of(summary.getPath(), summary.getReplayMetadata())
                            .withCuts(recording.cuts()), summary, i));
                }
                this.items.addAll(0, saved);
            }
            if (this.saveButton != null) {
                this.updateFound();
                this.updateButtons();
            }
        }, this.minecraft);
    }

    private void setRecordings(List<HubEntry> entries) {
        this.recordings = entries;
        // Found by their tags too
        ItemTags tags = ItemTags.load();
        Map<UUID, HubEntry> byId = new HashMap<>();
        for (HubEntry entry : entries) {
            entry.tags = tags.of(entry.groupKey());
            byId.putIfAbsent(entry.summary.getReplayMetadata().replayIdentifier, entry);
        }
        this.recordingsById = byId;
    }

    /** After a copy of an older recording was made: reads the list again and puts the copy into the project. */
    private void listAgain() {
        this.listRecordings().whenCompleteAsync((entries, error) -> {
            Path wanted = this.addWhenListed;
            this.addWhenListed = null;
            if (error != null) {
                Flashback.LOGGER.error("Failed to read the recordings", error);
                return;
            }
            this.setRecordings(entries);
            if (wanted != null) {
                Path normal = wanted.toAbsolutePath().normalize();
                for (HubEntry entry : entries) {
                    if (entry.summary.getPath().toAbsolutePath().normalize().equals(normal) && this.indexInProject(entry.summary) < 0) {
                        this.toggle(entry.summary);
                        break;
                    }
                }
            }
            if (this.saveButton != null) {
                this.updateFound();
                this.updateButtons();
            }
        }, this.minecraft);
    }

    /** The copy for this version that was made of a recording from an older one, or null. */
    @Nullable
    private HubEntry copyOf(ReplaySummary summary) {
        if (!summary.isConvertible()) {
            return null;
        }
        HubEntry copy = this.recordingsById.get(ReplayConversion.copyId(summary.getReplayMetadata().replayIdentifier));
        return copy != null && copy.summary.canOpen() ? copy : null;
    }

    private CompletableFuture<List<HubEntry>> listRecordings() {
        LinkedHashMap<String, LinkedHashSet<String>> namespaces = this.currentNamespaces;
        return CompletableFuture.supplyAsync(() -> {
            List<CompletableFuture<List<PendingSelectionEntry>>> lists = new ArrayList<>();
            Path folder = Flashback.getReplayFolder();
            lists.add(ReplaySelectionList.loadReplays(folder, namespaces));
            if (Files.isDirectory(folder)) {
                try (DirectoryStream<Path> children = Files.newDirectoryStream(folder, Files::isDirectory)) {
                    for (Path child : children) {
                        lists.add(ReplaySelectionList.loadReplays(child, namespaces));
                    }
                } catch (IOException e) {
                    Flashback.LOGGER.error("Unable to list the folders of recordings", e);
                }
            }
            return lists;
        }, Util.backgroundExecutor()).thenCompose(lists ->
            CompletableFuture.allOf(lists.toArray(CompletableFuture[]::new)).thenApply(done -> {
                List<PendingSelectionEntry> all = new ArrayList<>();
                lists.forEach(list -> all.addAll(list.join()));
                return all;
            })
        ).thenApplyAsync(list -> {
            var config = Flashback.getConfig();
            list.sort(config.internal.replaySorting.comparator(config.internal.sortDescending));
            List<HubEntry> entries = new ArrayList<>();
            for (PendingSelectionEntry pending : list) {
                HubEntry entry = HubEntry.of(pending);
                if (entry != null && entry.summary != null) entries.add(entry);
            }
            return entries;
        }, Util.backgroundExecutor());
    }

    private void updateFound() {
        HubQuery query = HubQuery.parse(this.searchBox.getValue());
        // A recording from an older version steps aside once its copy for this version exists
        this.found = this.recordings.stream().filter(entry -> entry.matches(query) && this.copyOf(entry.summary) == null).toList();
        this.clampScroll();
    }

    private void updateButtons() {
        // A project may be saved empty, like a new folder: recordings can be dragged onto it later
        boolean valid = !this.loading && (this.tiktok != null || !this.nameBox.getValue().isBlank());
        this.saveButton.active = valid;
        this.saveAndOpenButton.active = valid && !this.items.isEmpty() && this.items.stream().allMatch(item -> item.summary() != null && item.summary().canOpen());
        this.clampScroll();
    }

    // ---- Changing the project ----

    private int indexInProject(ReplaySummary summary) {
        for (int i = 0; i < this.items.size(); i++) {
            if (this.items.get(i).is(summary)) {
                return i;
            }
        }
        return -1;
    }

    /** Why this recording can't be added, or null when it can. */
    @Nullable
    private Component refusal(ReplaySummary summary) {
        if (summary.isConvertible()) {
            // Copied for this version when it is added
            return null;
        }
        if (!summary.canOpen()) {
            return summary.getHoverInfo();
        }
        for (Item item : this.items) {
            if (item.summary() != null && !sameVersion(item.summary(), summary)) {
                return Component.translatable("flashback.project.error.versions",
                    item.summary().getReplayName(), ReplayProject.versionName(item.summary().getReplayMetadata()),
                    summary.getReplayName(), ReplayProject.versionName(summary.getReplayMetadata()));
            }
        }
        return null;
    }

    private void toggle(ReplaySummary summary) {
        if (summary.isConvertible()) {
            Path original = summary.getPath();
            this.minecraft.gui.setScreen(new ConvertReplayScreen(this, List.of(original),
                copies -> this.addWhenListed = copies.get(original)));
            return;
        }
        int index = this.indexInProject(summary);
        if (index >= 0) {
            this.items.remove(index);
        } else if (this.refusal(summary) == null) {
            this.items.add(new Item(ReplayProject.Recording.of(summary.getPath(), summary.getReplayMetadata()), summary, this.savedIndex(summary)));
            this.leftScroll = Double.MAX_VALUE;
        }
        this.updateButtons();
    }

    /** Taken out and put back before saving: it is still the same recording, with its keyframes. */
    private int savedIndex(ReplaySummary summary) {
        String file = ReplayProject.Recording.of(summary.getPath(), summary.getReplayMetadata()).file();
        for (int i = 0; i < this.project.recordings.size(); i++) {
            int index = i;
            if (this.project.recordings.get(i).file().equals(file) && this.items.stream().noneMatch(item -> item.origin() == index)) {
                return i;
            }
        }
        return -1;
    }

    private void move(int index, int delta) {
        int target = index + delta;
        if (target >= 0 && target < this.items.size()) {
            Collections.swap(this.items, index, target);
        }
    }

    private void save(boolean open) {
        int[] lengths = this.items.stream().mapToInt(item -> item.recording().ticks()).toArray();
        int[] origins = this.items.stream().mapToInt(Item::origin).toArray();
        ProjectTimeline timeline = new ProjectTimeline(this.project.lengths(), lengths, origins);
        int removed = 0;
        if (!this.isNew && !timeline.changesNothing()) {
            removed = ProjectEditorState.countRemoved(this.project, timeline);
        }
        if (removed == 0) {
            this.save(open, timeline);
            return;
        }
        this.minecraft.gui.setScreen(new ConfirmScreen(accepted -> {
            if (accepted) {
                this.save(open, timeline);
            } else {
                this.minecraft.gui.setScreen(this);
            }
        }, Component.translatable("flashback.project.edit.keyframes_question"),
            Component.translatable("flashback.project.edit.keyframes_explanation", removed),
            Component.translatable("flashback.project.edit.save"), CommonComponents.GUI_CANCEL));
    }

    private void save(boolean open, ProjectTimeline timeline) {
        List<ReplayProject.Recording> before = List.copyOf(this.project.recordings);
        String nameBefore = this.project.name;
        try {
            if (this.tiktok == null) this.project.name = this.nameBox.getValue().trim();
            this.project.modified = System.currentTimeMillis();
            this.project.recordings.clear();
            this.items.forEach(item -> this.project.recordings.add(item.recording()));
            this.project.save();
            if (!this.isNew) {
                ProjectEditorState.rearrange(this.project, timeline);
            }
        } catch (IOException | RuntimeException e) {
            Flashback.LOGGER.error("Unable to save project {}", this.project.uuid, e);
            this.project.name = nameBefore;
            this.project.recordings.clear();
            this.project.recordings.addAll(before);
            SystemToast.add(this.minecraft.gui.toastManager(), FlashbackSystemToasts.RECORDING_TOAST,
                Component.translatable("flashback.project.edit.save_failed"), Component.literal(e.toString()));
            this.minecraft.gui.setScreen(this);
            return;
        }
        if (this.tiktok != null) {
            this.hub.saveVersion(this.tiktok.id, this.project.uuid, this.nameBox.getValue());
        }
        this.hub.selectProject(this.project.uuid);
        if (open) {
            HubActions.open(this.hub, this.project.file(), this.currentNamespaces,
                mismatchedNamespaces(this.items.stream().map(Item::summary).filter(Objects::nonNull).toList()));
        } else {
            this.minecraft.gui.setScreen(this.hub);
        }
    }

    // ---- Input ----

    private boolean inList(double y) {
        return y >= this.listY && y < this.listY + this.listHeight;
    }

    private boolean inLeft(double x) {
        return x >= this.margin && x < this.margin + this.columnWidth;
    }

    private boolean inRight(double x) {
        return x >= this.rightX && x < this.rightX + this.columnWidth;
    }

    /** The row under the mouse in a list, -1 when there is none. */
    private int rowAt(double y, double scroll, int size) {
        if (!this.inList(y)) {
            return -1;
        }
        int row = (int) ((y - this.listY + scroll) / ROW_HEIGHT);
        return row >= 0 && row < size ? row : -1;
    }

    /** 1: up, 2: down, 3: take out, 0: the rest of the row. */
    private int iconAt(double x) {
        double fromRight = this.margin + this.columnWidth - 4 - x;
        return fromRight < 0 ? 0 : fromRight < ICON_WIDTH ? 3 : fromRight < ICON_WIDTH * 2 ? 2 : fromRight < ICON_WIDTH * 3 ? 1 : 0;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        if (event.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT || this.loading) {
            return false;
        }
        if (this.inLeft(event.x())) {
            int row = this.rowAt(event.y(), this.leftScroll, this.items.size());
            if (row >= 0) {
                switch (this.iconAt(event.x())) {
                    case 1 -> this.move(row, -1);
                    case 2 -> this.move(row, 1);
                    case 3 -> this.items.remove(row);
                    default -> this.draggedRow = row;
                }
                this.updateButtons();
                return true;
            }
        } else if (this.inRight(event.x())) {
            int row = this.rowAt(event.y(), this.rightScroll, this.found.size());
            if (row >= 0) {
                this.toggle(this.found.get(row).summary);
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (this.draggedRow >= 0) {
            int target = Mth.clamp((int) Math.floor((event.y() - this.listY + this.leftScroll) / ROW_HEIGHT), 0, this.items.size() - 1);
            if (target != this.draggedRow) {
                this.items.add(target, this.items.remove(this.draggedRow));
                this.draggedRow = target;
            }
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (this.draggedRow >= 0) {
            this.draggedRow = -1;
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        if (this.inLeft(x)) {
            this.leftScroll -= scrollY * ROW_HEIGHT;
        } else {
            this.rightScroll -= scrollY * ROW_HEIGHT;
        }
        this.clampScroll();
        return true;
    }

    private void clampScroll() {
        this.leftScroll = Mth.clamp(this.leftScroll, 0, Math.max(0, this.items.size() * ROW_HEIGHT - this.listHeight));
        this.rightScroll = Mth.clamp(this.rightScroll, 0, Math.max(0, this.found.size() * ROW_HEIGHT - this.listHeight));
    }

    // ---- Drawing ----

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, this.width, this.height, HubStyle.BACKGROUND_TOP, HubStyle.BACKGROUND_BOTTOM);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.text(this.font, this.title.copy().withStyle(ChatFormatting.BOLD), this.margin, 9, HubStyle.TEXT, false);
        HubStyle.searchField(graphics, this.font, this.nameBox, this.nameKey(), this.margin, 24, this.columnWidth);
        HubStyle.searchField(graphics, this.font, this.searchBox, "flashback.project.edit.search", this.rightX, 24, this.columnWidth);

        int ticks = this.items.stream().mapToInt(item -> item.recording().playedTicks()).sum();
        String length = HubEntry.duration(ticks);
        String heading = I18n.get("flashback.project.edit.in_project", this.items.size()) + (length == null ? "" : "  ·  " + length);
        graphics.text(this.font, HubStyle.fit(this.font, heading, this.columnWidth), this.margin, 50, HubStyle.ACCENT, false);
        graphics.text(this.font, HubStyle.fit(this.font, I18n.get("flashback.project.edit.all_recordings"), this.columnWidth), this.rightX, 50, HubStyle.MUTED, false);

        this.drawPanel(graphics, this.margin);
        this.drawPanel(graphics, this.rightX);
        this.drawProjectRows(graphics, mouseX, mouseY);
        this.drawRecordingRows(graphics, mouseX, mouseY);

        graphics.fill(0, this.footerTop - 1, this.width, this.footerTop, HubStyle.LINE);
        graphics.fill(0, this.footerTop, this.width, this.height, HubStyle.BAR);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    private void drawPanel(GuiGraphicsExtractor graphics, int x) {
        graphics.fill(x, this.listY, x + this.columnWidth, this.listY + this.listHeight, 0xFF0B0C10);
        HubStyle.border(graphics, x - 1, this.listY - 1, this.columnWidth + 2, this.listHeight + 2, HubStyle.LINE);
    }

    private void drawMessage(GuiGraphicsExtractor graphics, int x, Component message) {
        int y = this.listY + 12;
        for (var line : this.font.split(message, this.columnWidth - 20)) {
            graphics.text(this.font, line, x + 10, y, HubStyle.MUTED, false);
            y += this.font.lineHeight + 2;
        }
    }

    private void drawProjectRows(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int x = this.margin;
        if (this.items.isEmpty()) {
            this.drawMessage(graphics, x, this.loading ? Component.literal(LoadingDotsText.get(Util.getMillis()))
                : Component.translatable("flashback.project.edit.empty"));
            return;
        }
        int hovered = this.inLeft(mouseX) && this.draggedRow < 0 ? this.rowAt(mouseY, this.leftScroll, this.items.size()) : -1;
        graphics.enableScissor(x, this.listY, x + this.columnWidth, this.listY + this.listHeight);
        for (int i = 0; i < this.items.size(); i++) {
            int y = this.listY + i * ROW_HEIGHT - (int) this.leftScroll;
            if (y + ROW_HEIGHT <= this.listY || y >= this.listY + this.listHeight) {
                continue;
            }
            Item item = this.items.get(i);
            graphics.fill(x, y, x + this.columnWidth, y + ROW_HEIGHT - 1, i == this.draggedRow ? HubStyle.CARD_SELECTED : i == hovered ? HubStyle.CARD_HOVER : HubStyle.CARD);
            graphics.fill(x, y, x + 3, y + ROW_HEIGHT - 1, HubStyle.ACCENT);
            String number = (i + 1) + ".";
            graphics.text(this.font, number, x + 8, y + 8, HubStyle.ACCENT, false);

            int iconsX = x + this.columnWidth - 4 - ICON_WIDTH * 3;
            int icon = i == hovered ? this.iconAt(mouseX) : 0;
            graphics.text(this.font, "▲", iconsX + 4, y + 8, i == 0 ? HubStyle.LINE : icon == 1 ? HubStyle.ACCENT : HubStyle.MUTED, false);
            graphics.text(this.font, "▼", iconsX + ICON_WIDTH + 4, y + 8, i == this.items.size() - 1 ? HubStyle.LINE : icon == 2 ? HubStyle.ACCENT : HubStyle.MUTED, false);
            graphics.text(this.font, "✖", iconsX + ICON_WIDTH * 2 + 4, y + 8, icon == 3 ? HubStyle.ERROR : HubStyle.MUTED, false);

            boolean broken = item.summary() == null || !item.summary().canOpen();
            String name = item.summary() != null ? item.summary().getReplayName() : item.recording().name();
            String duration = HubEntry.duration(item.recording().playedTicks());
            String detail = broken ? I18n.get("flashback.project.edit.missing") : duration == null ? "0:00" : duration;
            if (!broken && item.recording().isTrimmed()) {
                String whole = HubEntry.duration(item.recording().ticks());
                detail = I18n.get("flashback.project.edit.trimmed", detail, whole == null ? "0:00" : whole);
            }
            int textX = x + 24;
            int textWidth = iconsX - 4 - textX;
            graphics.text(this.font, HubStyle.fit(this.font, name, textWidth), textX, y + 3, broken ? HubStyle.ERROR : HubStyle.TEXT, false);
            graphics.text(this.font, HubStyle.fit(this.font, detail, textWidth), textX, y + 13, broken ? HubStyle.ERROR : HubStyle.MUTED, false);
        }
        graphics.disableScissor();
        this.drawScrollbar(graphics, x, this.leftScroll, this.items.size());
    }

    private void drawRecordingRows(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        int x = this.rightX;
        if (this.found.isEmpty()) {
            this.drawMessage(graphics, x, this.loading ? Component.literal(LoadingDotsText.get(Util.getMillis()))
                : Component.translatable(this.recordings.isEmpty() ? "flashback.project_hub.empty.recordings" : "flashback.project_hub.empty.search"));
            return;
        }
        int hovered = this.inRight(mouseX) ? this.rowAt(mouseY, this.rightScroll, this.found.size()) : -1;
        graphics.enableScissor(x, this.listY, x + this.columnWidth, this.listY + this.listHeight);
        for (int i = 0; i < this.found.size(); i++) {
            int y = this.listY + i * ROW_HEIGHT - (int) this.rightScroll;
            if (y + ROW_HEIGHT <= this.listY || y >= this.listY + this.listHeight) {
                continue;
            }
            HubEntry entry = this.found.get(i);
            int place = this.indexInProject(entry.summary);
            Component refusal = place >= 0 ? null : this.refusal(entry.summary);
            graphics.fill(x, y, x + this.columnWidth, y + ROW_HEIGHT - 1, place >= 0 ? HubStyle.CARD_SELECTED : i == hovered ? HubStyle.CARD_HOVER : HubStyle.CARD);

            // Tick box: its number in the project when it is in
            int boxY = y + 6;
            graphics.fill(x + 6, boxY, x + 17, boxY + 11, place >= 0 ? HubStyle.ACCENT : 0xFF0B0C10);
            HubStyle.border(graphics, x + 6, boxY, 11, 11, place >= 0 ? HubStyle.ACCENT : refusal != null ? HubStyle.LINE : HubStyle.FAINT);
            if (place >= 0) {
                String number = String.valueOf(place + 1);
                graphics.text(this.font, number, x + 12 - this.font.width(number) / 2, boxY + 2, HubStyle.ACCENT_DARK, false);
            }

            int thumbWidth = (ROW_HEIGHT - 3) * 16 / 9;
            int thumbX = x + 22;
            if (!this.thumbnails.draw(graphics, entry, thumbX, y + 1, thumbWidth, ROW_HEIGHT - 3)) {
                graphics.fillGradient(thumbX, y + 1, thumbX + thumbWidth, y + ROW_HEIGHT - 2, HubStyle.THUMB_EMPTY_TOP, HubStyle.THUMB_EMPTY_BOTTOM);
            }
            int textX = thumbX + thumbWidth + 5;
            int textWidth = x + this.columnWidth - 8 - textX;
            String detail = (entry.duration == null ? "" : entry.duration + "  ·  ") + entry.detail;
            if (entry.isConvertible()) {
                detail = I18n.get("flashback.project.edit.other_version", entry.versionLabel()) + "  ·  " + detail;
            }
            graphics.text(this.font, HubStyle.fit(this.font, entry.title, textWidth), textX, y + 3, refusal != null ? HubStyle.FAINT : HubStyle.TEXT, false);
            graphics.text(this.font, HubStyle.fit(this.font, detail, textWidth), textX, y + 13,
                refusal != null ? HubStyle.FAINT : entry.isConvertible() ? HubStyle.WARNING : HubStyle.MUTED, false);

            if (i == hovered && refusal != null) {
                graphics.setTooltipForNextFrame(this.font, this.font.split(refusal, 240), mouseX, mouseY);
            }
        }
        graphics.disableScissor();
        this.drawScrollbar(graphics, x, this.rightScroll, this.found.size());
    }

    private void drawScrollbar(GuiGraphicsExtractor graphics, int x, double scroll, int rows) {
        int content = rows * ROW_HEIGHT;
        if (content <= this.listHeight) {
            return;
        }
        int handle = Math.max(12, this.listHeight * this.listHeight / content);
        int handleY = this.listY + (int) ((this.listHeight - handle) * (scroll / (content - this.listHeight)));
        graphics.fill(x + this.columnWidth - 2, handleY, x + this.columnWidth, handleY + handle, 0xFF62666F);
    }
}
