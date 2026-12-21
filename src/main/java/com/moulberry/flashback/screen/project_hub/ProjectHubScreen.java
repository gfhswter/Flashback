package com.moulberry.flashback.screen.project_hub;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.FlashbackSystemToasts;
import com.moulberry.flashback.RegistryMetaHelper;
import com.moulberry.flashback.configuration.FlashbackConfigV1;
import com.moulberry.flashback.convert.ReplayConversion;
import com.moulberry.flashback.project.ItemTags;
import com.moulberry.flashback.project.ProjectEdits;
import com.moulberry.flashback.project.ReplayProject;
import com.moulberry.flashback.project.TikToks;
import com.moulberry.flashback.screen.EditReplayScreen;
import com.moulberry.flashback.screen.ReplaySummary;
import com.moulberry.flashback.screen.select_replay.NaturalOrderComparator;
import com.moulberry.flashback.screen.select_replay.PendingSelectionEntry;
import com.moulberry.flashback.screen.select_replay.ReplaySelectionList;
import com.moulberry.flashback.screen.select_replay.SelectReplayScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.LoadingDotsText;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import org.apache.commons.io.FileUtils;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The start of Flashback: the TikToks as cards, each with its versions inside ({@link TikTokScreen}). Under them, in
 * two folding rows, what belongs to no TikTok yet and what was put aside to be checked. The other tab lists the
 * recordings, with groups.
 * <p>
 * A project in no TikTok is shown like a folder: its recordings are inside it.
 */
public class ProjectHubScreen extends Screen {
    private enum Tab { TIKTOKS, RECORDINGS }

    /** A row over cards: none, a group of recordings, what is in no TikTok, what was put aside. */
    private enum Row { NONE, GROUP, LOOSE, REVIEW }

    private static final Identifier FOLDER_SPRITE = Flashback.createIdentifier("folder");
    private static final int GAP = 6;
    private static final int SCROLLBAR_SPACE = 7;
    private static final int HEADER_HEIGHT = 30;
    private static final int BUTTON_HEIGHT = 20;
    private static final int COMPACT_CARD_HEIGHT = 40;
    private static final int GROUP_ROW_HEIGHT = 16;
    private static final int GROUP_ICON_WIDTH = 16;
    private static final int CHIP_HEIGHT = 14;
    private static final int FILTER_ROW_HEIGHT = CHIP_HEIGHT + 4;

    /** Kept while the game runs: coming back from a replay lands where it was left. */
    private static Tab lastTab = Tab.TIKTOKS;
    /** Whether the list of recordings also has those that are in a project. */
    private static boolean showAssigned = true;
    private static final Pattern NUMBERED_NAME = Pattern.compile("(?i)tiktok (\\d{1,6})\\b.*");

    private final Screen lastScreen;
    private final LinkedHashMap<String, LinkedHashSet<String>> currentNamespaces;
    /** The project or recording to select once the lists are read. */
    @Nullable private String selectAfterLoad;
    /** The TikTok to go into once the lists are read, and which of its versions. */
    @Nullable private UUID reopenTikTok;
    @Nullable private UUID reopenVersion;

    private Tab tab = lastTab;
    private List<HubEntry> recordings = List.of();
    private List<HubEntry> projects = List.of();
    private final List<HubEntry> visible = new ArrayList<>();
    /** The groups shown as foldable rows above their cards. No groups: one section without a row. */
    private final List<Section> sections = new ArrayList<>();
    private final List<GroupRow> groupRows = new ArrayList<>();
    /** Where each card of {@link #visible} is: x on screen, y inside the scrolled content. */
    private int[] cardX = new int[0];
    private int[] cardY = new int[0];
    private int[] cardW = new int[0];
    private int[] cardH = new int[0];
    private int contentHeight;
    private ReplayGroups groups = ReplayGroups.load();
    private long tiktoksWritten = TikToks.lastWritten();
    private TikToks tiktoks = TikToks.load();
    private int checkTiktoks;
    private ItemTags tags = ItemTags.load();
    private HubQuery query = HubQuery.EMPTY;
    /** The project whose recordings are shown, like an opened folder. Null: the list of everything. */
    @Nullable private UUID inside;
    private List<HubEntry> insideEntries = List.of();
    private double insideScroll;
    /** For each recording that is in a project: the names of those projects. */
    private Map<Path, List<String>> projectsOf = Map.of();
    /** The row under the header: the tags in use, and the switch for recordings that are in projects. */
    private final List<Chip> chips = new ArrayList<>();
    private int filterRowHeight;
    private int crumbX;
    /** The card in focus: the main button, the info line and the arrows go from it. */
    @Nullable private String selectedKey;
    /** All selected cards (Ctrl+click, Shift+click, Ctrl+A). */
    private final LinkedHashSet<String> marked = new LinkedHashSet<>();
    /** Where Shift+click selects from. */
    @Nullable private String anchorKey;
    /** A pressed card: dragging it (or the selected cards with it) onto a group moves them there. */
    private int pressIndex = -1;
    private double pressX;
    private double pressY;
    private boolean releaseSelectsOne;
    private List<HubEntry> dragged = List.of();
    private final double[] scrollByTab = new double[Tab.values().length];
    private boolean loading = true;
    /** The lists were read at least once. */
    private boolean loaded = false;
    private boolean loadFailed = false;
    private int loadGeneration = 0;
    private boolean needsReload = true;
    /** The recordings by their id, to find the copy that was made of one from an older version. */
    private Map<UUID, HubEntry> recordingsById = Map.of();
    /** Runs once, when the list has been read again (after copies of recordings were made). */
    @Nullable
    private Runnable afterLoad;
    private HubThumbnails thumbnails = new HubThumbnails();

    private EditBox searchBox;
    private final HubButton[] tabButtons = new HubButton[Tab.values().length];
    private HubButton openButton;
    private HubButton newTikTokButton;
    private HubButton toTikTokButton;
    private HubButton reviewButton;
    private HubButton groupButton;
    private HubButton tagButton;
    private HubButton leaveButton;
    private HubButton editButton;
    private HubButton deleteButton;
    private HubButton oldListButton;
    private HubButton backButton;

    private int margin;
    private int stripHeight;
    private int footerTop;
    private int searchX;
    private int searchY;
    private int searchWidth;
    private int infoX;
    private int infoY;
    private int infoRight;
    private int gridX;
    private int gridY;
    private int gridWidth;
    private int gridHeight;
    private int columns = 1;
    private int cardWidth;
    private int cardHeight;
    private int thumbHeight;
    private boolean compact;
    private boolean draggingScrollbar;

    /** {@code group} is null for the cards in no group and for every row that is not a group. */
    private record Section(Row row, @Nullable String group, int count, boolean collapsed, List<HubEntry> entries) {}

    /** {@code y} inside the scrolled content. */
    private record GroupRow(Row kind, @Nullable String group, int count, boolean collapsed, int y) {
        String label() {
            return switch (this.kind) {
                case LOOSE -> I18n.get("flashback.tiktok.loose");
                case REVIEW -> I18n.get("flashback.tiktok.review");
                default -> this.group == null ? I18n.get("flashback.project_hub.groups.ungrouped") : this.group;
            };
        }
    }

    /** {@code tag} null: the switch that also lists the recordings that are in projects. */
    private record Chip(@Nullable String tag, String label, int x, int width, boolean on) {}

    /** Where dragged cards would go: into a TikTok or a project, or else under a row ({@code group} null: out of their group). */
    private record Drop(@Nullable HubEntry card, Row row, @Nullable String group) {}

    public ProjectHubScreen(Screen lastScreen) {
        super(Component.translatable("flashback.project_hub.title"));
        this.lastScreen = lastScreen;
        this.currentNamespaces = RegistryMetaHelper.calculateNamespacesForRegistries();
    }

    /** The project to select when this screen shows up again. A version of a TikTok is shown in that TikTok. */
    public void selectProject(UUID uuid) {
        TikToks.TikTok tiktok = this.tiktoks.of(uuid);
        if (tiktok != null) {
            this.returnTo(tiktok.id, uuid);
        } else {
            this.selectAfterLoad = "project:" + uuid;
        }
    }

    // ---- TikToks ----

    TikToks tiktoks() {
        return this.tiktoks;
    }

    void saveTikToks() {
        if (!this.tiktoks.trySave()) {
            this.toast(Component.translatable("flashback.tiktok.save_failed"), null);
        }
        this.tiktoksWritten = TikToks.lastWritten();
    }

    /** Looks once a second if somebody else, like Claude, put a version into a TikTok. */
    boolean tiktoksChanged() {
        if (this.loading || ++this.checkTiktoks < 20) {
            return false;
        }
        this.checkTiktoks = 0;
        return TikToks.lastWritten() != this.tiktoksWritten;
    }

    /** When this screen shows up again it reads the lists and goes on into that TikTok. */
    void returnTo(UUID tiktok, @Nullable UUID version) {
        this.reopenTikTok = tiktok;
        this.reopenVersion = version;
    }

    /** Makes a project a version of a TikTok, or changes the note of one that already is. */
    void saveVersion(UUID tiktok, UUID project, String note) {
        // Read again: this can come long after the list was, from a copy that took its time
        this.tiktoksWritten = TikToks.lastWritten();
        this.tiktoks = TikToks.load();
        TikToks.TikTok target = this.tiktoks.get(tiktok);
        if (target == null) {
            return;
        }
        if (target.version(project) != null) {
            this.tiktoks.setNote(project, note);
        } else {
            this.tiktoks.add(target, project, note);
        }
        this.saveTikToks();
        if (this.minecraft != null && this.minecraft.gui.screen() == this) {
            this.reload();
        }
    }

    void openVersion(Screen from, HubEntry entry) {
        this.openProject(from, entry);
    }

    void renameTikTok(Screen returnTo, TikToks.TikTok tiktok) {
        this.minecraft.gui.setScreen(new GroupNameScreen(returnTo, Component.translatable("flashback.tiktok.rename_title"), tiktok.name(), name -> {
            TikToks.TikTok other = this.tiktoks.byName(name);
            if (other != null && other != tiktok) {
                return Component.translatable("flashback.tiktok.exists");
            }
            this.tiktoks.rename(tiktok, name);
            this.saveTikToks();
            this.minecraft.gui.setScreen(returnTo);
            return null;
        }, "flashback.tiktok.name", ReplayGroups.MAX_NAME_LENGTH, false));
    }

    /** "TikTok 10" after "TikTok 9". */
    private List<TikToks.TikTok> tiktoksByName() {
        List<TikToks.TikTok> list = new ArrayList<>(this.tiktoks.all());
        list.sort((a, b) -> NaturalOrderComparator.INSTANCE.compare(a.name(), b.name()));
        return list;
    }

    private Map<UUID, HubEntry> projectsById() {
        Map<UUID, HubEntry> byId = new HashMap<>();
        for (HubEntry entry : this.projects) byId.put(entry.project.project().uuid, entry);
        return byId;
    }

    private void enterTikTok(TikToks.TikTok tiktok, @Nullable UUID version) {
        this.minecraft.gui.setScreen(new TikTokScreen(this, tiktok, this.projectsById(), version));
    }

    /** "TikTok 4" after "TikTok 3: …". */
    private String nextTikTokName() {
        int highest = 0;
        for (TikToks.TikTok tiktok : this.tiktoks.all()) {
            Matcher matcher = NUMBERED_NAME.matcher(tiktok.name());
            if (matcher.matches()) highest = Math.max(highest, Integer.parseInt(matcher.group(1)));
        }
        return "TikTok " + (highest + 1);
    }

    /** What is selected becomes its first versions. */
    private void newTikTok() {
        List<HubEntry> chosen = this.loose(this.selectedEntries());
        this.minecraft.gui.setScreen(new GroupNameScreen(this, Component.translatable("flashback.tiktok.new_title"), this.nextTikTokName(), name -> {
            if (this.tiktoks.byName(name) != null) {
                return Component.translatable("flashback.tiktok.exists");
            }
            TikToks.TikTok tiktok = this.tiktoks.create(name);
            this.saveTikToks();
            this.putInto(tiktok, chosen);
            return null;
        }, "flashback.tiktok.name", ReplayGroups.MAX_NAME_LENGTH, false));
    }

    private void chooseTikTok() {
        List<HubEntry> chosen = this.loose(this.selectedEntries());
        if (!chosen.isEmpty()) {
            this.minecraft.gui.setScreen(new TikTokChooserScreen(this, this.tiktoksByName(), tiktok -> this.putInto(tiktok, chosen), this::newTikTok));
        }
    }

