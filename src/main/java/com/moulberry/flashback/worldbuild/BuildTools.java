package com.moulberry.flashback.worldbuild;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.playback.ReplayServer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.UUID;
import java.util.function.Consumer;

/** The WorldEdit selection and clipboard as seen by the client, and which tool the mouse and the keys belong to while building (F4). */
public final class BuildTools {
    private BuildTools() {}

    private static final boolean WORLD_EDIT = FabricLoader.getInstance().isModLoaded("worldedit");

    /** Null when nothing is selected. Written by the replay server's thread. */
    static volatile WorldEditBridge.@Nullable Selection selection;
    private static @Nullable Object clipboardKey;
    private static @Nullable ReplayServer watched;
    private static boolean failed;

    public static void register() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server instanceof ReplayServer replay) tickServer(replay);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            if (server instanceof ReplayServer) serverStopped();
        });
    }

    public static boolean hasWorldEdit() {
        return WORLD_EDIT;
    }

    public static boolean hasSelection() {
        return selection != null;
    }

    /** The box of the selection as text, null when nothing is selected. */
    public static @Nullable String selectionSize() {
        var selected = selection;
        return selected == null ? null : sizeText(selected.box());
    }

    static String sizeText(int[] box) {
        return (box[3] - box[0] + 1) + " x " + (box[4] - box[1] + 1) + " x " + (box[5] - box[2] + 1);
    }

    /** Replay server's thread, every tick. */
    private static void tickServer(ReplayServer server) {
        if (!WORLD_EDIT || failed || Flashback.EXPORT_JOB != null) return;
        ServerPlayer player = viewer(server);
        if (player == null) {
            selection = null;
            return;
        }
        try {
            selection = WorldEditBridge.selection(player);
            Object key = WorldEditBridge.clipboardKey(player);
            boolean changed = server == watched && key != null && key != clipboardKey;
            watched = server;
            clipboardKey = key;
            if (changed) tell(I18n.get("flashback.build.copied", Flashback.pastePreviewKeyBind.getTranslatedKeyMessage().getString()));
        } catch (RuntimeException | LinkageError exception) {
            // Another version of WorldEdit: building still works, only without these tools
            failed = true;
            selection = null;
            Flashback.LOGGER.error("Can't read the WorldEdit selection", exception);
        }
    }

    private static void serverStopped() {
        selection = null;
        clipboardKey = null;
        watched = null;
        Minecraft.getInstance().execute(() -> {
            SelectionFrame.drop();
            PastePreview.forget();
        });
    }

    private static @Nullable ServerPlayer viewer(ReplayServer server) {
        var local = Minecraft.getInstance().player;
        return local == null ? null : server.getPlayerList().getPlayer(local.getUUID());
    }

    /** Runs {@code action} for the local viewer on the replay server's thread. */
    public static void onServer(Consumer<ServerPlayer> action) {
        ReplayServer server = Flashback.getReplayServer();
        var local = Minecraft.getInstance().player;
        if (server == null || local == null) return;
        UUID id = local.getUUID();
        server.execute(() -> {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null) return;
            try {
                action.accept(player);
            } catch (RuntimeException exception) {
                Flashback.LOGGER.error("Building in the replay failed", exception);
                tell(I18n.get("flashback.build.failed", exception.getMessage() == null ? exception.toString() : exception.getMessage()));
            }
        });
    }

    /** Any thread. Above the hotbar while building, in the editor's corner otherwise. */
    static void tell(String text) {
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.execute(() -> {
            if (ReplayUI.isActive()) ReplayUI.setInfoOverlayShort(text);
            else if (minecraft.player != null) minecraft.player.sendOverlayMessage(Component.literal(text));
        });
    }

    /** Somebody is in the replay's world in edit mode, so the mouse aims with the crosshair. */
    static boolean building() {
        Minecraft minecraft = Minecraft.getInstance();
        return Flashback.isInReplay() && Flashback.EXPORT_JOB == null && minecraft.player != null && minecraft.level != null
            && !minecraft.player.isSpectator() && !ReplayUI.isActive();
    }

    private static boolean takesInput() {
        return building() && Minecraft.getInstance().gui.screen() == null;
    }

    /** Every client tick. */
    public static void tickClient() {
        while (Flashback.pastePreviewKeyBind.consumeClick()) {
            if (!building()) continue;
            if (!WORLD_EDIT) {
                tell(I18n.get("flashback.schematics.no_worldedit"));
                continue;
            }
            onServer(player -> {
                BuildShape shape = WorldEditBridge.clipboard(player);
                if (shape == null || shape.count() == 0) tell(I18n.get("flashback.build.nothing_copied"));
                else Minecraft.getInstance().execute(() -> PastePreview.start(shape, false));
            });
        }
        if (!takesInput()) SelectionFrame.drop();
        PastePreview.tick();
    }

    /** @return true when the click is used up here and the game must not see it */
    public static boolean mouseButton(int button, boolean down) {
        if (!takesInput()) return false;
        if (PastePreview.isOpen()) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && down) PastePreview.confirm();
            return down && button == GLFW.GLFW_MOUSE_BUTTON_LEFT;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
        return down ? SelectionFrame.grab() : SelectionFrame.release();
    }

    public static boolean scroll(double amount) {
        if (!takesInput() || !PastePreview.isOpen() || amount == 0) return false;
        PastePreview.lift(amount > 0 ? 1 : -1);
        return true;
    }

    public static boolean key(int key, boolean down) {
        if (!down || !takesInput() || !PastePreview.isOpen()) return false;
        switch (key) {
            case GLFW.GLFW_KEY_G -> PastePreview.toggleFollowing();
            case GLFW.GLFW_KEY_R -> PastePreview.rotate();
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> PastePreview.confirm();
            case GLFW.GLFW_KEY_ESCAPE -> PastePreview.cancel();
            default -> {
                return false;
            }
        }
        return true;
    }
}
