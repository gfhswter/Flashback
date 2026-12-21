package com.moulberry.flashback.review;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.moulberry.flashback.Flashback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** What a note looked like: the world with the drawing on it, without the panels around it. */
public final class ReviewPictures {
    private static final int WIDTH = 1280;

    private static final class Slot {
        DynamicTexture texture;
        Identifier id;
        int width;
        int height;
    }

    private static int nextId;
    private static final Map<String, Slot> slots = new HashMap<>();
    /** The note that needs a picture, and whether the frame for it is drawn. */
    @Nullable private static UUID waiting;
    private static boolean ready;

    private ReviewPictures() {}

    /** From the next frame. */
    static void take(ReviewNote note) {
        waiting = note.id;
        ready = false;
    }

    static boolean isWaiting() {
        return waiting != null;
    }

    static void drawn() {
        ready = waiting != null;
    }

    /** Render thread: the world is drawn, what lies over it is not. */
    public static void worldDrawn() {
        if (!ready || waiting == null || !ReviewMode.isOn()) return;
        ReviewNotes notes = ReviewMode.notes;
        UUID id = waiting;
        waiting = null;
        ready = false;
        String name = notes.project() + "/" + id + ".png";
        Minecraft minecraft = Minecraft.getInstance();
        Screenshot.takeScreenshot(minecraft.gameRenderer.mainRenderTarget(), image -> Util.ioPool().execute(() -> {
            try (image) {
                write(image, ReviewNotes.folder().resolve(name));
            } catch (IOException | RuntimeException exception) {
                Flashback.LOGGER.error("Unable to save the picture of a note", exception);
                return;
            }
            minecraft.execute(() -> {
                forget(name);
                // The notes may have been read again since
                ReviewNotes now = ReviewMode.isOn() && ReviewMode.notes.project().equals(notes.project()) ? ReviewMode.notes : notes;
                ReviewNote note = now.get(id);
                if (note != null && !name.equals(note.picture)) {
                    note.picture = name;
                    now.save();
                }
            });
        }));
    }

    private static void write(NativeImage image, Path file) throws IOException {
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), "picture-", ".tmp");
        try {
            if (image.getWidth() > WIDTH) {
                try (NativeImage small = new NativeImage(WIDTH, Math.max(1, image.getHeight() * WIDTH / image.getWidth()), false)) {
                    image.resizeSubRectTo(0, 0, image.getWidth(), image.getHeight(), small);
                    small.writeToFile(temporary);
                }
            } else {
                image.writeToFile(temporary);
            }
            Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Draws a picture into the box, all of it. False while there is nothing to draw. */
    static boolean draw(GuiGraphicsExtractor graphics, String name, int x, int y, int width, int height) {
        Slot slot = slots.get(name);
        if (slot == null) {
            slot = new Slot();
            slots.put(name, slot);
            load(slot, name);
        }
        if (slot.texture == null) return false;
        float scale = Math.min(width / (float) slot.width, height / (float) slot.height);
        int w = Math.round(slot.width * scale), h = Math.round(slot.height * scale);
        int left = x + (width - w) / 2, top = y + (height - h) / 2;
        graphics.blit(slot.texture.getTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR),
            left, top, left + w, top + h, 0, 1, 0, 1);
        return true;
    }

    private static void load(Slot slot, String name) {
        Path folder = ReviewNotes.folder().normalize();
        Path file = folder.resolve(name).normalize();
        if (!file.startsWith(folder)) return;
        Minecraft minecraft = Minecraft.getInstance();
        CompletableFuture.supplyAsync(() -> {
            try {
                return NativeImage.read(Files.readAllBytes(file));
            } catch (IOException | RuntimeException exception) {
                Flashback.LOGGER.warn("Unable to read the picture {}", file, exception);
                return null;
            }
        }, Util.ioPool()).thenAcceptAsync(image -> {
            if (image == null) return;
            if (slots.get(name) != slot) {
                image.close();
                return;
            }
            slot.width = image.getWidth();
            slot.height = image.getHeight();
            slot.id = Flashback.createIdentifier("review/picture_" + nextId++);
            slot.texture = new DynamicTexture(() -> "Flashback note picture", image);
            minecraft.getTextureManager().register(slot.id, slot.texture);
        }, minecraft);
    }

    private static void forget(String name) {
        Slot slot = slots.remove(name);
        if (slot != null && slot.id != null) Minecraft.getInstance().getTextureManager().release(slot.id);
    }

    static void close() {
        waiting = null;
        for (String name : java.util.List.copyOf(slots.keySet())) forget(name);
    }
}