    /** Each project becomes a version, the recordings together one more. Goes on into the TikTok. */
    private void putInto(TikToks.TikTok tiktok, List<HubEntry> entries) {
        UUID last = null;
        for (HubEntry entry : entries) {
            if (entry.project != null) {
                last = entry.project.project().uuid;
                this.tiktoks.add(tiktok, last, entry.title);
            }
        }
        if (last != null) {
            this.saveTikToks();
        }
        UUID version = last;
        List<HubEntry> chosen = entries.stream().filter(entry -> entry.summary != null).toList();
        if (chosen.isEmpty()) {
            this.enterTikTok(tiktok, version);
        } else if (!this.needingCopy(chosen).isEmpty()) {
            this.convertThen(chosen, ready -> this.newVersion(tiktok.id, version, ready));
        } else {
            this.newVersion(tiktok.id, version, this.usable(chosen));
        }
    }

    private void newVersion(UUID id, @Nullable UUID chosen, List<HubEntry> recordings) {
        TikToks.TikTok tiktok = this.tiktoks.get(id);
        if (tiktok != null) {
            this.returnTo(id, chosen);
            this.minecraft.gui.setScreen(ProjectEditScreen.createVersion(this, tiktok,
                recordings.stream().map(entry -> entry.summary).filter(ReplaySummary::canOpen).toList()));
        }
    }

    /** Without TikToks and folders: what can go into a TikTok or be put aside. */
    private List<HubEntry> loose(List<HubEntry> entries) {
        return entries.stream().filter(entry -> entry.project != null || entry.summary != null).toList();
    }

    private boolean inReview(HubEntry entry) {
        return this.tiktoks.inReview(entry.groupKey());
    }

    private void setReview(List<HubEntry> entries, boolean aside) {
        for (HubEntry entry : entries) this.tiktoks.setReview(entry.groupKey(), aside);
        this.saveTikToks();
        this.rebuildVisible();
        this.updateActions();
    }

    /** Puts the selected cards aside; when all of them are there already, takes them back. */
    private void toggleReview() {
        List<HubEntry> entries = this.loose(this.selectedEntries());
        if (!entries.isEmpty()) {
            this.setReview(entries, !entries.stream().allMatch(this::inReview));
        }
    }

    // ---- Setup ----

    @Override
    public void added() {
        this.needsReload = true;
        this.thumbnails.close();
        this.thumbnails = new HubThumbnails();
    }

    @Override
    public void tick() {
        super.tick();
        if (this.tiktoksChanged()) {
            this.reload();
        }
    }

    @Override
    public void removed() {
        this.loadGeneration++;
        this.thumbnails.close();
    }

    @Override
    protected void init() {
        this.searchBox = new EditBox(this.font, 0, 0, 100, 10, this.searchBox, Component.translatable("flashback.project_hub.search"));
        this.searchBox.setBordered(false);
        this.searchBox.setTextColor(HubStyle.TEXT);
        this.searchBox.setMaxLength(64);
        this.searchBox.setResponder(text -> this.rebuildVisible());
        this.addRenderableWidget(this.searchBox);

        for (Tab value : Tab.values()) {
            this.tabButtons[value.ordinal()] = this.addRenderableWidget(new HubButton(HubButton.Style.TAB, CommonComponents.EMPTY, () -> this.switchTab(value)));
        }
        this.backButton = this.addRenderableWidget(new HubButton(HubButton.Style.SECONDARY, CommonComponents.GUI_BACK, this::onClose));
        this.oldListButton = this.addButton("flashback.project_hub.old_list", () -> this.minecraft.gui.setScreen(new SelectReplayScreen(this)));
        this.newTikTokButton = this.addButton("flashback.tiktok.new", this::newTikTok);
        this.toTikTokButton = this.addButton("flashback.tiktok.put_into", this::chooseTikTok);
        this.reviewButton = this.addButton("flashback.tiktok.aside", this::toggleReview);
        this.groupButton = this.addButton("flashback.project_hub.group", this::chooseGroup);
        this.tagButton = this.addButton("flashback.project_hub.tags", this::editTags);
        this.leaveButton = this.addRenderableWidget(new HubButton(HubButton.Style.TAB,
            Component.translatable("flashback.project_hub.leave"), this::leaveProject));
        this.editButton = this.addButton("flashback.project_hub.edit", this::editSelected);
        this.deleteButton = this.addButton("flashback.project_hub.delete", this::deleteSelected);
        this.openButton = this.addRenderableWidget(new HubButton(HubButton.Style.PRIMARY,
            Component.translatable("flashback.project_hub.open"), this::runPrimary));
        this.newTikTokButton.setTooltip(Tooltip.create(Component.translatable("flashback.tiktok.new.hint")));
        this.toTikTokButton.setTooltip(Tooltip.create(Component.translatable("flashback.tiktok.put_into.hint")));
        this.reviewButton.setTooltip(Tooltip.create(Component.translatable("flashback.tiktok.aside.hint")));
        this.groupButton.setTooltip(Tooltip.create(Component.translatable("flashback.project_hub.group.hint")));
        this.tagButton.setTooltip(Tooltip.create(Component.translatable("flashback.project_hub.tags.hint")));

        this.placeWidgets();
        this.rebuildVisible();
        if (this.needsReload) {
            this.needsReload = false;
            this.reload();
        }
    }

    private HubButton addButton(String key, Runnable action) {
        return this.addRenderableWidget(new HubButton(HubButton.Style.SECONDARY, Component.translatable(key), action));
    }

    @Override
    protected void setInitialFocus() {
        this.setInitialFocus(this.searchBox);
    }

    /** Out of an opened project first, then out of the screen. */
    @Override
    public void onClose() {
        if (this.inside != null) {
            this.leaveProject();
        } else {
            this.minecraft.gui.setScreen(this.lastScreen);
        }
    }

    // ---- Layout ----

    private void placeWidgets() {
        this.margin = this.width < 420 ? 6 : 12;
        this.stripHeight = this.height >= 300 ? 5 : 0;

        this.searchWidth = Mth.clamp(this.width * 30 / 100, 96, 220);
        this.searchX = this.width - this.margin - this.searchWidth;
        this.searchY = this.stripHeight + (HEADER_HEIGHT - 18) / 2;
        this.searchBox.setPosition(this.searchX + 6, this.searchY + 5);
        this.searchBox.setWidth(this.searchWidth - 12);

        boolean in = this.inside != null;
        int tabX = this.margin + (this.showWordmark() ? this.font.width(this.wordmark()) + 22 : 0);
        this.updateTabLabels();
        for (HubButton button : this.tabButtons) {
            int width = this.font.width(button.getMessage()) + 16;
            button.place(tabX, this.stripHeight + HEADER_HEIGHT - 22, width, 22);
            button.visible = !in;
            tabX += width + 2;
        }
        // Inside a project the tabs make room for the way back and the project's name
        int leaveWidth = this.font.width(this.leaveButton.getMessage()) + 16;
        int leaveX = this.margin + (this.showWordmark() ? this.font.width(this.wordmark()) + 22 : 0);
        this.leaveButton.place(leaveX, this.stripHeight + HEADER_HEIGHT - 22, leaveWidth, 22);
        this.leaveButton.visible = in;
        this.crumbX = leaveX + leaveWidth + 8;

        this.deleteButton.setMessage(Component.translatable(in ? "flashback.project_hub.remove_from_project" : "flashback.project_hub.delete"));
        this.editButton.setMessage(Component.translatable(in ? "flashback.project_hub.edit_project" : "flashback.project_hub.edit"));
        this.oldListButton.visible = !in;
        this.newTikTokButton.visible = !in;
        this.toTikTokButton.visible = !in;
        // Groups are for the recordings; the TikToks have the row of what was put aside
        HubButton sorting = this.tab == Tab.RECORDINGS ? this.groupButton : this.reviewButton;
        this.groupButton.visible = !in && sorting == this.groupButton;
        this.reviewButton.visible = !in && sorting == this.reviewButton;
        HubButton[] left = in ? new HubButton[]{this.backButton} : new HubButton[]{this.backButton, this.oldListButton};
        // From the right edge; the first and the last are the main actions and stay on top when two rows are needed
        HubButton[] right = in ? new HubButton[]{this.openButton, this.deleteButton, this.tagButton, this.editButton}
            : new HubButton[]{this.openButton, this.deleteButton, this.editButton, this.tagButton, sorting, this.toTikTokButton, this.newTikTokButton};
        int needed = this.margin * 2 + 130;
        for (HubButton button : left) needed += this.buttonWidth(button) + GAP;
        for (HubButton button : right) needed += this.buttonWidth(button) + GAP;
        boolean oneRow = needed <= this.width;

        int footerHeight = oneRow ? 32 : 56;
        this.footerTop = this.height - this.stripHeight - footerHeight;
        int rightEdge = this.width - this.margin;
        if (oneRow) {
            int y = this.footerTop + (footerHeight - BUTTON_HEIGHT) / 2;
            this.infoX = this.placeLeft(y, left) + 6;
            this.infoRight = this.placeRight(rightEdge, y, right) - 2;
            this.infoY = this.footerTop + 6;
        } else {
            // What is selected and the two main actions over the rest
            int topY = this.footerTop + 5;
            int bottomY = topY + BUTTON_HEIGHT + 4;
            this.infoX = this.margin;
            this.infoRight = this.placeRight(rightEdge, topY, right[0], right[right.length - 1]) - 2;
            this.infoY = topY + 1;
            this.placeLeft(bottomY, left);
            this.placeRight(rightEdge, bottomY, java.util.Arrays.copyOfRange(right, 1, right.length - 1));
        }

        this.gridX = this.margin;
        this.placeGrid();
        this.updateActions();
    }

    /** The row of tags and the cards under it. The row is only there when it has something to show. */
    private void placeGrid() {
        this.layoutChips();
        this.gridY = this.stripHeight + HEADER_HEIGHT + GAP + 1 + this.filterRowHeight;
        this.gridHeight = Math.max(20, this.footerTop - GAP - this.gridY);
        this.placeCards();
    }

    private void layoutChips() {
        this.chips.clear();
        int right = this.width - this.margin;
        if (this.inside == null && this.tab == Tab.RECORDINGS && !this.projectsOf.isEmpty()) {
            String label = I18n.get("flashback.project_hub.show_assigned");
            int width = this.font.width(label) + 22;
            right -= width;
            this.chips.add(new Chip(null, label, right, width, showAssigned));
            right -= GAP * 2;
        }
        int x = this.margin;
        for (Map.Entry<String, Integer> entry : this.tagCounts().entrySet()) {
            String label = "#" + entry.getKey() + " " + entry.getValue();
            int width = this.font.width(label) + 10;
            if (x + width > right) {
                break;
            }
            this.chips.add(new Chip(entry.getKey(), label, x, width, this.query.hasTag(entry.getKey())));
            x += width + 4;
        }
        this.filterRowHeight = this.chips.isEmpty() ? 0 : FILTER_ROW_HEIGHT;
    }

    private int chipY() {
        return this.stripHeight + HEADER_HEIGHT + 5;
    }

    @Nullable
    private Chip chipAt(double x, double y) {
        if (y >= this.chipY() && y < this.chipY() + CHIP_HEIGHT) {
            for (Chip chip : this.chips) {
                if (x >= chip.x() && x < chip.x() + chip.width()) return chip;
            }
        }
        return null;
    }

    private void clickChip(Chip chip) {
        if (chip.tag() == null) {
            showAssigned = !showAssigned;
            this.updateTabLabels();
            this.rebuildVisible();
        } else {
            // The search field shows what is filtered by, and the tag can be taken out there as well
            this.searchBox.setValue(HubQuery.toggleTag(this.searchBox.getValue(), chip.tag()));
        }
    }

    /** The open button says what it opens; its width fits either so the other buttons never jump. */
    private int buttonWidth(HubButton button) {
        if (button == this.openButton) {
            int widest = Math.max(this.font.width(I18n.get("flashback.project_hub.open")), this.font.width(I18n.get("flashback.project_hub.open_project")));
            return Math.max(widest, this.font.width(I18n.get("flashback.project_hub.convert", ReplayConversion.currentTarget().versionName()))) + 26;
        }
        if (button == this.reviewButton) {
            return Math.max(this.font.width(I18n.get("flashback.tiktok.aside")), this.font.width(I18n.get("flashback.tiktok.take_back"))) + 14;
        }
        return this.font.width(button.getMessage()) + 14;
    }

