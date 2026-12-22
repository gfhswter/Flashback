package com.moulberry.flashback.exporting;

import com.moulberry.flashback.Flashback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.resources.SkinManager;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

public class PerfectFrames {

    private static boolean isEnabled = false;
    static List<Consumer<Boolean>> frexFlawlessFrames = new ArrayList<>();

    private static final Set<UUID> ignoreSkinLoading = new HashSet<>();

    // Skins of player heads (worn, held, placed as blocks) that a frame needed before they were loaded
    private static final Set<CompletableFuture<?>> headSkins = new HashSet<>();

    /** A head is drawn with this skin, a future. Until it is loaded the game draws a default face. */
    public static void headSkinNeeded(Object skin) {
        if (isEnabled && skin instanceof CompletableFuture<?> future && !future.isDone() && Minecraft.getInstance().isSameThread()) {
            headSkins.add(future);
        }
    }

    /** Whether the frame just drawn has heads with a default face instead of their own. */
    public static boolean isMissingHeadSkins() {
        return !headSkins.isEmpty();
    }

    public static void enable() {
        isEnabled = true;
        ignoreSkinLoading.clear();
        headSkins.clear();
        for (Consumer<Boolean> frexFlawlessFramesConsumer : frexFlawlessFrames) {
            frexFlawlessFramesConsumer.accept(true);
        }
    }

    public static void disable() {
        isEnabled = false;
        ignoreSkinLoading.clear();
        headSkins.clear();
        for (Consumer<Boolean> frexFlawlessFramesConsumer : frexFlawlessFrames) {
            frexFlawlessFramesConsumer.accept(false);
        }
    }

    public static boolean isEnabled() {
        return isEnabled;
    }

    public static void waitUntilFrameReady() {
        long start = System.currentTimeMillis();
        while (!isFrameReady(start)) {
            LockSupport.parkNanos("waiting for frame to be ready", 100000L);
            Minecraft.getInstance().runAllTasks();
        }
    }

    private static boolean isFrameReady(long start) {
        long current = System.currentTimeMillis();
        boolean forceFrameReady = current - start > 15000;

        ClientLevel level = Minecraft.getInstance().level;
        SkinManager skinManager = Minecraft.getInstance().getSkinManager();

        headSkins.removeIf(CompletableFuture::isDone);
        if (!headSkins.isEmpty()) {
            if (!forceFrameReady) {
                return false;
            }
            Flashback.LOGGER.error("Took too long to load the skins of {} player heads", headSkins.size());
            headSkins.clear();
        }

        if (level != null) {
            if (forceFrameReady) {
                Flashback.LOGGER.error("Waiting for skin loading took too long, ignoring...");
                for (AbstractClientPlayer player : level.players()) {
                    if (player == Minecraft.getInstance().player) {
                        continue;
                    }
                    PlayerInfo playerInfo = player.getPlayerInfo();
                    if (playerInfo != null && !skinManager.get(playerInfo.getProfile()).isDone()) {
                        Flashback.LOGGER.error("Took too long to load skin for {}", player.getUUID());
                        ignoreSkinLoading.add(player.getUUID());
                    }
                }
            } else {
                for (AbstractClientPlayer player : level.players()) {
                    if (player == Minecraft.getInstance().player) {
                        continue;
                    }
                    if (ignoreSkinLoading.contains(player.getUUID())) {
                        continue;
                    }
                    PlayerInfo playerInfo = player.getPlayerInfo();
                    if (playerInfo != null && !skinManager.get(playerInfo.getProfile()).isDone()) {
                        return false;
                    }
                }
            }
        }

        return true;
    }

}
