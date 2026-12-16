package com.moulberry.flashback.screen.project_hub;

import com.moulberry.flashback.project.ReplayProject;
import com.moulberry.flashback.screen.ReplaySummary;
import com.moulberry.flashback.screen.select_replay.PendingSelectionEntry;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** One card: a project, a recording or a folder of recordings. */
final class HubEntry {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy  HH:mm").withZone(ZoneId.systemDefault());

    final String key;
    final String title;
    final String detail;
    @Nullable final String duration;
    private final String searchText;

    @Nullable final ReplaySummary summary;
    @Nullable final Path folder;
    @Nullable final ProjectInfo project;

    private HubEntry(String key, String title, String detail, @Nullable String duration, String searchText,
                     @Nullable ReplaySummary summary, @Nullable Path folder, @Nullable ProjectInfo project) {
        this.key = key;
        this.title = title;
        this.detail = detail;
        this.duration = duration;
        this.searchText = searchText.toLowerCase(Locale.ROOT);
        this.summary = summary;
        this.folder = folder;
        this.project = project;
    }

    /** A project with what is known of its recordings; {@code null} in the list for one that is missing. */
    record ProjectInfo(ReplayProject project, List<ReplaySummary> summaries, @Nullable Component problem) {
        static ProjectInfo of(ReplayProject project, List<ReplaySummary> summaries) {
            return new ProjectInfo(project, summaries, findProblem(project, summaries));
        }

        @Nullable
        private static Component findProblem(ReplayProject project, List<ReplaySummary> summaries) {
            if (summaries.isEmpty()) {
                return Component.translatable("flashback.project.error.empty");
            }
            for (int i = 0; i < summaries.size(); i++) {
                ReplaySummary summary = summaries.get(i);
                if (summary == null) {
                    ReplayProject.Recording recording = project.recordings.get(i);
                    return Component.translatable("flashback.project.error.missing", recording.name(), recording.file());
                }
                if (!summary.canOpen()) {
                    return summary.getHoverInfo();
                }
                ReplaySummary first = summaries.getFirst();
                if (!ProjectEditScreen.sameVersion(first, summary)) {
                    return Component.translatable("flashback.project.error.versions",
                        first.getReplayName(), ReplayProject.versionName(first.getReplayMetadata()),
                        summary.getReplayName(), ReplayProject.versionName(summary.getReplayMetadata()));
                }
            }
            return null;
        }
    }

    @Nullable
    static HubEntry of(PendingSelectionEntry pending) {
        if (pending instanceof PendingSelectionEntry.Replay(ReplaySummary summary)) {
            String world = summary.getWorldName();
            String name = summary.getReplayName();
            return new HubEntry("replay:" + summary.getPath(), name, date(summary.getLastModified()),
                duration(summary.getReplayMetadata().totalTicks),
                name + " " + summary.getReplayId() + " " + (world == null ? "" : world), summary, null, null);
        }
        if (pending instanceof PendingSelectionEntry.Folder folder) {
            String name = folder.path().getFileName().toString();
            return new HubEntry("folder:" + folder.path(), name, I18n.get("flashback.project_hub.recording_count", folder.replayCount()),
                null, name, null, folder.path(), null);
        }
        return null;
    }

    static HubEntry of(ProjectInfo info) {
        ReplayProject project = info.project();
        StringBuilder search = new StringBuilder(project.name);
        for (ReplayProject.Recording recording : project.recordings) {
            search.append(' ').append(recording.name()).append(' ').append(recording.file());
        }
        for (ReplaySummary summary : info.summaries()) {
            if (summary != null && summary.getWorldName() != null) {
                search.append(' ').append(summary.getWorldName());
            }
        }
        String detail = I18n.get("flashback.project_hub.recording_count", project.recordings.size()) + "  ·  " + date(project.modified);
        return new HubEntry("project:" + project.uuid, project.name, detail, duration(project.totalTicks()),
            search.toString(), null, null, info);
    }

    /** What the groups store for a card, null for a folder: those can't be in a group. */
    @Nullable
    String groupKey() {
        if (this.project != null) {
            return ReplayGroups.projectKey(this.project.project().uuid);
        }
        return this.summary != null ? ReplayGroups.recordingKey(this.summary.getPath()) : null;
    }

    boolean matches(String lowerCaseFilter) {
        return lowerCaseFilter.isEmpty() || this.searchText.contains(lowerCaseFilter);
    }

    boolean canRunPrimary() {
        return this.folder != null || !this.isUnavailable();
    }

    boolean isUnavailable() {
        return this.summary != null ? !this.summary.canOpen() : this.project != null && this.project.problem() != null;
    }

    @Nullable
    Component hoverInfo() {
        if (this.project != null) {
            return this.project.problem();
        }
        return this.summary != null ? this.summary.getHoverInfo() : null;
    }

    byte @Nullable [] iconBytes() {
        if (this.summary != null) {
            return this.summary.getIconBytes();
        }
        if (this.project != null) {
            for (ReplaySummary recording : this.project.summaries()) {
                if (recording != null && recording.getIconBytes() != null) {
                    return recording.getIconBytes();
                }
            }
        }
        return null;
    }

    static String date(long millis) {
        return millis > 0 ? DATE.format(Instant.ofEpochMilli(millis)) : "";
    }

    @Nullable
    static String duration(int ticks) {
        if (ticks <= 0) {
            return null;
        }
        int totalSeconds = ticks / 20;
        int hours = totalSeconds / 3600;
        int minutes = totalSeconds / 60 % 60;
        int seconds = totalSeconds % 60;
        return hours > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
            : String.format(Locale.ROOT, "%d:%02d", minutes, seconds);
    }
}