    private int placeLeft(int y, HubButton... buttons) {
        int x = this.margin;
        for (HubButton button : buttons) {
            int width = this.buttonWidth(button);
            button.place(x, y, width, BUTTON_HEIGHT);
            x += width + GAP;
        }
        return x;
    }

    private int placeRight(int right, int y, HubButton... buttons) {
        for (HubButton button : buttons) {
            int width = this.buttonWidth(button);
            button.place(right - width, y, width, BUTTON_HEIGHT);
            right -= width + GAP;
        }
        return right;
    }

    /** Cards use the full width, leaving room for the scrollbar only when the list doesn't fit. */
    private void placeCards() {
        this.placeCards(this.width - this.margin * 2);
        if (this.maxScroll() > 0) {
            this.placeCards(this.width - this.margin * 2 - SCROLLBAR_SPACE);
        }
        this.setScroll(this.scroll());
    }

    private void placeCards(int availableWidth) {
        this.gridWidth = availableWidth;
        int minCard = Mth.clamp(this.gridWidth / 6, 124, 320);
        int fit = (this.gridWidth + GAP) / (minCard + GAP);
        this.compact = fit < 2 || this.gridHeight < 150;
        if (this.compact) {
            this.columns = Math.max(1, (this.gridWidth + GAP) / (180 + GAP));
            this.cardWidth = (this.gridWidth - GAP * (this.columns - 1)) / this.columns;
            this.thumbHeight = COMPACT_CARD_HEIGHT - 6;
            this.cardHeight = COMPACT_CARD_HEIGHT;
        } else {
            this.columns = fit;
            this.cardWidth = (this.gridWidth - GAP * (this.columns - 1)) / this.columns;
            this.thumbHeight = this.cardWidth * 9 / 16;
            this.cardHeight = this.thumbHeight + this.captionHeight();
        }
        this.layoutContent();
    }

    /** Group rows and cards one under the other: each section starts a new row of cards. */
    private void layoutContent() {
        this.groupRows.clear();
        this.cardX = new int[this.visible.size()];
        this.cardY = new int[this.visible.size()];
        this.cardW = new int[this.visible.size()];
        this.cardH = new int[this.visible.size()];
        int y = 0;
        int index = 0;
        for (Section section : this.sections) {
            if (section.row() != Row.NONE) {
                if (y > 0) y += 4;
                this.groupRows.add(new GroupRow(section.row(), section.group(), section.count(), section.collapsed(), y));
                y += GROUP_ROW_HEIGHT + GAP;
            }
            if (section.collapsed() || section.entries().isEmpty()) {
                continue;
            }
            List<HubEntry> entries = section.entries();
            int columns = this.columns;
            int width = this.cardWidth;
            int height = this.cardHeight;
            if (!this.compact && entries.getFirst().tiktok != null) {
                // The films are upright, so their cards are too: narrower and taller
                int min = Mth.clamp(this.gridWidth / 7, 96, 220);
                columns = Math.max(2, (this.gridWidth + GAP) / (min + GAP));
                width = (this.gridWidth - GAP * (columns - 1)) / columns;
                height = this.tallThumbHeight(width) + this.captionHeight();
            }
            for (int i = 0; i < entries.size() && index < this.visible.size(); i++, index++) {
                this.cardX[index] = this.gridX + i % columns * (width + GAP);
                this.cardY[index] = y + i / columns * (height + GAP);
                this.cardW[index] = width;
                this.cardH[index] = height;
            }
            int rows = (entries.size() + columns - 1) / columns;
            y += rows * (height + GAP);
        }
        this.contentHeight = Math.max(0, y - GAP);
    }

    /** The name and the line under it. */
    private int captionHeight() {
        return this.font.lineHeight * 2 + 11;
    }

    /** 3:4, but never so tall that the name of the card does not fit in the list. */
    private int tallThumbHeight(int width) {
        return Math.max(60, Math.min(width * 4 / 3, this.gridHeight - this.captionHeight() - GAP));
    }

    private boolean showWordmark() {
        return this.width >= 520;
    }

    private Component wordmark() {
        return Component.literal("FLASHBACK").withStyle(ChatFormatting.BOLD);
    }

    private void updateTabLabels() {
        for (Tab value : Tab.values()) {
            Component label = Component.translatable("flashback.project_hub.tab." + value.name().toLowerCase(Locale.ROOT));
            int count = switch (value) {
                case TIKTOKS -> this.tiktoks.all().size();
                case RECORDINGS -> this.shownRecordings(false).size();
            };
            HubButton button = this.tabButtons[value.ordinal()];
            button.setMessage(count == 0 ? label : label.copy().append("  " + count));
            button.setSelected(this.tab == value);
        }
    }

    // ---- Data ----

    private void reload() {
        int generation = ++this.loadGeneration;
        this.loading = true;
        this.loadFailed = false;
        this.groups = ReplayGroups.load();
        this.tags = ItemTags.load();
        this.tiktoksWritten = TikToks.lastWritten();
        this.tiktoks = TikToks.load();

        LinkedHashMap<String, LinkedHashSet<String>> namespaces = this.currentNamespaces;
        CompletableFuture<List<PendingSelectionEntry>> replays;
        try {
            replays = ReplaySelectionList.loadReplays(Flashback.getReplayFolder(), namespaces);
        } catch (Exception e) {
            replays = CompletableFuture.failedFuture(e);
        }
        record Loaded(List<HubEntry> recordings, List<HubEntry> projects) {}
        replays.thenApplyAsync(list -> {
            FlashbackConfigV1 config = Flashback.getConfig();
            list.sort(config.internal.replaySorting.comparator(config.internal.sortDescending));
            List<HubEntry> recordingEntries = new ArrayList<>(list.size());
            for (PendingSelectionEntry pending : list) {
                HubEntry entry = HubEntry.of(pending);
                if (entry != null) recordingEntries.add(entry);
            }
            List<ReplaySummary> summaries = recordingEntries.stream().map(entry -> entry.summary).filter(Objects::nonNull).toList();
            List<HubEntry> projectEntries = new ArrayList<>();
            for (ReplayProject project : ReplayProject.loadAll()) {
                projectEntries.add(HubEntry.of(HubEntry.ProjectInfo.of(project, ProjectEditScreen.findRecordings(project, summaries, namespaces))));
            }
            return new Loaded(recordingEntries, projectEntries);
        }, Util.backgroundExecutor()).whenCompleteAsync((loaded, error) -> {
            if (generation != this.loadGeneration) {
                return;
            }
            this.loading = false;
            if (error != null) {
                Flashback.LOGGER.error("Failed to read the projects and recordings", error);
                this.loadFailed = true;
                this.reopenTikTok = null;
            } else {
                this.loaded = true;
                this.recordings = loaded.recordings();
                this.projects = loaded.projects();
                Map<UUID, HubEntry> byId = new HashMap<>();
                for (HubEntry entry : this.recordings) {
                    if (entry.summary != null) byId.putIfAbsent(entry.summary.getReplayMetadata().replayIdentifier, entry);
                }
                this.recordingsById = byId;
                this.indexProjects();
                this.buildInside();
                this.applyTags();
                this.selectPending();
                Runnable then = this.afterLoad;
                this.afterLoad = null;
                if (then != null) {
                    then.run();
                    if (generation != this.loadGeneration) {
                        // It changed something and the list is being read once more
                        return;
                    }
                }
                TikToks.TikTok reopened = this.tiktoks.get(this.reopenTikTok);
                this.reopenTikTok = null;
                if (reopened != null) {
                    this.rebuildVisible();
                    this.enterTikTok(reopened, this.reopenVersion);
                    return;
                }
            }
            this.rebuildVisible();
            this.placeWidgets();
            this.scrollToIndex(this.selectedIndex());
        }, this.minecraft);
    }

    /** Which recordings are in which projects; for versions the name of their TikTok says it better. */
    private void indexProjects() {
        Map<Path, List<String>> index = new HashMap<>();
        for (HubEntry entry : this.projects) {
            TikToks.TikTok tiktok = this.tiktoks.of(entry.project.project().uuid);
            String name = tiktok == null ? entry.title : tiktok.name();
            for (ReplaySummary summary : entry.project.summaries()) {
                if (summary != null) {
                    List<String> names = index.computeIfAbsent(normal(summary.getPath()), path -> new ArrayList<>());
                    if (!names.contains(name)) names.add(name);
                }
            }
        }
        this.projectsOf = index;
    }

    private static Path normal(Path path) {
        return path.toAbsolutePath().normalize();
    }

    /** The names of the projects a recording is in; empty for one that is in none, and for anything else. */
    private List<String> projectsOf(HubEntry entry) {
        return entry.summary == null ? List.of() : this.projectsOf.getOrDefault(normal(entry.summary.getPath()), List.of());
    }

    @Nullable
    private HubEntry insideProject() {
        if (this.inside != null) {
            for (HubEntry entry : this.projects) {
                if (entry.project.project().uuid.equals(this.inside)) return entry;
            }
        }
        return null;
    }

    /** The recordings of the opened project as cards, in the order they play. A project that is gone closes. */
    private void buildInside() {
        HubEntry opened = this.insideProject();
        if (opened == null) {
            this.inside = null;
            this.insideEntries = List.of();
            return;
        }
        List<HubEntry> entries = new ArrayList<>();
        ReplayProject project = opened.project.project();
        for (int i = 0; i < project.recordings.size(); i++) {
            entries.add(HubEntry.ofSlot(project, i, opened.project.summaries().get(i)));
        }
        this.insideEntries = entries;
    }

    /** A project is also found by the tags of its recordings. */
    private void applyTags() {
        for (HubEntry entry : this.recordings) entry.tags = this.tags.of(entry.groupKey());
        for (HubEntry entry : this.insideEntries) entry.tags = this.tags.of(entry.groupKey());
        for (HubEntry entry : this.projects) {
            entry.tags = this.tags.of(entry.groupKey());
            LinkedHashSet<String> inner = new LinkedHashSet<>();
            for (ReplaySummary summary : entry.project.summaries()) {
                if (summary != null) inner.addAll(this.tags.of(ReplayGroups.recordingKey(summary.getPath())));
            }
            entry.searchTags = List.copyOf(inner);
        }
    }

    /** The tags of what can be seen from here, with how many cards have each: the most used first. */
    private Map<String, Integer> tagCounts() {
        Set<String> keys = new HashSet<>();
        if (this.inside != null) {
            for (HubEntry entry : this.insideEntries) keys.add(entry.groupKey());
        } else {
            for (HubEntry entry : this.recordings) keys.add(entry.groupKey());
            for (TikToks.TikTok tiktok : this.tiktoks.all()) keys.add(ItemTags.key("tiktok", tiktok.id.toString()));
            for (HubEntry entry : this.projects) {
                keys.add(entry.groupKey());
                for (ReplaySummary summary : entry.project.summaries()) {
                    if (summary != null) keys.add(ReplayGroups.recordingKey(summary.getPath()));
                }
            }
        }
        Map<String, Integer> counts = new java.util.TreeMap<>();
        for (String key : keys) {
            for (String tag : this.tags.of(key)) counts.merge(tag, 1, Integer::sum);
        }
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
        sorted.sort(Map.Entry.<String, Integer>comparingByValue(java.util.Comparator.reverseOrder()).thenComparing(Map.Entry.comparingByKey()));
        Map<String, Integer> result = new LinkedHashMap<>();
        sorted.forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return result;
    }

    private void selectPending() {
        if (this.selectAfterLoad == null) {
            return;
        }
        if (this.inside != null) {
            this.selectAfterLoad = null;
            return;
        }
        for (HubEntry entry : this.projects) {
            if (entry.key.equals(this.selectAfterLoad)) {
                this.selectedKey = entry.key;
                this.anchorKey = entry.key;
                this.marked.clear();
                this.marked.add(entry.key);
                this.tab = lastTab = Tab.TIKTOKS;
                // A folded row opens, the project would be hidden otherwise
                if (this.inReview(entry)) this.tiktoks.reviewCollapsed = false;
                else this.tiktoks.looseCollapsed = false;
                break;
            }
        }
        this.selectAfterLoad = null;
    }

