package com.moulberry.flashback.editor.ui.windows;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.configuration.FlashbackConfigV1;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.exporting.ExportJobQueue;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.project.ReplayProject;
import com.moulberry.flashback.project.TikToks;
import com.moulberry.flashback.screen.project_hub.ProjectEditScreen;
import com.moulberry.flashback.screen.project_hub.ProjectHubScreen;
import imgui.moulberry90.ImGui;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;

import java.nio.file.Files;
import java.nio.file.Path;

public class MainMenuBar {

    public static void render() {
        if (ImGui.beginMainMenuBar()) {
            renderInner();
            ImGui.endMainMenuBar();
        }
    }

    private static void exitReplay() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null) {
            minecraft.level.disconnect(Component.empty());
        }
        minecraft.disconnectWithProgressScreen();
    }

    /** Out of the replay and to the list, back to the project or the version that was open. */
    public static void exitToProjects() {
        ReplayProject project = openedProject();
        exitReplay();
        ProjectHubScreen hub = new ProjectHubScreen(new TitleScreen());
        if (project != null) hub.selectProject(project.uuid);
        Minecraft.getInstance().gui.setScreen(hub);
    }

    private static Path cachedProjectPath = null;
    private static long cachedProjectTime = 0;
    private static ReplayProject cachedProject = null;

    /** The project file is only read again after it changed: this is asked every frame while the menu is open. */
    private static ReplayProject readProject(Path file) {
        try {
            long modified = Files.getLastModifiedTime(file).toMillis();
            if (!file.equals(cachedProjectPath) || modified != cachedProjectTime) {
                cachedProject = ReplayProject.load(file);
                cachedProjectPath = file;
                cachedProjectTime = modified;
            }
            return cachedProject;
        } catch (Exception e) {
            return null;
        }
    }

    private static String projectLabel(Path file) {
        ReplayProject project = readProject(file);
        if (project == null) {
            return file.toString();
        }
        TikToks.TikTok tiktok = TikToks.load().of(project.uuid);
        return tiktok == null ? I18n.get("flashback.project.menu.recent", project.name)
            : I18n.get("flashback.tiktok.project_name", tiktok.name(), tiktok.version(project.uuid).number());
    }

    /** The project that is open now, null when it is a single recording. */
    private static ReplayProject openedProject() {
        ReplayServer replayServer = Flashback.getReplayServer();
        if (replayServer == null) {
            return null;
        }
        Path file = ReplayProject.getProjectsFolder().resolve(replayServer.getMetadata().replayIdentifier.toString()).resolve(ReplayProject.FILE_NAME);
        return Files.exists(file) ? readProject(file) : null;
    }

    public static void renderInner() {
        FlashbackConfigV1 config = Flashback.getConfig();

        if (ImGui.beginMenu(I18n.get("flashback.menu.file") + "##File")) {
            if (ImGui.menuItem(I18n.get("flashback.menu.file.export_video") + "##ExportVideo")) {
                StartExportWindow.open();
            }
            if (!ExportJobQueue.queuedJobs.isEmpty()) {
                String name = I18n.get("flashback.menu.file.export_queue", ExportJobQueue.count());
                if (ImGui.menuItem(name + "###QueuedJobs")) {
                    ExportQueueWindow.open();
                }
            }
            if (ImGui.menuItem(I18n.get("flashback.export_screenshot") + "##ExportScreenshot")) {
                ExportScreenshotWindow.open();
            }
            if (ImGui.menuItem(I18n.get("flashback.overdub") + "##Overdub")) {
                OverdubWindow.open();
            }
            ImGui.separator();
            if (ImGui.menuItem(I18n.get("flashback.select_replay.open") + "##Open")) {
                Flashback.openReplayFromFileBrowser();
            }
            if (!config.internal.recentReplays.isEmpty()) {
                if (ImGui.beginMenu(I18n.get("flashback.open_recent_replay") + "##OpenRecentReplay")) {
                    Path replayFolder = Flashback.getReplayFolder();
                    for (String recentReplay : config.internal.recentReplays) {
                        Path path = Path.of(recentReplay);

                        if (Files.exists(path)) {
                            String display = path.toString();

                            try {
                                Path relative = replayFolder.relativize(path);
                                String relativeStr = relative.toString();
                                if (!relativeStr.contains("..")) {
                                    display = relativeStr;
                                }
                            } catch (Exception ignored) {}

                            if (ReplayProject.isProjectFile(path)) {
                                display = projectLabel(path);
                            }

                            if (ImGui.menuItem(display + "##" + recentReplay)) {
                                Flashback.openReplayWorld(path);
                                break;
                            }
                        }
                    }
                    ImGui.endMenu();
                }
            }
            ReplayProject project = openedProject();
            if (project != null && ImGui.menuItem(I18n.get("flashback.project.menu.edit") + "##EditProject")) {
                exitReplay();
                ProjectHubScreen hub = new ProjectHubScreen(new TitleScreen());
                hub.selectProject(project.uuid);
                Minecraft.getInstance().gui.setScreen(ProjectEditScreen.edit(hub, project));
            }
            if (ImGui.menuItem(I18n.get("flashback.exit_replay") + "##ExitReplay")) {
                exitToProjects();
            }
            ImGui.endMenu();
        }
        ReplayServer playing = Flashback.getReplayServer();
        if (playing != null && ImGui.beginMenu(I18n.get("flashback.cut.menu") + "##Cut")) {
            // The same as the buttons next to the timeline
            TimelineWindow.renderCutMenuItems();
            ImGui.endMenu();
        }
        if (playing != null) LiveSceneMenu.render();
        if (playing != null) {
            // After this frame: the windows go away
            if (ImGui.menuItem(I18n.get("flashback.review") + "##Review")) {
                Minecraft.getInstance().schedule(com.moulberry.flashback.review.ReviewMode::start);
            }
            ImGuiHelper.tooltip(I18n.get("flashback.review.tooltip"));
        }

        if (ImGui.menuItem(I18n.get("flashback.preferences") + "##Preferences")) {
            PreferencesWindow.open();
        }

        ImGui.separator();

        if (ImGui.menuItem(I18n.get("flashback.player_list") + "##PlayerList")) {
            WindowType.PLAYER_LIST.toggle();
        }
        if (ImGui.menuItem(I18n.get("flashback.movement") + "##Movement")) {
            WindowType.MOVEMENT.toggle();
        }
        if (ImGui.menuItem(I18n.get("flashback.render_filter") + "##RenderFilter")) {
            WindowType.RENDER_FILTER.toggle();
        }
        if (ImGui.menuItem(I18n.get("flashback.keybinds") + "##Keybinds")) {
            WindowType.KEYBINDS.toggle();
        }
        if (ImGui.menuItem(I18n.get("flashback.skin_library") + "##SkinLibrary")) {
            WindowType.SKIN_LIBRARY.toggle();
        }
        if (ImGui.menuItem(I18n.get("flashback.schematics") + "##Schematics")) {
            WindowType.SCHEMATICS.toggle();
        }

        ImGui.separator();

        if (ImGui.menuItem(I18n.get("flashback.hide_replay_ui") + "##HideReplayUI")) {
            Minecraft.getInstance().gui.hud.toggle();
        }
    }

}
