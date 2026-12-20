package com.moulberry.flashback.scene;

import com.moulberry.flashback.FilePlayerSkin;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.overdub.OverdubStore;
import com.moulberry.flashback.overdub.OverdubTake;
import com.moulberry.flashback.project.ProjectEdits;
import com.moulberry.flashback.project.RecordingTrims;
import com.moulberry.flashback.project.ReplayProject;
import com.moulberry.flashback.record.FlashbackMeta;
import com.moulberry.flashback.record.ReplayExporter;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import net.minecraft.client.resources.language.I18n;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Where a played scene goes: a recording of its own in the list of recordings, put at the end of the project it was
 * played from. A recording that isn't in a project gets one, with all that was done to it in the editor.
 */
final class SceneSaver {
    /** Where the editor opens after the scene: its first tick. */
    record Place(Path replay, UUID id, int tick) {}

    private SceneSaver() {}

    private static String projectName(String recording) {
        String name = I18n.get("flashback.scene.project_name", recording);
        return name.length() > ReplayProject.MAX_NAME_LENGTH ? name.substring(0, ReplayProject.MAX_NAME_LENGTH).strip() : name;
    }

    private static FlashbackMeta metadata(Path recording) throws IOException {
        try (FileSystem files = FileSystems.newFileSystem(recording)) {
            FlashbackMeta metadata = ReplayProject.readMetadata(files);
            if (metadata == null) throw new IOException("No metadata in " + recording);
            return metadata;
        }
    }

    private static String nameOf(Path recording, FlashbackMeta metadata) {
        return metadata.name == null || metadata.name.isBlank() ? recording.getFileName().toString().replaceFirst("\\.zip$", "") : metadata.name;
    }

    /** The project with scenes of this recording, made the first time a scene of it was saved. */
    private static @Nullable ReplayProject projectOf(Path recording, FlashbackMeta metadata) {
        String name = projectName(nameOf(recording, metadata));
        for (ReplayProject project : ReplayProject.loadAll()) {
            if (project.name.equals(name) && !project.recordings.isEmpty()
                && metadata.replayIdentifier.equals(project.recordings.getFirst().uuid())) return project;
        }
        return null;
    }

    /** "Scena 3" when the project has two already. */
    static String nextName(Path replay) {
        int next = 1;
        try {
            ReplayProject project = ReplayProject.isProjectFile(replay) ? ReplayProject.load(replay) : projectOf(replay, metadata(replay));
            if (project != null) {
                for (ReplayProject.Recording recording : project.recordings) {
                    for (int number = next; number <= project.recordings.size(); number++) {
                        if (I18n.get("flashback.scene.name", number).equals(recording.name())) next = number + 1;
                    }
                }
            }
        } catch (Exception e) {
            Flashback.LOGGER.warn("Unable to count the scenes of {}", replay, e);
        }
        return I18n.get("flashback.scene.name", next);
    }

    /** Any thread: packs a finished recording into the list of recordings. */
    static Path pack(Path folder, String name) throws IOException {
        Path replays = Flashback.getReplayFolder();
        Files.createDirectories(replays);
        String file = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").strip();
        while (file.endsWith(".")) file = file.substring(0, file.length() - 1);
        if (file.isEmpty()) file = "scene";
        Path target = replays.resolve(file + ".zip");
        for (int i = 2; Files.exists(target); i++) target = replays.resolve(file + " (" + i + ").zip");
        ReplayExporter.export(folder, target, name);
        if (!Files.isRegularFile(target)) throw new IOException("The scene could not be saved as " + target.getFileName());
        return target;
    }

    /** Client thread, with no replay open. */
    static Place attach(Path replay, Path scene, Map<UUID, FilePlayerSkin> skins) throws IOException {
        EditorStateManager.saveNow();
        FlashbackMeta sceneMetadata = metadata(scene);
        ReplayProject.Recording added = ReplayProject.Recording.of(scene, sceneMetadata);
        dress(sceneMetadata.replayIdentifier, skins);

        ReplayProject project;
        if (ReplayProject.isProjectFile(replay)) {
            project = ReplayProject.load(replay);
        } else {
            FlashbackMeta metadata = metadata(replay);
            project = projectOf(replay, metadata);
            if (project == null) project = projectFrom(replay, metadata);
        }
        int start = project.totalTicks();
        ProjectEdits.apply(project, ProjectEdits.append(project, List.of(added)));
        dress(project.uuid, skins);
        return new Place(project.file(), project.uuid, start);
    }

    /** The actors look the same in the replay as they did in the scene. */
    private static void dress(UUID replay, Map<UUID, FilePlayerSkin> skins) {
        if (skins.isEmpty()) return;
        EditorState state = EditorStateManager.get(replay);
        long stamp = state.acquireWrite();
        try {
            state.skinOverrideFromFile.putAll(skins);
        } finally {
            state.release(stamp);
        }
        state.markDirty();
        EditorStateManager.reset();
    }

    private static ReplayProject projectFrom(Path replay, FlashbackMeta metadata) throws IOException {
        ReplayProject project = ReplayProject.create(projectName(nameOf(replay, metadata)));
        ReplayProject.Recording recording = ReplayProject.Recording.of(replay, metadata);
        project.recordings.add(recording.withCuts(RecordingTrims.get(metadata.replayIdentifier, recording.ticks())));
        project.save();

        EditorStateManager.reset();
        Path states = Flashback.getDataDirectory().resolve("editor_states");
        Path state = states.resolve(metadata.replayIdentifier + ".json");
        if (Files.isRegularFile(state)) {
            // The recording starts at the same tick of the project, so everything stays where it is
            List<OverdubTake.Reference> takes = List.copyOf(EditorStateManager.get(metadata.replayIdentifier).overdubTakes);
            EditorStateManager.reset();
            for (OverdubTake.Reference take : takes) {
                try {
                    OverdubStore.copyForReplay(OverdubStore.path(metadata.replayIdentifier, take.id), OverdubStore.path(project.uuid, take.id), project.uuid);
                } catch (IOException e) {
                    Flashback.LOGGER.warn("Unable to bring the take {} into the project {}", take.id, project.name, e);
                }
            }
            Files.copy(state, states.resolve(project.uuid + ".json"), StandardCopyOption.REPLACE_EXISTING);
        }
        return project;
    }
}