    /**
     * The recordings listed outside of the projects: those that are in no project, or all of them when asked for.
     * {@code everything}: a search looks through all of them.
     */
    private List<HubEntry> shownRecordings(boolean everything) {
        boolean all = everything || showAssigned || this.projectsOf.isEmpty();
        // A recording from an older version steps aside once its copy for this version exists
        return this.recordings.stream()
            .filter(entry -> this.copyOf(entry) == null && (all || this.projectsOf(entry).isEmpty())).toList();
    }

    // ---- Recordings from older versions of the game ----

    /** The copy for this version that was made of a recording from an older one, or null. */
    @Nullable
    private HubEntry copyOf(HubEntry entry) {
        if (!entry.isConvertible()) {
            return null;
        }
        HubEntry copy = this.recordingsById.get(ReplayConversion.copyId(entry.summary.getReplayMetadata().replayIdentifier));
        return copy != null && copy.summary != null && copy.summary.canOpen() ? copy : null;
    }

    @Nullable
    private HubEntry recordingAt(Path path) {
        Path wanted = normal(path);
        for (HubEntry entry : this.recordings) {
            if (entry.summary != null && normal(entry.summary.getPath()).equals(wanted)) {
                return entry;
            }
        }
        return null;
    }

    /** The recordings that have to be copied for this version before they can be used. */
    private List<Path> needingCopy(List<HubEntry> entries) {
        List<Path> paths = new ArrayList<>();
        for (HubEntry entry : entries) {
            if (entry.isConvertible() && this.copyOf(entry) == null) {
                paths.add(entry.summary.getPath());
            }
        }
        return paths;
    }

    /** The same recordings in the same order, with a copy for this version in place of each older one. */
    private List<HubEntry> usable(List<HubEntry> entries) {
        List<HubEntry> result = new ArrayList<>();
        for (HubEntry entry : entries) {
            HubEntry copy = this.copyOf(entry);
            if (copy != null) {
                result.add(copy);
            } else if (entry.summary != null && !entry.isConvertible()) {
                result.add(entry);
            }
        }
        return result;
    }

    /**
     * Makes the copies, reads the list again and then runs {@code then} with what {@code entries} have become:
     * every older recording replaced by its copy. One that could not be copied is left out.
     */
    private void convertThen(List<HubEntry> entries, Consumer<List<HubEntry>> then) {
        List<Path> wanted = entries.stream().filter(entry -> entry.summary != null).map(entry -> entry.summary.getPath()).toList();
        this.minecraft.gui.setScreen(new ConvertReplayScreen(this, this.needingCopy(entries), copies -> {
            this.inheritGroupsAndTags(copies);
            this.afterLoad = () -> {
                List<HubEntry> current = new ArrayList<>();
                for (Path path : wanted) {
                    HubEntry entry = this.recordingAt(copies.getOrDefault(path, path));
                    if (entry != null) current.add(entry);
                }
                then.accept(this.usable(current));
            };
        }));
    }

    /** A copy starts in the group and with the tags of the recording it was made of. */
    private void inheritGroupsAndTags(Map<Path, Path> copies) {
        if (copies.isEmpty()) {
            return;
        }
        ReplayGroups groups = ReplayGroups.load();
        ItemTags tags = ItemTags.load();
        boolean groupsChanged = false;
        boolean tagsChanged = false;
        for (Map.Entry<Path, Path> copy : copies.entrySet()) {
            String from = ReplayGroups.recordingKey(copy.getKey());
            String to = ReplayGroups.recordingKey(copy.getValue());
            if (from == null || to == null) {
                continue;
            }
            String group = groups.groupOf(from);
            if (group != null && groups.groupOf(to) == null) {
                groups.assign(to, group);
                groupsChanged = true;
            }
            if (!tags.of(from).isEmpty() && tags.of(to).isEmpty()) {
                tags.set(to, tags.of(from));
                tagsChanged = true;
            }
        }
        if (groupsChanged) groups.trySave();
        if (tagsChanged) tags.trySave();
    }

    private void selectOnly(HubEntry entry) {
        this.selectedKey = entry.key;
        this.anchorKey = entry.key;
        this.marked.clear();
        this.marked.add(entry.key);
    }

    private void rebuildVisible() {
        this.visible.clear();
        this.sections.clear();
        this.query = this.searchBox == null ? HubQuery.EMPTY : HubQuery.parse(this.searchBox.getValue());
        HubQuery filter = this.query;
        if (this.inside != null) {
            List<HubEntry> entries = this.insideEntries.stream().filter(entry -> entry.matches(filter)).toList();
            this.sections.add(new Section(Row.NONE, null, entries.size(), false, entries));
        } else if (!this.loaded) {
            // Nothing is known of what is in the TikToks yet: the list says that it is loading
            this.sections.clear();
        } else if (this.tab == Tab.TIKTOKS) {
            this.buildTikTokSections(filter);
        } else if (this.groups.isEmpty()) {
            List<HubEntry> entries = this.shownRecordings(!filter.isEmpty()).stream().filter(entry -> entry.matches(filter)).toList();
            this.sections.add(new Section(Row.NONE, null, entries.size(), false, entries));
        } else {
            this.buildGroupSections(this.shownRecordings(!filter.isEmpty()), filter);
        }
        for (Section section : this.sections) {
            if (!section.collapsed()) this.visible.addAll(section.entries());
        }
        // A card that is not shown (folded group, search) is no longer selected: nothing acts on what can't be seen
        Set<String> shown = new HashSet<>();
        for (HubEntry entry : this.visible) shown.add(entry.key);
        this.marked.retainAll(shown);
        if (!this.marked.isEmpty() && !shown.contains(this.selectedKey)) {
            this.selectedKey = this.marked.getLast();
        }
        if (this.openButton != null) {
            this.placeGrid();
            this.updateActions();
        }
    }

    /**
     * The TikToks, then the projects and recordings that are in none, then those put aside. While searching both rows
     * are open, and left out when nothing in them is found.
     */
    private void buildTikTokSections(HubQuery filter) {
        Map<UUID, HubEntry> byId = this.projectsById();
        List<HubEntry> cards = new ArrayList<>();
        for (TikToks.TikTok tiktok : this.tiktoksByName()) {
            HubEntry card = HubEntry.of(tiktok, byId);
            card.tags = this.tags.of(card.groupKey());
            LinkedHashSet<String> inner = new LinkedHashSet<>();
            for (TikToks.Version version : tiktok.versions()) {
                HubEntry project = byId.get(version.project());
                if (project != null) {
                    inner.addAll(project.tags);
                    inner.addAll(project.searchTags);
                }
            }
            card.searchTags = List.copyOf(inner);
            if (card.matches(filter)) cards.add(card);
        }
        if (!cards.isEmpty()) {
            this.sections.add(new Section(Row.NONE, null, cards.size(), false, cards));
        }
        List<HubEntry> loose = new ArrayList<>();
        List<HubEntry> review = new ArrayList<>();
        for (HubEntry entry : this.projects) {
            if (this.tiktoks.of(entry.project.project().uuid) == null) (this.inReview(entry) ? review : loose).add(entry);
        }
        for (HubEntry entry : this.recordings) {
            if (entry.summary != null && this.copyOf(entry) == null && this.projectsOf(entry).isEmpty()) {
                (this.inReview(entry) ? review : loose).add(entry);
            }
        }
        this.addRow(Row.LOOSE, loose, this.tiktoks.looseCollapsed, filter);
        this.addRow(Row.REVIEW, review, this.tiktoks.reviewCollapsed, filter);
    }

    private void addRow(Row row, List<HubEntry> entries, boolean collapsed, HubQuery filter) {
        List<HubEntry> found = entries.stream().filter(entry -> entry.matches(filter)).toList();
        if (!found.isEmpty()) {
            this.sections.add(new Section(row, null, found.size(), collapsed && filter.isEmpty(), found));
        }
    }

    /**
     * Folders first, then the groups by name, then the cards in no group. While searching the groups are open, a
     * group with nothing found is left out and a group whose name is searched for shows all of its cards.
     */
    private void buildGroupSections(List<HubEntry> source, HubQuery filter) {
        boolean filtering = !filter.isEmpty();
        // A group's name is only searched for by plain words: a tag never names a group
        String groupFilter = filter.tags().isEmpty() ? filter.text() : "";
        List<HubEntry> folders = new ArrayList<>();
        Map<String, List<HubEntry>> found = new HashMap<>();
        Map<String, Integer> totals = new HashMap<>();
        List<HubEntry> ungrouped = new ArrayList<>();
        int ungroupedTotal = 0;
        for (HubEntry entry : source) {
            if (entry.folder != null) {
                if (entry.matches(filter)) folders.add(entry);
                continue;
            }
            String group = this.groups.groupOf(entry.groupKey());
            if (group == null) {
                ungroupedTotal++;
                if (entry.matches(filter)) ungrouped.add(entry);
            } else {
                totals.merge(group, 1, Integer::sum);
                if (entry.matches(filter) || ReplayGroups.nameMatches(group, groupFilter)) {
                    found.computeIfAbsent(group, name -> new ArrayList<>()).add(entry);
                }
            }
        }
        if (!folders.isEmpty()) {
            this.sections.add(new Section(Row.NONE, null, folders.size(), false, folders));
        }
        List<String> names = new ArrayList<>(this.groups.groups());
        names.sort(NaturalOrderComparator.INSTANCE);
        for (String name : names) {
            List<HubEntry> entries = found.getOrDefault(name, List.of());
            if (filtering && entries.isEmpty()) continue;
            this.sections.add(new Section(Row.GROUP, name, filtering ? entries.size() : totals.getOrDefault(name, 0),
                !filtering && this.groups.isCollapsed(name), entries));
        }
        if (filtering ? !ungrouped.isEmpty() : ungroupedTotal > 0) {
            this.sections.add(new Section(Row.GROUP, null, filtering ? ungrouped.size() : ungroupedTotal,
                !filtering && this.groups.isCollapsed(null), ungrouped));
        }
    }

    private void switchTab(Tab newTab) {
        if (this.tab != newTab) {
            this.tab = lastTab = newTab;
            this.rebuildVisible();
            this.placeWidgets();
        }
    }

    // ---- Projects as folders ----

    private void enterProject(HubEntry entry) {
        this.inside = entry.project.project().uuid;
        this.insideScroll = 0;
        this.buildInside();
        this.applyTags();
        this.selectedKey = null;
        this.anchorKey = null;
        this.marked.clear();
        // Searching starts over inside: what was typed was meant for the list of everything
        this.searchBox.setValue("");
        // Typing searches right away, also when a button was pressed to get here
        this.setFocused(this.searchBox);
        this.rebuildVisible();
        this.placeWidgets();
    }

    private void leaveProject() {
        UUID left = this.inside;
        this.inside = null;
        this.insideEntries = List.of();
        this.searchBox.setValue("");
        this.setFocused(this.searchBox);
        this.rebuildVisible();
        this.placeWidgets();
        int index = this.indexOf("project:" + left);
        if (index >= 0) {
            this.select(index);
        } else {
            this.clearSelection();
        }
    }

    private void openProject(@Nullable HubEntry entry) {
        this.openProject(this, entry);
    }

    private void openProject(Screen from, @Nullable HubEntry entry) {
        if (entry != null && entry.project != null && entry.canRunPrimary()) {
            HubActions.open(from, entry.project.project().file(), this.currentNamespaces,
                ProjectEditScreen.mismatchedNamespaces(entry.project.summaries()));
        }
    }

    private void toast(Component title, @Nullable Component message) {
        SystemToast.add(this.minecraft.gui.toastManager(), FlashbackSystemToasts.RECORDING_TOAST, title, message);
    }

