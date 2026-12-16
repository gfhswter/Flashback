package com.moulberry.flashback.screen.project_hub;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.moulberry.flashback.Flashback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

/** Thumbnails of the cards, decoded in the background the first time a card is on screen. */
final class HubThumbnails implements AutoCloseable {
    private static int nextId = 0;

    private static final class Slot {
        DynamicTexture texture;
        Identifier id;
        int width;
        int height;
    }

    private final Map<String, Slot> slots = new HashMap<>();
    private boolean closed = false;

    /** Draws the thumbnail filling the box (cropped to its shape). Returns false while there is none to draw. */
    boolean draw(GuiGraphicsExtractor graphics, HubEntry entry, int x, int y, int width, int height) {
        Slot slot = this.slots.get(entry.key);
        if (slot == null) {
            slot = new Slot();
            this.slots.put(entry.key, slot);
            this.load(slot, entry);
            return false;
        }
        if (slot.texture == null) {
            return false;
        }

        float boxAspect = width / (float) height;
        float imageAspect = slot.width / (float) slot.height;
        float u0 = 0;
        float u1 = 1;
        float v0 = 0;
        float v1 = 1;
        if (imageAspect > boxAspect) {
            float visible = boxAspect / imageAspect;
            u0 = (1 - visible) / 2;
            u1 = u0 + visible;
        } else {
            float visible = imageAspect / boxAspect;
            v0 = (1 - visible) / 2;
            v1 = v0 + visible;
        }
        // Icons are small: smooth scaling reads as a soft film frame instead of big square pixels
        graphics.blit(slot.texture.getTextureView(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR),
            x, y, x + width, y + height, u0, u1, v0, v1);
        return true;
    }

    private void load(Slot slot, HubEntry entry) {
        byte[] bytes = entry.iconBytes();
        if (bytes == null) {
            return;
        }
        Callable<NativeImage> read = () -> NativeImage.read(bytes);
        Minecraft minecraft = Minecraft.getInstance();
        CompletableFuture.supplyAsync(() -> {
            try {
                return read.call();
            } catch (Exception e) {
                Flashback.LOGGER.warn("Couldn't read thumbnail of {}", entry.title, e);
                return null;
            }
        }, Util.backgroundExecutor()).thenAcceptAsync(image -> {
            if (image == null) {
                return;
            }
            if (this.closed || this.slots.get(entry.key) != slot) {
                image.close();
                return;
            }
            slot.width = image.getWidth();
            slot.height = image.getHeight();
            slot.id = Flashback.createIdentifier("project_hub/thumbnail_" + nextId++);
            slot.texture = new DynamicTexture(() -> "Flashback project thumbnail", image);
            minecraft.getTextureManager().register(slot.id, slot.texture);
        }, minecraft);
    }

    @Override
    public void close() {
        this.closed = true;
        Minecraft minecraft = Minecraft.getInstance();
        for (Slot slot : this.slots.values()) {
            if (slot.id != null) {
                minecraft.getTextureManager().release(slot.id);
            }
        }
        this.slots.clear();
    }
}
