package com.moulberry.flashback.worldbuild;

import com.mojang.blaze3d.platform.NativeImage;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.ReplayUI;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

/** The files in WorldEdit's folder of schematics, with a picture and the size of each. Client thread, except where it says otherwise. */
public final class SchematicLibrary {
    private SchematicLibrary() {}

    private static final ExecutorService READER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Flashback schematics");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });

    public static final class Entry {
        /** With the folder inside the library, without the extension. */
        public final String name;
        public final Path file;
        final long bytes, modified;
        private @Nullable DynamicTexture picture;
        private @Nullable String size;
        private boolean asked, broken, closed;

        Entry(String name, Path file, long bytes, long modified) {
            this.name = name;
            this.file = file;
            this.bytes = bytes;
            this.modified = modified;
        }

        public boolean isBroken() {
            return this.broken;
        }

        /** As in 5 x 5 x 5; null until it is known. */
        public @Nullable String size() {
            return this.size;
        }

        public String bytesText() {
            return this.bytes < 1024 * 1024 ? Math.max(1, this.bytes / 1024) + " KB" : String.format(Locale.ROOT, "%.1f MB", this.bytes / 1048576.0);
        }

        /** The ImGui texture id, 0 while there is no picture. The first call starts reading. */
        public long picture() {
            if (!this.asked) {
                this.asked = true;
                READER.execute(this::load);
            }
            if (this.picture == null || ReplayUI.imguiRenderer == null) return 0;
            return ReplayUI.imguiRenderer.getTextureId(this.picture.getTextureView());
        }

        /** Reader's thread. The picture and the size are kept, so a big file is only read once. */
        private void load() {
            if (this.closed) return;
            Path folder = FabricLoader.getInstance().getGameDir().resolve("flashback").resolve("schematic_previews");
            String key = UUID.nameUUIDFromBytes((this.file.toAbsolutePath() + "|" + this.bytes + "|" + this.modified).getBytes(StandardCharsets.UTF_8)).toString();
            Path cached = folder.resolve(key + ".png"), cachedSize = folder.resolve(key + ".txt");
            try {
                NativeImage image;
                String size;
                if (Files.exists(cached) && Files.exists(cachedSize)) {
                    size = Files.readString(cachedSize);
                    try (InputStream in = Files.newInputStream(cached)) {
                        image = NativeImage.read(in);
                    }
                } else {
                    BuildShape shape = WorldEditBridge.read(this.file);
                    size = shape.sizeText();
                    image = SchematicPicture.draw(shape);
                    Files.createDirectories(folder);
                    image.writeToFile(cached);
                    Files.writeString(cachedSize, size);
                }
                Minecraft.getInstance().execute(() -> {
                    if (this.closed) {
                        image.close();
                        return;
                    }
                    this.size = size;
                    this.picture = new DynamicTexture(() -> "flashback schematic", image);
                });
            } catch (Exception | LinkageError exception) {
                Flashback.LOGGER.warn("Can't show the schematic {}", this.file, exception);
                this.broken = true;
            }
        }

        private void close() {
            this.closed = true;
            if (this.picture != null) this.picture.close();
            this.picture = null;
        }
    }

    private static List<Entry> entries = List.of();

    public static List<Entry> entries() {
        return entries;
    }

    /** Looks at the folder again; what didn't change keeps its picture. */
    public static void reload() {
        Path folder = WorldEditBridge.schematicsFolder();
        List<Entry> found = new ArrayList<>(), old = new ArrayList<>(entries);
        if (Files.isDirectory(folder)) {
            try (Stream<Path> files = Files.walk(folder)) {
                for (Path file : (Iterable<Path>) files::iterator) {
                    String lower = file.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (!lower.endsWith(".schem") && !lower.endsWith(".schematic") || !Files.isRegularFile(file)) continue;
                    long bytes = Files.size(file), modified = Files.getLastModifiedTime(file).toMillis();
                    Entry same = old.stream().filter(entry -> entry.file.equals(file) && entry.bytes == bytes && entry.modified == modified).findFirst().orElse(null);
                    old.remove(same);
                    String name = folder.relativize(file).toString().replace('\\', '/');
                    found.add(same != null ? same : new Entry(name.substring(0, name.lastIndexOf('.')), file, bytes, modified));
                }
            } catch (IOException | RuntimeException exception) {
                Flashback.LOGGER.error("Can't list the schematics", exception);
            }
        }
        old.forEach(Entry::close);
        found.sort(Comparator.comparing(entry -> entry.name, String.CASE_INSENSITIVE_ORDER));
        entries = found;
    }

    /** The name as a file's, null when nothing is left of it. */
    public static @Nullable String cleanName(String typed) {
        String name = typed.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "").strip();
        while (name.endsWith(".")) name = name.substring(0, name.length() - 1).strip();
        return name.isEmpty() ? null : name;
    }

    public static boolean exists(String name) {
        Path folder = WorldEditBridge.schematicsFolder();
        return Files.exists(folder.resolve(name + ".schem")) || Files.exists(folder.resolve(name + ".schematic"));
    }

    /** @param name already clean; the file stays in its folder */
    public static void rename(Entry entry, String name) throws IOException {
        String old = entry.file.getFileName().toString();
        Path target = entry.file.resolveSibling(name + old.substring(old.lastIndexOf('.')));
        if (!target.equals(entry.file)) Files.move(entry.file, target);
        reload();
    }

    public static void delete(Entry entry) throws IOException {
        Files.deleteIfExists(entry.file);
        reload();
    }

    /** Reads the file away from the client thread, then opens the paste preview. */
    public static void paste(Entry entry) {
        READER.execute(() -> {
            try {
                BuildShape shape = WorldEditBridge.read(entry.file);
                Minecraft.getInstance().execute(() -> PastePreview.start(shape, true));
            } catch (Exception | LinkageError exception) {
                Flashback.LOGGER.error("Can't read the schematic {}", entry.file, exception);
                BuildTools.tell(net.minecraft.client.resources.language.I18n.get("flashback.schematics.broken"));
            }
        });
    }

    /** Saves what is selected in the world. {@code done} gets the problem, or null when it worked. */
    public static void saveSelection(String name, java.util.function.Consumer<@Nullable String> done) {
        BuildTools.onServer(player -> {
            String problem = null;
            try {
                WorldEditBridge.save(player, WorldEditBridge.schematicsFolder().resolve(name + ".schem"));
            } catch (IOException | RuntimeException exception) {
                Flashback.LOGGER.error("Can't save the selection", exception);
                problem = exception.getMessage() == null ? exception.toString() : exception.getMessage();
            }
            String result = problem;
            Minecraft.getInstance().execute(() -> {
                reload();
                done.accept(result);
            });
        });
    }
}