    /** Recordings dropped on a project go to its end. All of them or none: one that doesn't fit stops the rest. */
    private void addToProject(HubEntry target, List<HubEntry> dropped) {
        if (!this.needingCopy(dropped).isEmpty()) {
            // Recordings from older versions of the game are copied for this version first
            String targetKey = target.key;
            this.convertThen(dropped, ready -> {
                for (HubEntry entry : this.projects) {
                    if (entry.key.equals(targetKey) && !ready.isEmpty()) {
                        this.addToProject(entry, ready);
                        return;
                    }
                }
            });
            return;
        }
        dropped = this.usable(dropped);
        ReplayProject project = target.project.project();
        Set<Path> have = new HashSet<>();
        ReplaySummary reference = null;
        for (ReplaySummary summary : target.project.summaries()) {
            if (summary != null) {
                have.add(normal(summary.getPath()));
                if (reference == null) reference = summary;
            }
        }
        List<ReplayProject.Recording> added = new ArrayList<>();
        for (HubEntry entry : dropped) {
            ReplaySummary summary = entry.summary;
            if (summary == null || !have.add(normal(summary.getPath()))) {
                continue;
            }
            Component refusal = null;
            if (!summary.canOpen()) {
                refusal = summary.getHoverInfo() != null ? summary.getHoverInfo() : Component.literal(entry.title);
            } else if (reference != null && !ProjectEditScreen.sameVersion(reference, summary)) {
                refusal = Component.translatable("flashback.project.error.versions",
                    reference.getReplayName(), ReplayProject.versionName(reference.getReplayMetadata()),
                    summary.getReplayName(), ReplayProject.versionName(summary.getReplayMetadata()));
            }
            if (refusal != null) {
                this.toast(Component.translatable("flashback.project_hub.add.refused", target.title), refusal);
                return;
            }
            if (reference == null) reference = summary;
            added.add(ReplayProject.Recording.of(summary.getPath(), summary.getReplayMetadata()));
        }
        if (added.isEmpty()) {
            this.toast(Component.translatable("flashback.project_hub.add.already", target.title), null);
            return;
        }
        try {
            ProjectEdits.apply(project, ProjectEdits.append(project, added));
            this.toast(Component.translatable("flashback.project_hub.add.done", target.title),
                Component.translatable("flashback.project_hub.recording_count", added.size()));
        } catch (IOException e) {
            Flashback.LOGGER.error("Unable to add recordings to project {}", project.uuid, e);
            this.toast(Component.translatable("flashback.project.edit.save_failed"), Component.literal(e.toString()));
        }
        this.selectedKey = target.key;
        this.anchorKey = target.key;
        this.marked.clear();
        this.marked.add(target.key);
        this.reload();
    }

    /** Takes the selected recordings out of the opened project. The files stay; their keyframes in the project go. */
    private void removeFromProject() {
        HubEntry opened = this.insideProject();
        Set<Integer> slots = new HashSet<>();
        for (HubEntry entry : this.selectedEntries()) {
            if (entry.slot() >= 0) slots.add(entry.slot());
        }
        if (opened == null || slots.isEmpty()) {
            return;
        }
        ReplayProject project = opened.project.project();
        ProjectEdits.Change change = ProjectEdits.without(project, slots);
        int lost = ProjectEdits.keyframesLost(project, change);
        Runnable apply = () -> {
            try {
                ProjectEdits.apply(project, change);
            } catch (IOException e) {
                Flashback.LOGGER.error("Unable to take recordings out of project {}", project.uuid, e);
                this.toast(Component.translatable("flashback.project.edit.save_failed"), Component.literal(e.toString()));
            }
            this.selectedKey = null;
            this.anchorKey = null;
            this.marked.clear();
        };
        if (lost == 0) {
            apply.run();
            this.setFocused(this.searchBox);
            this.reload();
            return;
        }
        this.minecraft.gui.setScreen(new ConfirmScreen(accepted -> {
            if (accepted) {
                apply.run();
            }
            this.minecraft.gui.setScreen(this);
        }, Component.translatable("flashback.project.edit.keyframes_question"),
            Component.translatable("flashback.project.edit.keyframes_explanation", lost),
            Component.translatable("flashback.project_hub.remove_from_project"), CommonComponents.GUI_CANCEL));
    }

    // ---- Tags ----

    private void editTags() {
        List<HubEntry> entries = this.groupable(this.selectedEntries());
        if (entries.isEmpty()) {
            return;
        }
        Component title = entries.size() == 1 ? Component.translatable("flashback.tags.title", entries.getFirst().title)
            : Component.translatable("flashback.tags.title_many", entries.size());
        ItemTags tags = this.tags;
        this.minecraft.gui.setScreen(new TagEditScreen(this, title, tags, entries.stream().map(HubEntry::groupKey).toList(), () -> {
            if (!tags.trySave()) {
                this.toast(Component.translatable("flashback.tags.save_failed"), null);
            }
        }));
    }

    // ---- Groups ----

    private void saveGroups() {
        if (!this.groups.trySave()) {
            SystemToast.add(this.minecraft.gui.toastManager(), FlashbackSystemToasts.RECORDING_TOAST,
                Component.translatable("flashback.project_hub.groups.save_failed"), null);
        }
    }

    private void toggleGroup(GroupRow row) {
        // While searching every group is open
        if (this.query.isEmpty()) {
            this.setCollapsed(row.kind(), row.group(), !row.collapsed());
            this.rebuildVisible();
        }
    }

    private void setCollapsed(Row kind, @Nullable String group, boolean collapsed) {
        switch (kind) {
            case LOOSE -> this.tiktoks.looseCollapsed = collapsed;
            case REVIEW -> this.tiktoks.reviewCollapsed = collapsed;
            default -> {
                this.groups.setCollapsed(group, collapsed);
                this.saveGroups();
                return;
            }
        }
        this.saveTikToks();
    }

    /** The selected cards go into a group; with nothing selected this makes a new, empty one. */
    private void chooseGroup() {
        List<HubEntry> entries = this.groupable(this.selectedEntries());
        if (entries.isEmpty()) {
            String suggestion = this.groups.uniqueName(I18n.get("flashback.project_hub.groups.default_name"));
            this.minecraft.gui.setScreen(new GroupNameScreen(this, Component.translatable("flashback.project_hub.groups.new_title"), suggestion, name -> {
                if (this.groups.find(name) != null) {
                    return Component.translatable("flashback.project_hub.groups.exists");
                }
                this.groups.create(name);
                this.saveGroups();
                this.minecraft.gui.setScreen(this);
                return null;
            }));
            return;
        }
        Component title = entries.size() == 1 ? Component.translatable("flashback.project_hub.groups.choose", entries.getFirst().title)
            : Component.translatable("flashback.project_hub.groups.choose_many", entries.size());
        ReplayGroups groups = this.groups;
        this.minecraft.gui.setScreen(new GroupChooserScreen(this, title, groups, entries.stream().map(HubEntry::groupKey).toList(), group -> {
            // The cards stay in sight: their new group (or "no group") opens
            groups.setCollapsed(group, false);
            this.saveGroups();
        }));
    }

    private void renameGroup(String group) {
        this.minecraft.gui.setScreen(new GroupNameScreen(this, Component.translatable("flashback.project_hub.groups.rename_title", group), group, name -> {
            if (!this.groups.rename(group, name)) {
                return Component.translatable("flashback.project_hub.groups.exists");
            }
            this.saveGroups();
            this.minecraft.gui.setScreen(this);
            return null;
        }));
    }

    private void deleteGroup(String group) {
        this.minecraft.gui.setScreen(new ConfirmScreen(accepted -> {
            if (accepted) {
                this.groups.remove(group);
                this.saveGroups();
            }
            this.minecraft.gui.setScreen(this);
        }, Component.translatable("flashback.project_hub.groups.delete_question", group),
            Component.translatable("flashback.project_hub.groups.delete_explanation"),
            Component.translatable("flashback.project_hub.groups.delete"), CommonComponents.GUI_CANCEL));
    }

    // ---- Selection ----

    private int indexOf(@Nullable String key) {
        if (key != null) {
            for (int i = 0; i < this.visible.size(); i++) {
                if (this.visible.get(i).key.equals(key)) return i;
            }
        }
        return -1;
    }

    private int selectedIndex() {
        return this.indexOf(this.selectedKey);
    }

    @Nullable
    private HubEntry selected() {
        int index = this.selectedIndex();
        return index < 0 ? null : this.visible.get(index);
    }

    private void select(int index) {
        this.selectedKey = this.visible.get(index).key;
        this.anchorKey = this.selectedKey;
        this.marked.clear();
        this.marked.add(this.selectedKey);
        this.scrollToIndex(index);
        this.updateActions();
    }

    private void clearSelection() {
        this.selectedKey = null;
        this.anchorKey = null;
        this.marked.clear();
        this.updateActions();
    }

    private boolean isMarked(int index) {
        return this.marked.contains(this.visible.get(index).key);
    }

    /** The selected cards in the order shown; the one in focus when nothing more was added. */
    private List<HubEntry> selectedEntries() {
        List<HubEntry> entries = new ArrayList<>();
        for (HubEntry entry : this.visible) {
            if (this.marked.contains(entry.key)) entries.add(entry);
        }
        HubEntry focus = this.selected();
        if (entries.isEmpty() && focus != null) entries.add(focus);
        return entries;
    }

    private boolean manySelected() {
        return this.selectedEntries().size() > 1;
    }

    /** Projects and recordings, not folders. */
    private List<HubEntry> groupable(List<HubEntry> entries) {
        return entries.stream().filter(entry -> entry.groupKey() != null).toList();
    }

    /** Ctrl+click: adds the card to the selection or takes it out. */
    private void toggleMarked(int index) {
        String key = this.visible.get(index).key;
        HubEntry focus = this.selected();
        if (this.marked.isEmpty() && focus != null) {
            this.marked.add(focus.key);
        }
        if (!this.marked.remove(key)) {
            this.marked.add(key);
            this.selectedKey = key;
        } else if (key.equals(this.selectedKey)) {
            // The focus goes to the last card still selected
            this.selectedKey = this.marked.isEmpty() ? null : this.marked.getLast();
        }
        this.anchorKey = key;
        this.updateActions();
    }

    /** Shift+click: every card from the anchor to this one, in the order shown. */
    private void selectRange(int index) {
        int anchor = this.indexOf(this.anchorKey);
        if (anchor < 0) anchor = Math.max(0, this.selectedIndex());
        this.marked.clear();
        for (int i = Math.min(anchor, index); i <= Math.max(anchor, index); i++) {
            this.marked.add(this.visible.get(i).key);
        }
        this.selectedKey = this.visible.get(index).key;
        this.scrollToIndex(index);
        this.updateActions();
    }

    private void selectAllVisible() {
        if (this.visible.isEmpty()) {
            return;
        }
        this.marked.clear();
        for (HubEntry entry : this.visible) this.marked.add(entry.key);
        if (this.selectedIndex() < 0) {
            this.selectedKey = this.visible.getFirst().key;
        }
        this.updateActions();
    }

    private void updateActions() {
        HubEntry entry = this.selected();
        boolean many = this.manySelected();
        List<HubEntry> selection = this.selectedEntries();
        List<HubEntry> loose = this.loose(selection);
        this.tagButton.active = !this.groupable(selection).isEmpty();
        this.toTikTokButton.active = !loose.isEmpty();
        this.reviewButton.active = !loose.isEmpty();
        this.reviewButton.setMessage(Component.translatable(!loose.isEmpty() && loose.stream().allMatch(this::inReview)
            ? "flashback.tiktok.take_back" : "flashback.tiktok.aside"));
        if (this.inside != null) {
            HubEntry opened = this.insideProject();
            this.openButton.setMessage(Component.translatable("flashback.project_hub.open_project"));
            this.openButton.active = opened != null && opened.canRunPrimary();
            this.editButton.active = opened != null;
            this.deleteButton.active = !selection.isEmpty();
            return;
        }
        boolean project = entry != null && entry.project != null && !many;
        boolean convert = entry != null && entry.isConvertible() && !many;
        this.openButton.setMessage(convert ? Component.translatable("flashback.project_hub.convert", ReplayConversion.currentTarget().versionName())
            : Component.translatable(project ? "flashback.project_hub.open_project" : "flashback.project_hub.open"));
        this.openButton.active = entry != null && entry.canRunPrimary() && !many;
        this.editButton.active = entry != null && entry.folder == null && !many;
        // A TikTok can go once nothing is in it
        this.deleteButton.active = !this.groupable(selection).isEmpty()
            && selection.stream().allMatch(card -> card.tiktok == null || card.tiktok.versions().isEmpty());
    }

    // ---- Actions ----

    /** The main button: opens what is selected in the editor. Inside a project that is always the project. */
    private void runPrimary() {
        if (this.inside != null) {
            this.openProject(this.insideProject());
            return;
        }
        HubEntry entry = this.selected();
        if (entry == null || !entry.canRunPrimary() || this.manySelected()) {
            return;
        }
        if (entry.tiktok != null) {
            this.enterTikTok(entry.tiktok, null);
        } else if (entry.isConvertible()) {
            // Not opened but copied for this version; the copy takes its place in the list
            this.convertThen(List.of(entry), ready -> {
                if (!ready.isEmpty()) {
                    this.selectOnly(ready.getFirst());
                    this.toast(Component.translatable("flashback.convert_replay.done"), Component.literal(ready.getFirst().title));
                }
            });
        } else if (entry.summary != null) {
            HubActions.open(this, entry.summary.getPath(), this.currentNamespaces,
                entry.summary.hasNamespaceMismatch() ? entry.summary.getReplayMetadata().namespacesForRegistries : null);
        } else if (entry.folder != null) {
            this.minecraft.gui.setScreen(new SelectReplayScreen(this, entry.folder));
        } else {
            this.openProject(entry);
        }
    }

