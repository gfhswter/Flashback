package com.moulberry.flashback.state;

import com.moulberry.flashback.Flashback;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

public class EditorStateManager {

    private static long AUTOSAVE_INTERVAL_MILLIS = 30 * 1000; // 30 seconds

    private static final ReentrantLock lock = new ReentrantLock();
    private static UUID currentUuid = null;
    private static EditorState current = null;
    private static long lastSave = 0;

    public static void saveIfNeeded() {
        try {
            lock.lock();

            if (current == null || currentUuid == null) {
                return;
            }

            long currentTime = System.currentTimeMillis();

            if (!current.dirty) {
                lastSave = currentTime;
            } else if (currentTime < lastSave || currentTime - lastSave > AUTOSAVE_INTERVAL_MILLIS) {
                if (current.hasChangedSinceSave()) {
                    save();
                } else {
                    current.dirty = false;
                    lastSave = currentTime;
                }
            }
        } finally {
            lock.unlock();
        }

    }

    private static void save() {
        if (current == null || currentUuid == null) {
            return;
        }

        Path normalPath = getPath(currentUuid, false);
        Path oldPath = getPath(currentUuid, true);

        // Backup
        if (Files.exists(normalPath)) {
            try {
                Files.move(normalPath, oldPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ignored) {}
        }

        // Save
        current.save(normalPath);
        lastSave = System.currentTimeMillis();
    }

    private static void load() {
        lastSave = System.currentTimeMillis();

        Path normalPath = getPath(currentUuid, false);
        Path backupPath = getPath(currentUuid, true);

        if (Files.exists(normalPath)) {
            current = EditorState.load(normalPath);
            if (current == null) {
                try {
                    Files.deleteIfExists(normalPath);
                } catch (IOException ignored) {}
            } else {
                prepareOverdubs();
                return;
            }
        }

        if (Files.exists(backupPath)) {
            current = EditorState.load(backupPath);
            if (current == null) {
                try {
                    Files.deleteIfExists(backupPath);
                } catch (IOException ignored) {}
            } else {
                prepareOverdubs();
                return;
            }
        }

        current = new EditorState();
        prepareOverdubs();
    }

    /** Takes whose file is there but which the project doesn't know (it wasn't saved) come back, switched off. */
    private static void prepareOverdubs() {
        var takes = new java.util.concurrent.CopyOnWriteArrayList<com.moulberry.flashback.overdub.OverdubTake.Reference>();
        if (current.overdubTakes != null) takes.addAll(current.overdubTakes);
        // A damaged project file can contain empty entries, the panels expect every take to have an id
        takes.removeIf(reference -> reference == null || reference.id == null);
        current.overdubTakes = takes;
        try {
            // Takes the project already knows are not read again, a take file can be very large
            java.util.Set<UUID> known = new java.util.HashSet<>();
            for (var reference : takes) known.add(reference.id);
            for (var recovered : com.moulberry.flashback.overdub.OverdubStore.list(currentUuid, known)) {
                if (known.add(recovered.id)) {
                    // A take cut off by a crash goes onto the timeline (OverdubClips.ensureClips), so it is seen
                    recovered.enabled = com.moulberry.flashback.overdub.OverdubStore.wasUnfinished(recovered.id);
                    if (recovered.enabled) recovered.name = net.minecraft.client.resources.language.I18n.get("flashback.overdub.recovered", recovered.name);
                    takes.add(recovered);
                    current.markDirty();
                }
            }
        } catch (Exception e) {
            Flashback.LOGGER.warn("Unable to recover overdub sidecars for {}", currentUuid, e);
        }
    }

    public static void saveNow() {
        lock.lock();
        try {
            save();
        } finally {
            lock.unlock();
        }
    }

    public static void reset() {
        try {
            lock.lock();

            save();
            current = null;
            currentUuid = null;
        } finally {
            lock.unlock();
        }
    }

    @Nullable
    public static EditorState getCurrent() {
        if (Flashback.isExporting()) {
            return Flashback.EXPORT_JOB.getSettings().editorState();
        }
        if (!Flashback.isInReplay()) {
            return null;
        }
        return current;
    }

    public static EditorState get(UUID replayUuid) {
        Objects.requireNonNull(replayUuid);
        try {
            lock.lock();

            if (current == null || !Objects.equals(currentUuid, replayUuid)) {
                save();
                currentUuid = replayUuid;
                load();
            }

            return current;
        } finally {
            lock.unlock();
        }
    }

    private static Path getPath(UUID replayUuid, boolean old) {
        Objects.requireNonNull(replayUuid);

        String filename = replayUuid + ".json";
        if (old) {
            filename += ".old";
        }
        return Flashback.getDataDirectory()
                .resolve("editor_states")
                .resolve(filename);
    }

}
