package com.moulberry.flashback.screen.project_hub;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.RegistryMetaHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;

/** Opening a recording or a project from the hub screens. */
final class HubActions {
    private HubActions() {}

    /**
     * {@code path}: a recording's zip or a project file. {@code mismatched}: the registries it was recorded with when
     * they differ from the current ones (asks first), otherwise null.
     */
    static void open(Screen returnTo, Path path, LinkedHashMap<String, LinkedHashSet<String>> current,
                     @Nullable LinkedHashMap<String, LinkedHashSet<String>> mismatched) {
        Minecraft minecraft = Minecraft.getInstance();
        if (mismatched == null) {
            load(path);
            return;
        }
        minecraft.gui.setScreen(new ConfirmScreen(accepted -> {
            if (accepted) {
                load(path);
            } else {
                minecraft.gui.setScreen(returnTo);
            }
        }, Component.translatable("flashback.screen_registry_mismatch"), RegistryMetaHelper.createMismatchWarning(current, mismatched),
            Component.translatable("selectWorld.backupJoinSkipButton"), CommonComponents.GUI_CANCEL));
    }

    private static void load(Path path) {
        Minecraft.getInstance().setScreenAndShow(new GenericMessageScreen(Component.translatable("flashback.select_replay.data_read")));
        Flashback.openReplayWorld(path);
    }
}