    /** Double click and Enter: a project opens like a folder and shows its recordings, anything else opens in the editor. */
    private void activate() {
        HubEntry entry = this.selected();
        if (this.inside == null && entry != null && entry.project != null && !this.manySelected()) {
            this.enterProject(entry);
        } else {
            this.runPrimary();
        }
    }

    private void editSelected() {
        HubEntry opened = this.insideProject();
        if (opened != null) {
            this.minecraft.gui.setScreen(ProjectEditScreen.edit(this, opened.project.project()));
            return;
        }
        HubEntry entry = this.selected();
        if (entry == null) {
            return;
        }
        if (entry.tiktok != null) {
            this.renameTikTok(this, entry.tiktok);
        } else if (entry.project != null) {
            this.minecraft.gui.setScreen(ProjectEditScreen.edit(this, entry.project.project()));
        } else if (entry.summary != null) {
            this.minecraft.gui.setScreen(new EditReplayScreen(this, entry.summary));
        }
    }

    /** Recordings are deleted from the disk; of a project only the project itself, its recordings stay. */
    private void deleteSelected() {
        if (this.inside != null) {
            // Inside a project nothing is deleted from the disk
            this.removeFromProject();
            return;
        }
        List<HubEntry> entries = this.groupable(this.selectedEntries());
        if (entries.isEmpty()) {
            return;
        }
        if (entries.stream().anyMatch(entry -> entry.tiktok != null)) {
            this.deleteTikToks(entries);
            return;
        }
        List<HubEntry> deletedProjects = entries.stream().filter(entry -> entry.project != null).toList();
        List<HubEntry> deletedRecordings = entries.stream().filter(entry -> entry.summary != null).toList();

        Component title = entries.size() == 1 ? Component.translatable("flashback.project_hub.delete.question", entries.getFirst().title)
            : Component.translatable("flashback.project_hub.delete.question_many", entries.size());
        var message = Component.empty();
        if (!deletedRecordings.isEmpty()) {
            message.append(Component.translatable("flashback.project_hub.delete.recordings", deletedRecordings.size()));
            Set<String> usedBy = this.projectsUsing(deletedRecordings, deletedProjects);
            if (!usedBy.isEmpty()) {
                message.append("\n\n").append(Component.translatable("flashback.project_hub.delete.used", String.join(", ", usedBy))
                    .withStyle(ChatFormatting.RED));
            }
        }
        if (!deletedProjects.isEmpty()) {
            if (!deletedRecordings.isEmpty()) message.append("\n\n");
            message.append(Component.translatable("flashback.project_hub.delete.projects", deletedProjects.size()));
        }
        this.minecraft.gui.setScreen(new ConfirmScreen(accepted -> {
            if (accepted) {
                this.delete(entries);
            }
            this.minecraft.gui.setScreen(this);
        }, title, message, Component.translatable("flashback.project_hub.delete"), CommonComponents.GUI_CANCEL));
    }

    /** Only those without versions, so nothing is lost and nothing has to be asked. */
    private void deleteTikToks(List<HubEntry> entries) {
        if (entries.stream().anyMatch(entry -> entry.tiktok == null || !entry.tiktok.versions().isEmpty())) {
            this.toast(Component.translatable("flashback.tiktok.not_empty"), Component.translatable("flashback.tiktok.not_empty.hint"));
            return;
        }
        for (HubEntry entry : entries) {
            this.tiktoks.removeEmpty(entry.tiktok);
            this.tags.forget(entry.groupKey());
        }
        this.saveTikToks();
        this.tags.trySave();
        this.updateTabLabels();
        this.rebuildVisible();
    }

    private Set<String> projectsUsing(List<HubEntry> recordings, List<HubEntry> except) {
        Set<java.nio.file.Path> paths = new HashSet<>();
        for (HubEntry entry : recordings) paths.add(entry.summary.getPath());
        Set<String> names = new LinkedHashSet<>();
        for (HubEntry entry : this.projects) {
            if (except.contains(entry)) continue;
            for (ReplaySummary summary : entry.project.summaries()) {
                if (summary != null && paths.contains(summary.getPath())) names.add(entry.title);
            }
        }
        return names;
    }

    private void delete(List<HubEntry> entries) {
        List<String> failed = new ArrayList<>();
        for (HubEntry entry : entries) {
            try {
                if (entry.project != null) {
                    FileUtils.deleteDirectory(entry.project.project().folder().toFile());
                } else if (entry.summary != null) {
                    Files.deleteIfExists(entry.summary.getPath());
                }
                this.groups.assign(entry.groupKey(), null);
                this.tags.forget(entry.groupKey());
                this.tiktoks.setReview(entry.groupKey(), false);
            } catch (IOException e) {
                Flashback.LOGGER.error("Unable to delete {}", entry.title, e);
                failed.add(entry.title);
            }
        }
        this.saveGroups();
        this.saveTikToks();
        this.tags.trySave();
        if (!failed.isEmpty()) {
            SystemToast.add(this.minecraft.gui.toastManager(), FlashbackSystemToasts.RECORDING_TOAST,
                Component.translatable("flashback.project_hub.delete.failed"), Component.literal(String.join(", ", failed)));
        }
    }

    // ---- Input ----

    @Override
    public boolean keyPressed(KeyEvent event) {
        boolean enter = event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER;
        if (enter && !(this.getFocused() instanceof AbstractButton)) {
            this.activate();
            return true;
        }
        boolean typing = this.searchBox.isFocused() && !this.searchBox.getValue().isEmpty();
        if (event.key() == GLFW.GLFW_KEY_BACKSPACE && !typing && this.inside != null) {
            this.leaveProject();
            return true;
        }
        if (event.isSelectAll() && !typing) {
            this.selectAllVisible();
            return true;
        }
        if (event.key() == GLFW.GLFW_KEY_DELETE && !typing) {
            this.deleteSelected();
            return true;
        }
        if (event.isEscape() && this.manySelected()) {
            int focus = this.selectedIndex();
            if (focus >= 0) this.select(focus);
            else this.clearSelection();
            return true;
        }
        if (event.isUp()) {
            this.moveVertically(-1);
            return true;
        }
        if (event.isDown()) {
            this.moveVertically(1);
            return true;
        }
        if (!typing && event.isLeft()) {
            this.moveSelection(-1);
            return true;
        }
        if (!typing && event.isRight()) {
            this.moveSelection(1);
            return true;
        }
        return super.keyPressed(event);
    }

    private void moveSelection(int delta) {
        if (!this.visible.isEmpty()) {
            int index = this.selectedIndex();
            this.select(index < 0 ? 0 : Mth.clamp(index + delta, 0, this.visible.size() - 1));
        }
    }

    /** To the nearest card in the row above or below, also across a group row. */
    private void moveVertically(int direction) {
        if (this.visible.isEmpty()) {
            return;
        }
        int index = this.selectedIndex();
        if (index < 0) {
            this.select(0);
            return;
        }
        int best = -1;
        int bestRow = Integer.MAX_VALUE;
        int bestColumn = Integer.MAX_VALUE;
        for (int i = 0; i < this.visible.size(); i++) {
            int rowDistance = (this.cardY[i] - this.cardY[index]) * direction;
            if (rowDistance <= 0) continue;
            int columnDistance = Math.abs(this.cardX[i] - this.cardX[index]);
            if (rowDistance < bestRow || rowDistance == bestRow && columnDistance < bestColumn) {
                best = i;
                bestRow = rowDistance;
                bestColumn = columnDistance;
            }
        }
        if (best >= 0) {
            this.select(best);
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        if (event.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return false;
        }
        double x = event.x();
        double y = event.y();
        if (x >= this.searchX && x < this.searchX + this.searchWidth && y >= this.searchY && y < this.searchY + 18) {
            this.setFocused(this.searchBox);
            return true;
        }
        if (this.maxScroll() > 0 && x >= this.gridX + this.gridWidth && x < this.gridX + this.gridWidth + 8
                && y >= this.gridY && y < this.gridY + this.gridHeight) {
            this.draggingScrollbar = true;
            this.scrollToMouse(y);
            return true;
        }
        Chip chip = this.chipAt(x, y);
        if (chip != null) {
            this.clickChip(chip);
            this.setFocused(this.searchBox);
            return true;
        }
        GroupRow row = this.groupRowAt(x, y);
        if (row != null) {
            int icon = this.groupIconAt(row, x);
            if (icon == 1) {
                this.renameGroup(row.group());
            } else if (icon == 2) {
                this.deleteGroup(row.group());
            } else {
                this.toggleGroup(row);
                this.setFocused(this.searchBox);
            }
            return true;
        }
        int index = this.cardAt(x, y);
        if (index < 0) {
            if (this.inGrid(x, y)) {
                this.clearSelection();
            }
            return false;
        }
        // Enter then runs the main action instead of pressing the last clicked button
        this.setFocused(this.searchBox);
        if (event.hasControlDown()) {
            this.toggleMarked(index);
            return true;
        }
        if (event.hasShiftDown()) {
            this.selectRange(index);
            return true;
        }
        boolean alreadySelected = index == this.selectedIndex();
        // A card of a bigger selection keeps it, so all of them can be dragged; a plain click leaves only it
        this.releaseSelectsOne = this.isMarked(index) && this.manySelected();
        if (this.releaseSelectsOne) {
            this.selectedKey = this.visible.get(index).key;
            this.updateActions();
        } else {
            this.select(index);
        }
        this.pressIndex = index;
        this.pressX = x;
        this.pressY = y;
        this.dragged = List.of();
        if (doubleClick && alreadySelected && !this.manySelected()) {
            this.pressIndex = -1;
            this.activate();
        }
        return true;
    }

    /** What a drop on a TikTok would make: all of one kind, so it is clear what becomes a version. */
    private boolean fitsTikTok(List<HubEntry> entries) {
        return entries.stream().allMatch(entry -> entry.project != null) || entries.stream().allMatch(entry -> entry.summary != null);
    }

    /**
     * Where a drop at this point goes: on a TikTok it becomes a version of it, recordings dropped on a project go into
     * it; otherwise to a row, or the row the card under it is in. Null: nowhere.
     */
    @Nullable
    private Drop dropTarget(double x, double y) {
        GroupRow row = this.groupRowAt(x, y);
        if (row != null) {
            return new Drop(null, row.kind(), row.group());
        }
        int index = this.cardAt(x, y);
        if (index < 0 || this.dragged.contains(this.visible.get(index))) {
            return null;
        }
        HubEntry under = this.visible.get(index);
        if (under.tiktok != null) {
            return this.fitsTikTok(this.dragged) ? new Drop(under, Row.NONE, null) : null;
        }
        if (under.project != null && this.dragged.stream().allMatch(entry -> entry.summary != null)) {
            return new Drop(under, Row.NONE, null);
        }
        if (this.tab == Tab.TIKTOKS) {
            return new Drop(null, this.inReview(under) ? Row.REVIEW : Row.LOOSE, null);
        }
        String key = under.groupKey();
        return key == null || this.groupRows.isEmpty() ? null : new Drop(null, Row.GROUP, this.groups.groupOf(key));
    }

    private void drop(double x, double y) {
        Drop target = this.dropTarget(x, y);
        if (target == null) {
            return;
        }
        List<HubEntry> dropped = List.copyOf(this.dragged);
        if (target.card() != null) {
            if (target.card().tiktok != null) {
                this.putInto(target.card().tiktok, dropped);
            } else {
                this.addToProject(target.card(), dropped);
            }
            return;
        }
        if (target.row() != Row.GROUP) {
            boolean aside = target.row() == Row.REVIEW;
            if (dropped.stream().anyMatch(entry -> this.inReview(entry) != aside)) {
                this.setReview(dropped, aside);
            }
            return;
        }
        String group = target.group();
        for (HubEntry entry : this.dragged) {
            this.groups.assign(entry.groupKey(), group);
        }
        this.groups.setCollapsed(group, false);
        this.saveGroups();
        this.rebuildVisible();
        this.scrollToIndex(this.selectedIndex());
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (this.draggingScrollbar) {
            this.scrollToMouse(event.y());
            return true;
        }
        if (this.pressIndex >= 0 && this.pressIndex < this.visible.size()) {
            if (this.dragged.isEmpty() && this.inside == null && (!this.groupRows.isEmpty() || !this.projects.isEmpty())
                    && Math.abs(event.x() - this.pressX) + Math.abs(event.y() - this.pressY) > 6) {
                this.dragged = this.loose(this.isMarked(this.pressIndex) ? this.selectedEntries() : List.of(this.visible.get(this.pressIndex)));
            }
            if (!this.dragged.isEmpty()) {
                // Near the top or bottom edge the list scrolls, so a group out of sight can be reached
                if (event.y() < this.gridY + 14) this.setScroll(this.scroll() - 8);
                else if (event.y() > this.gridY + this.gridHeight - 14) this.setScroll(this.scroll() + 8);
            }
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        this.draggingScrollbar = false;
        if (this.pressIndex >= 0) {
            boolean clicked = this.dragged.isEmpty() && this.pressIndex < this.visible.size()
                && this.cardAt(event.x(), event.y()) == this.pressIndex;
            int pressed = this.pressIndex;
            this.pressIndex = -1;
            if (!this.dragged.isEmpty()) {
                this.drop(event.x(), event.y());
            } else if (clicked && this.visible.get(pressed).tiktok != null) {
                // One click is enough to go into a TikTok; Ctrl+click selects it
                this.select(pressed);
                this.enterTikTok(this.visible.get(pressed).tiktok, null);
            } else if (clicked && this.releaseSelectsOne) {
                this.select(pressed);
            }
            this.releaseSelectsOne = false;
            this.dragged = List.of();
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        this.setScroll(this.scroll() - scrollY * (this.cardHeight + GAP) / 2.0);
        return true;
    }

    private boolean inGrid(double x, double y) {
        return x >= this.gridX && x < this.gridX + this.gridWidth && y >= this.gridY && y < this.gridY + this.gridHeight;
    }

    private int cardAt(double x, double y) {
        if (this.inGrid(x, y)) {
            double contentY = y - this.gridY + this.scroll();
            for (int i = 0; i < this.visible.size(); i++) {
                if (x >= this.cardX[i] && x < this.cardX[i] + this.cardW[i] && contentY >= this.cardY[i] && contentY < this.cardY[i] + this.cardH[i]) {
                    return i;
                }
            }
        }
        return -1;
    }

    @Nullable
    private GroupRow groupRowAt(double x, double y) {
        if (this.inGrid(x, y)) {
            double contentY = y - this.gridY + this.scroll();
            for (GroupRow row : this.groupRows) {
                if (contentY >= row.y() && contentY < row.y() + GROUP_ROW_HEIGHT) {
                    return row;
                }
            }
        }
        return null;
    }

    /** 1: rename, 2: delete, 0: neither. */
    private int groupIconAt(GroupRow row, double x) {
        if (row.group() == null) {
            return 0;
        }
        double fromRight = this.gridX + this.gridWidth - x;
        return fromRight <= GROUP_ICON_WIDTH ? 2 : fromRight <= GROUP_ICON_WIDTH * 2 ? 1 : 0;
    }

    // ---- Scrolling ----

    private double scroll() {
        return this.inside != null ? this.insideScroll : this.scrollByTab[this.tab.ordinal()];
    }

    private void setScroll(double value) {
        double clamped = Mth.clamp(value, 0, this.maxScroll());
        if (this.inside != null) {
            this.insideScroll = clamped;
        } else {
            this.scrollByTab[this.tab.ordinal()] = clamped;
        }
    }

    private int maxScroll() {
        return Math.max(0, this.contentHeight - this.gridHeight);
    }

    private void scrollToIndex(int index) {
        if (index < 0 || index >= this.cardY.length) {
            return;
        }
        int top = this.cardY[index];
        if (top < this.scroll()) {
            this.setScroll(top);
        } else if (top + this.cardH[index] > this.scroll() + this.gridHeight) {
            this.setScroll(top + this.cardH[index] - this.gridHeight);
        }
    }

    private void scrollToMouse(double mouseY) {
        int handle = this.scrollHandleHeight();
        double t = (mouseY - this.gridY - handle / 2.0) / Math.max(1, this.gridHeight - handle);
        this.setScroll(t * this.maxScroll());
    }

    private int scrollHandleHeight() {
        int content = this.maxScroll() + this.gridHeight;
        return Mth.clamp(this.gridHeight * this.gridHeight / Math.max(1, content), 16, this.gridHeight);
    }

    // ---- Drawing ----

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, this.width, this.height, HubStyle.BACKGROUND_TOP, HubStyle.BACKGROUND_BOTTOM);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        this.drawBars(graphics);
        this.drawChips(graphics, mouseX, mouseY);
        this.drawGrid(graphics, mouseX, mouseY);
        this.drawInfo(graphics);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        this.drawDragGhost(graphics, mouseX, mouseY);
    }

    private void drawBars(GuiGraphicsExtractor graphics) {
        int headerBottom = this.stripHeight + HEADER_HEIGHT;
        graphics.fill(0, this.stripHeight, this.width, headerBottom, HubStyle.BAR);
        graphics.fill(0, headerBottom, this.width, headerBottom + 1, HubStyle.LINE);
        graphics.fill(0, this.footerTop - 1, this.width, this.footerTop, HubStyle.LINE);
        graphics.fill(0, this.footerTop, this.width, this.height - this.stripHeight, HubStyle.BAR);
        if (this.stripHeight > 0) {
            HubStyle.filmStrip(graphics, 0, this.width, this.stripHeight);
            HubStyle.filmStrip(graphics, this.height - this.stripHeight, this.width, this.stripHeight);
        }
        if (this.showWordmark()) {
            int y = this.stripHeight + (HEADER_HEIGHT - this.font.lineHeight) / 2 + 1;
            graphics.fill(this.margin, y, this.margin + 3, y + 7, HubStyle.ACCENT);
            graphics.text(this.font, this.wordmark(), this.margin + 7, y, HubStyle.TEXT, false);
        }
        HubStyle.searchField(graphics, this.font, this.searchBox,
            this.inside != null ? "flashback.project_hub.search.inside" : "flashback.project_hub.search", this.searchX, this.searchY, this.searchWidth);
        HubEntry opened = this.insideProject();
        if (opened != null) {
            // Where we are: the name of the opened project, and how much is in it
            int y = this.stripHeight + HEADER_HEIGHT - 22 + (22 - this.font.lineHeight) / 2;
            int room = this.searchX - 10 - this.crumbX;
            Component name = Component.literal(HubStyle.fit(this.font, opened.title, room)).withStyle(ChatFormatting.BOLD);
            graphics.text(this.font, name, this.crumbX, y, HubStyle.TEXT, false);
            String detail = I18n.get("flashback.project_hub.recording_count", opened.project.project().recordings.size())
                + (opened.duration == null ? "" : "  ·  " + opened.duration);
            int detailX = this.crumbX + this.font.width(name) + 8;
            graphics.text(this.font, HubStyle.fit(this.font, detail, this.searchX - 10 - detailX), detailX, y, HubStyle.MUTED, false);
        }
    }

    private void drawChips(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        Chip hovered = this.chipAt(mouseX, mouseY);
        int y = this.chipY();
        for (Chip chip : this.chips) {
            if (chip.tag() != null) {
                HubStyle.chip(graphics, this.font, chip.label(), chip.x(), y, chip.width(), CHIP_HEIGHT, chip.on() ? 2 : 0, chip == hovered);
                continue;
            }
            // A check box: this one is a setting of the list, not something searched for
            boolean lit = chip == hovered;
            int box = chip.x() + 4;
            HubStyle.border(graphics, box, y + 3, 8, 8, chip.on() ? HubStyle.ACCENT : lit ? HubStyle.MUTED : HubStyle.FAINT);
            if (chip.on()) {
                graphics.fill(box + 2, y + 5, box + 6, y + 9, HubStyle.ACCENT);
            }
            graphics.text(this.font, chip.label(), box + 13, y + (CHIP_HEIGHT - this.font.lineHeight) / 2 + 1,
                chip.on() || lit ? HubStyle.TEXT : HubStyle.MUTED, false);
        }
        if (hovered != null && hovered.tag() == null) {
            graphics.setTooltipForNextFrame(this.font, this.font.split(Component.translatable("flashback.project_hub.show_assigned.hint"), 240), mouseX, mouseY);
        }
    }

    private void drawGrid(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (this.reopenTikTok != null || this.visible.isEmpty() && this.groupRows.isEmpty()) {
            // On the way back into a TikTok the list is not shown for the moment it takes to read it
            this.drawEmptyState(graphics);
            return;
        }

        int hovered = this.cardAt(mouseX, mouseY);
        GroupRow hoveredRow = this.groupRowAt(mouseX, mouseY);
        int selected = this.selectedIndex();
        int scroll = (int) Math.round(this.scroll());
        int bottom = this.gridY + this.gridHeight;

        graphics.enableScissor(this.gridX, this.gridY, this.gridX + this.gridWidth, bottom);
        for (GroupRow row : this.groupRows) {
            int y = this.gridY + row.y() - scroll;
            if (y + GROUP_ROW_HEIGHT > this.gridY && y < bottom) {
                this.drawGroupRow(graphics, row, y, row.equals(hoveredRow), mouseX, mouseY);
            }
        }
        for (int index = 0; index < this.visible.size(); index++) {
            int y = this.gridY + this.cardY[index] - scroll;
            if (y + this.cardH[index] > this.gridY && y < bottom) {
                this.drawCard(graphics, this.visible.get(index), this.cardX[index], y, this.cardW[index], this.cardH[index], index == hovered, index == selected || this.isMarked(index));
            }
        }
        if (!this.dragged.isEmpty()) {
            this.drawDropTarget(graphics, mouseX, mouseY, scroll);
        }
        graphics.disableScissor();

        if (hovered >= 0 && this.dragged.isEmpty()) {
            Component hoverInfo = this.visible.get(hovered).hoverInfo();
            if (hoverInfo != null) {
                graphics.setTooltipForNextFrame(this.font, this.font.split(hoverInfo, 240), mouseX, mouseY);
            }
        }

        int maxScroll = this.maxScroll();
        if (maxScroll > 0) {
            int trackX = this.gridX + this.gridWidth + 3;
            int handle = this.scrollHandleHeight();
            int handleY = this.gridY + (int) ((this.gridHeight - handle) * (this.scroll() / maxScroll));
            graphics.fill(trackX, this.gridY, trackX + 2, this.gridY + this.gridHeight, 0xFF1C1E25);
            graphics.fill(trackX - 1, handleY, trackX + 3, handleY + handle, this.draggingScrollbar ? HubStyle.ACCENT : 0xFF62666F);
        }
    }

    /** The group a drop would go to is outlined; the cards being dragged are dimmed. */
    private void drawDropTarget(GuiGraphicsExtractor graphics, int mouseX, int mouseY, int scroll) {
        for (int i = 0; i < this.visible.size(); i++) {
            if (this.dragged.contains(this.visible.get(i))) {
                int y = this.gridY + this.cardY[i] - scroll;
                graphics.fill(this.cardX[i], y, this.cardX[i] + this.cardW[i], y + this.cardH[i], 0x90000000);
            }
        }
        Drop target = this.dropTarget(mouseX, mouseY);
        if (target == null) {
            return;
        }
        if (target.card() != null) {
            int index = this.visible.indexOf(target.card());
            if (index >= 0) {
                HubStyle.border(graphics, this.cardX[index] - 1, this.gridY + this.cardY[index] - scroll - 1,
                    this.cardW[index] + 2, this.cardH[index] + 2, HubStyle.ACCENT);
            }
            return;
        }
        for (GroupRow row : this.groupRows) {
            if (row.kind() == target.row() && Objects.equals(row.group(), target.group())) {
                HubStyle.border(graphics, this.gridX, this.gridY + row.y() - scroll, this.gridWidth, GROUP_ROW_HEIGHT, HubStyle.ACCENT);
            }
        }
    }

    /** Follows the mouse while cards are dragged: what is dragged, and where it would go. */
    private void drawDragGhost(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (this.dragged.isEmpty()) {
            return;
        }
        String what = this.dragged.size() == 1 ? this.dragged.getFirst().title : I18n.get("flashback.project_hub.selected", this.dragged.size());
        Drop target = this.dropTarget(mouseX, mouseY);
        String where = target == null ? null : target.card() == null
            ? new GroupRow(target.row(), target.group(), 0, false, 0).label()
            : target.card().tiktok == null ? target.card().title
            : I18n.get("flashback.tiktok.project_name", target.card().title, target.card().tiktok.nextNumber());
        String text = target == null ? what : what + " → " + where;
        HubStyle.badge(graphics, this.font, HubStyle.fit(this.font, text, 260), mouseX + 10, mouseY + 6, false,
            target == null ? HubStyle.MUTED : HubStyle.ACCENT);
    }

    private void drawGroupRow(GuiGraphicsExtractor graphics, GroupRow row, int y, boolean hovered, int mouseX, int mouseY) {
        int x = this.gridX;
        int right = x + this.gridWidth;
        graphics.fill(x, y, right, y + GROUP_ROW_HEIGHT, hovered ? HubStyle.CARD_HOVER : HubStyle.CARD);
        graphics.fill(x, y, x + 3, y + GROUP_ROW_HEIGHT,
            row.kind() == Row.LOOSE ? HubStyle.ACCENT : HubStyle.groupColour(row.group()));
        int textY = y + (GROUP_ROW_HEIGHT - this.font.lineHeight) / 2 + 1;
        int textX = x + 9;
        if (this.query.isEmpty()) {
            graphics.text(this.font, row.collapsed() ? "▶" : "▼", textX, textY, hovered ? HubStyle.ACCENT : HubStyle.MUTED, false);
            textX += 12;
        }
        if (row.group() != null) {
            int icon = hovered && this.dragged.isEmpty() ? this.groupIconAt(row, mouseX) : 0;
            graphics.text(this.font, "✎", right - GROUP_ICON_WIDTH * 2 + 4, textY, icon == 1 ? HubStyle.ACCENT : HubStyle.FAINT, false);
            graphics.text(this.font, "✖", right - GROUP_ICON_WIDTH + 4, textY, icon == 2 ? HubStyle.ERROR : HubStyle.FAINT, false);
            if (icon != 0) {
                graphics.setTooltipForNextFrame(this.font, Component.translatable(icon == 1
                    ? "flashback.project_hub.groups.rename" : "flashback.project_hub.groups.delete"), mouseX, mouseY);
            }
        }
        String name = HubStyle.fit(this.font, row.label(),
            right - GROUP_ICON_WIDTH * 2 - 40 - textX);
        Component label = Component.literal(name).withStyle(ChatFormatting.BOLD);
        graphics.text(this.font, label, textX, textY, HubStyle.TEXT, false);
        graphics.text(this.font, "(" + row.count() + ")", textX + this.font.width(label) + 5, textY, HubStyle.MUTED, false);
    }

    private void drawEmptyState(GuiGraphicsExtractor graphics) {
        Component message;
        int colour = HubStyle.MUTED;
        if (this.loading || this.reopenTikTok != null) {
            message = Component.translatable("flashback.project_hub.loading").append(" " + LoadingDotsText.get(Util.getMillis()));
        } else if (this.loadFailed) {
            message = Component.translatable("flashback.project_hub.load_failed");
            colour = HubStyle.ERROR;
        } else if (!this.query.isEmpty()) {
            message = Component.translatable("flashback.project_hub.empty.search");
        } else if (this.inside != null) {
            message = Component.translatable("flashback.project_hub.empty.inside");
        } else if (this.tab == Tab.TIKTOKS) {
            message = Component.translatable("flashback.tiktok.none_yet");
        } else {
            // Nothing to list, but there are recordings: all of them are in projects
            message = Component.translatable(this.tab == Tab.RECORDINGS && !this.recordings.isEmpty()
                ? "flashback.project_hub.empty.all_assigned" : "flashback.project_hub.empty.recordings");
        }
        List<FormattedCharSequence> lines = this.font.split(message, Math.min(this.gridWidth - 20, 300));
        int lineHeight = this.font.lineHeight + 2;
        int y = this.gridY + (this.gridHeight - lines.size() * lineHeight) / 2;
        int centre = this.gridX + this.gridWidth / 2;
        for (FormattedCharSequence line : lines) {
            graphics.text(this.font, line, centre - this.font.width(line) / 2, y, colour, false);
            y += lineHeight;
        }
    }

    private void drawCard(GuiGraphicsExtractor graphics, HubEntry entry, int x, int y, int cardWidth, int cardHeight,
                          boolean hovered, boolean selected) {
        int thumbHeight = this.compact ? this.thumbHeight : cardHeight - this.captionHeight();
        int background = selected ? HubStyle.CARD_SELECTED : hovered ? HubStyle.CARD_HOVER : HubStyle.CARD;
        graphics.fill(x, y, x + cardWidth, y + cardHeight, background);

        boolean unavailable = entry.isBroken();
        int titleColour = unavailable ? HubStyle.ERROR
            : entry.summary != null && entry.summary.hasWarning() ? HubStyle.WARNING : HubStyle.TEXT;
        // The label on the picture: what is wrong, else what kind of card this is
        String status;
        int statusColour = HubStyle.ACCENT;
        if (unavailable) {
            status = I18n.get(entry.missing ? "flashback.project_hub.badge.missing"
                : entry.project != null ? "flashback.project_hub.badge.broken" : "flashback.project_hub.badge.incompatible");
            statusColour = HubStyle.ERROR;
        } else if (entry.isConvertible()) {
            status = entry.versionLabel();
            statusColour = HubStyle.WARNING;
        } else if (entry.tiktok != null) {
            status = null;
        } else if (entry.project != null) {
            status = I18n.get(entry.project.isEmpty() ? "flashback.project_hub.badge.empty" : "flashback.project_hub.badge.project");
            if (entry.project.isEmpty()) statusColour = HubStyle.MUTED;
        } else if (entry.slot() >= 0) {
            status = String.valueOf(entry.slot() + 1);
        } else if (this.tab == Tab.RECORDINGS && this.inReview(entry) && this.projectsOf(entry).isEmpty()) {
            status = I18n.get("flashback.tiktok.review");
            statusColour = HubStyle.MUTED;
        } else {
            List<String> owners = this.projectsOf(entry);
            status = owners.isEmpty() ? null : owners.size() == 1 ? I18n.get("flashback.project_hub.badge.in_project", owners.getFirst())
                : I18n.get("flashback.project_hub.badge.in_projects", owners.size());
            statusColour = HubStyle.MUTED;
        }
        String tagLine = entry.tagLine();

        if (this.compact) {
            int thumbX = x + 3;
            int thumbY = y + 3;
            int thumbWidth = entry.tiktok != null ? thumbHeight * 3 / 4 : thumbHeight * 16 / 9;
            this.drawThumbnail(graphics, entry, thumbX, thumbY, thumbWidth, thumbHeight, hovered);
            if (entry.duration != null && this.font.width(entry.duration) + 8 <= thumbWidth) {
                HubStyle.badge(graphics, this.font, entry.duration, thumbX + thumbWidth - 1,
                    thumbY + thumbHeight - this.font.lineHeight - 3, true, HubStyle.TEXT);
            }
            int textX = thumbX + thumbWidth + 6;
            int textWidth = x + cardWidth - 4 - textX;
            graphics.text(this.font, HubStyle.fit(this.font, entry.title, textWidth), textX, y + 7, titleColour, false);
            String detail = unavailable ? status : tagLine.isEmpty() ? entry.detail : entry.detail + "  " + tagLine;
            graphics.text(this.font, HubStyle.fit(this.font, detail, textWidth), textX, y + 20,
                unavailable ? statusColour : entry.project != null || entry.tiktok != null ? HubStyle.ACCENT : HubStyle.MUTED, false);
        } else {
            if (entry.project != null || entry.tiktok != null && entry.tiktok.versions().size() > 1) {
                // A second sheet behind the first: more than one recording or version inside
                graphics.fill(x + 4, y - 2, x + cardWidth - 4, y, 0xFF3A3D47);
            }
            this.drawThumbnail(graphics, entry, x, y, cardWidth, thumbHeight, hovered);
            if (entry.duration != null) {
                HubStyle.badge(graphics, this.font, entry.duration, x + cardWidth - 3,
                    y + thumbHeight - this.font.lineHeight - 4, true, HubStyle.TEXT);
            }
            if (status != null) {
                HubStyle.badge(graphics, this.font, HubStyle.fit(this.font, status, cardWidth - 12), x + 3, y + 3, false, statusColour);
            }
            if (!tagLine.isEmpty()) {
                int room = cardWidth - 12 - (entry.duration == null ? 0 : this.font.width(entry.duration) + 10);
                HubStyle.badge(graphics, this.font, HubStyle.fit(this.font, tagLine, room), x + 3,
                    y + thumbHeight - this.font.lineHeight - 4, false, HubStyle.TAG);
            }
            int textWidth = cardWidth - 10;
            graphics.text(this.font, HubStyle.fit(this.font, entry.title, textWidth), x + 5, y + thumbHeight + 5, titleColour, false);
            graphics.text(this.font, HubStyle.fit(this.font, entry.detail, textWidth), x + 5,
                y + thumbHeight + 6 + this.font.lineHeight, HubStyle.MUTED, false);
        }

        HubStyle.border(graphics, x, y, cardWidth, cardHeight, selected ? HubStyle.ACCENT : hovered ? 0xFF565A65 : 0xFF22242C);
        if (selected) {
            graphics.fill(x, y + cardHeight - 2, x + cardWidth, y + cardHeight, HubStyle.ACCENT);
        }
    }

    private void drawThumbnail(GuiGraphicsExtractor graphics, HubEntry entry, int x, int y, int width, int height, boolean hovered) {
        if (!this.thumbnails.draw(graphics, entry, x, y, width, height)) {
            graphics.fillGradient(x, y, x + width, y + height, HubStyle.THUMB_EMPTY_TOP, HubStyle.THUMB_EMPTY_BOTTOM);
            int centreX = x + width / 2;
            int centreY = y + height / 2;
            if (entry.folder != null) {
                int size = Math.min(32, height - 4);
                graphics.blitSprite(RenderPipelines.GUI_TEXTURED, FOLDER_SPRITE, centreX - size / 2, centreY - size / 2, size, size);
            } else {
                // A plain play mark for a recording with no icon
                for (int i = 0; i < 7; i++) {
                    graphics.fill(centreX - 3 + i, centreY - 6 + i, centreX - 2 + i, centreY + 7 - i, HubStyle.FAINT);
                }
            }
        }
        if (hovered) {
            graphics.fill(x, y, x + width, y + height, 0x18FFFFFF);
        }
    }

    private void drawInfo(GuiGraphicsExtractor graphics) {
        int width = this.infoRight - this.infoX;
        List<HubEntry> selection = this.selectedEntries();
        String title;
        String detail;
        int colour = HubStyle.TEXT;
        if (selection.size() > 1) {
            title = I18n.get("flashback.project_hub.selected", selection.size());
            detail = I18n.get(this.inside != null ? "flashback.project_hub.selected.hint.inside" : "flashback.project_hub.selected.hint");
            colour = HubStyle.ACCENT;
        } else if (selection.size() == 1) {
            HubEntry entry = selection.getFirst();
            title = entry.title;
            detail = entry.detail;
            if (entry.duration != null) detail += "  ·  " + entry.duration;
            if (entry.summary != null && entry.summary.getWorldName() != null) detail += "  ·  " + entry.summary.getWorldName();
            if (!entry.tags.isEmpty()) detail += "  ·  " + entry.tagLine();
        } else {
            if (!this.visible.isEmpty()) {
                String hint = I18n.get(this.inside != null ? "flashback.project_hub.hint.inside"
                    : this.tab == Tab.TIKTOKS && !this.tiktoks.all().isEmpty() ? "flashback.tiktok.hint" : "flashback.project_hub.hint");
                graphics.text(this.font, HubStyle.fit(this.font, hint, width), this.infoX, this.infoY + 5, HubStyle.FAINT, false);
            }
            return;
        }
        graphics.text(this.font, HubStyle.fit(this.font, title, width), this.infoX, this.infoY, colour, false);
        graphics.text(this.font, HubStyle.fit(this.font, detail, width), this.infoX, this.infoY + this.font.lineHeight + 1, HubStyle.MUTED, false);
    }
}
