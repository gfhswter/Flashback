package com.moulberry.flashback.overdub;

import com.mojang.authlib.GameProfile;
import com.moulberry.flashback.FilePlayerSkin;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.record.Recorder;
import com.moulberry.flashback.record.ReplayExporter;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.worldexport.ReplayWorldExporter;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Coordinates leaving the editor, recording a take, and returning without changing the source archive. */
public final class OverdubSession {
    public enum Stage { IDLE, PREPARING, LOADING, RECORDING, SAVING, RETURNING, SAVE_FAILED }

    private static volatile Stage stage = Stage.IDLE;
    private static volatile String lastError = "";
    // Not an error: why the last take is shorter than recorded (it hit the size limit)
    private static volatile String lastNotice = "";
    private static volatile Context context;
    private static long deadline;
    // While non-zero the take's world stays frozen behind the "3, 2, 1" screen
    private static volatile long countdownEndsAt = 0;
    private static Vec3 countdownPosition;
    // Another take of the same moment, started once the finished one is saved and the replay is back
    private static volatile Retake pendingRetake;
    // Client thread: when the last measured part of getting into or out of a take began
    private static long lapStartedAt;

    /** Logs how long the part of loading that just ended took, so slow takes can be told apart. */
    private static void lap(String part) {
        long now = System.nanoTime();
        Flashback.LOGGER.info("Overdub timing: {} {} ms", part, (now - lapStartedAt) / 1_000_000);
        lapStartedAt = now;
    }

    private record Retake(int tick, String name, GameType gameType, @Nullable UUID replacedPlayer, long deadline,
                          @Nullable UUID slot, int maxTicks, @Nullable Setup setup) {
    }

    // The take saved last and its replay: "Jeszcze raz" records it again from the same tick (roadmap 31)
    private static volatile @Nullable Retake lastTake;
    private static volatile @Nullable UUID lastTakeReplay;
    private static volatile long lastTakeSavedAt;
    private static volatile boolean againDismissed;

    /** Whether "Jeszcze raz" can record the last saved take again now: back in its replay, nothing else going on. */
    public static boolean canAgain() {
        ReplayServer replay = Flashback.getReplayServer();
        return lastTake != null && stage == Stage.IDLE && pendingRetake == null && replay != null
            && replay.getMetadata().replayIdentifier.equals(lastTakeReplay);
    }

    /** The last saved take's name, or null. */
    public static @Nullable String lastTakeName() {
        Retake last = lastTake;
        return last == null ? null : last.name();
    }

    /** When the last take was saved (ms), for the banner in the editor. */
    public static long lastTakeSavedAt() {
        return lastTakeSavedAt;
    }

    public static boolean againDismissed() {
        return againDismissed;
    }

    public static void dismissAgain() {
        againDismissed = true;
    }

    /**
     * "Jeszcze raz" after a take (e.g. after a fight): the same take once more from the same tick, with the same
     * character, length, equipment and clip; the new attempt is called "… (2)", "… (3)" and the saved one stays in the
     * clip's attempts.
     */
    public static boolean again() {
        Retake last = lastTake;
        if (last == null || !canAgain()) return false;
        lastError = "";
        lastNotice = "";
        againDismissed = true;
        pendingRetake = new Retake(last.tick(), nextAttempt(lastTakeReplay, last.slot(), last.name()), last.gameType(), last.replacedPlayer(), 0,
            last.slot(), last.maxTicks(), last.setup());
        return true;
    }

    /**
     * How a new character enters the take: whose skin it wears and where it stands. Null fields keep the
     * defaults (the skin of the person recording, the place of the camera).
     */
    public record Setup(@Nullable UUID skinSource, @Nullable Vec3 start, float yaw, @Nullable String[] loadout, int selectedSlot) {
    }

    private static final net.minecraft.world.entity.EquipmentSlot[] WORN = {net.minecraft.world.entity.EquipmentSlot.OFFHAND,
        net.minecraft.world.entity.EquipmentSlot.HEAD, net.minecraft.world.entity.EquipmentSlot.CHEST,
        net.minecraft.world.entity.EquipmentSlot.LEGS, net.minecraft.world.entity.EquipmentSlot.FEET};

    private static net.minecraft.world.item.ItemStack decodeItem(String snbt, net.minecraft.core.HolderLookup.Provider registries) {
        try {
            return net.minecraft.world.item.ItemStack.CODEC.parse(registries.createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE),
                net.minecraft.nbt.TagParser.parseCompoundFully(snbt)).result().orElse(net.minecraft.world.item.ItemStack.EMPTY);
        } catch (Exception e) {
            return net.minecraft.world.item.ItemStack.EMPTY;
        }
    }

    /** Server thread of the playable world, before the first frame is captured. */
    static void applyLoadout(ServerPlayer player, @Nullable Setup setup) {
        if (setup == null || setup.loadout() == null) return;
        boolean any = false;
        String[] items = setup.loadout();
        for (int i = 0; i < items.length; i++) {
            if (items[i] == null) continue;
            var stack = decodeItem(items[i], player.registryAccess());
            if (stack.isEmpty()) continue;
            any = true;
            if (i < 9) player.getInventory().setItem(i, stack);
            else if (i - 9 < WORN.length) player.setItemSlot(WORN[i - 9], stack);
        }
        if (any) {
            player.getInventory().setSelectedSlot(Math.clamp(setup.selectedSlot(), 0, 8));
            player.inventoryMenu.broadcastChanges();
        }
    }

    private static final class Context {
        UUID replayId;
        Path replayPath;
        int tick;
        String name;
        UUID replacedPlayer;
        GameProfile profile;
        FilePlayerSkin fileSkin;
        String displayName;
        GameType gameType;
        volatile ServerPlayer player;
        OverdubTake take;
        Path recordingFolder;
        Path worldFolder;
        Recorder pendingBackup;
        final Map<UUID, Boolean> previousEnabled = new HashMap<>();
        int preparationServerTick;
        // The clip on the timeline this take is recorded for, and its length (0: until the player ends it)
        UUID slot;
        int maxTicks;
        String dimension;
        Setup setup;
        // 0 not started, 1 the replay is being sampled, 2 done
        int ghostPhase;
        // How the playable world opened, for the next attempt in the same world
        com.moulberry.flashback.worldexport.ReplayWorldSnapshot.StartState startState;
        // Next attempt in the same world: client ticks for the restored world to arrive, and where the player stands
        int settleTicks;
        Vec3 restartPosition;
    }

    private OverdubSession() {}

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(OverdubSession::tick);
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("flashback", "overdub"), (graphics, delta) -> {
            if (stage == Stage.SAVE_FAILED) {
                // Without this nothing tells the player that the take waits for them in the pause menu
                Minecraft minecraft = Minecraft.getInstance();
                graphics.text(minecraft.font, Component.translatable("flashback.overdub.save_failed_hud", lastError), 8, 8, 0xFFFF5555, true);
                graphics.text(minecraft.font, Component.translatable("flashback.overdub.save_failed_hint"), 8, 20, 0xFFB0B0B0, true);
            }
            if (stage == Stage.RECORDING && countdownEndsAt == 0) {
                Minecraft minecraft = Minecraft.getInstance();
                graphics.text(minecraft.font, Component.translatable("flashback.overdub.recording_hud", recordedTicks(),
                    Flashback.retakeOverdubKeyBind.getTranslatedKeyMessage()), 8, 8, 0xFFFF5555, true);
                Context active = context;
                if (active != null) {
                    // Where the recording is on the timeline of the replay
                    int now = active.tick + recordedTicks();
                    int width = Math.min(260, graphics.guiWidth() - 16);
                    int left = (graphics.guiWidth() - width) / 2;
                    int top = 8;
                    if (active.maxTicks > 0) {
                        int filled = Math.clamp((int) ((long) width * recordedTicks() / active.maxTicks), 0, width);
                        graphics.fill(left - 1, top - 1, left + width + 1, top + 7, 0xC0000000);
                        graphics.fill(left, top, left + width, top + 6, 0xFF3A3A3A);
                        graphics.fill(left, top, left + filled, top + 6, 0xFFFF5555);
                        graphics.fill(left + filled - 1, top - 2, left + filled + 1, top + 8, 0xFFFFFFFF);
                        graphics.text(minecraft.font, Component.literal(timelineTime(active.tick)), left, top + 10, 0xFFB0B0B0, true);
                        String end = timelineTime(active.tick + active.maxTicks);
                        graphics.text(minecraft.font, Component.literal(end), left + width - minecraft.font.width(end), top + 10, 0xFFB0B0B0, true);
                    }
                    int speed = Math.clamp(Flashback.getConfig().internal.overdubSpeedPercent, 10, 100);
                    String middle = timelineTime(now) + (speed < 100 ? "  \u00b7  " + speed + "%" : "");
                    graphics.centeredText(minecraft.font, Component.literal(middle), graphics.guiWidth() / 2, top + 10, 0xFFFFFFFF);
                }
                int edge = com.moulberry.flashback.worldexport.TakeTerrain.edgeBlocks();
                if (edge >= 0) {
                    Component warning = Component.translatable("flashback.overdub.edge_hud", edge);
                    graphics.text(minecraft.font, warning, (graphics.guiWidth() - minecraft.font.width(warning)) / 2, graphics.guiHeight() / 2 + 24, 0xFFFFAA00, true);
                }
                if (!Flashback.rewindOverdubKeyBind.isUnbound()) {
                    graphics.text(minecraft.font, Component.translatable("flashback.overdub.rewind_hud",
                        Flashback.rewindOverdubKeyBind.getTranslatedKeyMessage(), rewindSeconds()), 8, 20, 0xFFB0B0B0, true);
                }
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            Context active = context;
            if (stage == Stage.RECORDING && active != null && active.player != null && active.player.level().getServer() == server) {
                // The stand-ins show the replay tick of the frame recorded right after this (the handler below)
                OverdubGhosts.tick(server, OverdubRecorder.currentFrame(server));
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(OverdubRecorder::capture);
        // Stand-ins of the replay's characters can be fought, but only by the player of the take
        net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents.ALLOW_DAMAGE.register(
            (entity, source, amount) -> OverdubGhosts.allowDamage(entity, source));
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            Context active = context;
            if (stage == Stage.RECORDING && active != null && active.player != null && active.player.level().getServer() == server) {
                // The server is still alive here: preserve the take even after Save and Quit.
                stage = Stage.SAVING;
                try {
                    if (OverdubRecorder.tickCount() == 0) OverdubRecorder.capture(server);
                    OverdubTake take = OverdubRecorder.finish();
                    Minecraft.getInstance().schedule(() -> saveFinishedCapture(active, take));
                } catch (Exception error) {
                    Minecraft.getInstance().schedule(() -> fail(error));
                }
            }
        });
    }

    private static String timelineTime(int ticks) {
        int tenths = Math.max(0, ticks) / 2;
        return String.format(java.util.Locale.ROOT, "%d:%02d.%d", tenths / 600, tenths / 10 % 60, tenths % 10);
    }

    public static Stage stage() { return stage; }
    public static String lastError() { return lastError; }
    public static String lastNotice() { return lastNotice; }
    public static boolean isRecording() { return stage == Stage.RECORDING; }
    /** The player of the take being recorded (server side), or null. */
    public static @Nullable ServerPlayer takePlayer() {
        Context active = context;
        return stage == Stage.RECORDING && active != null ? active.player : null;
    }
    public static boolean isBusy() { return stage != Stage.IDLE || com.moulberry.flashback.scene.LiveScene.isActive(); }
    public static int recordedTicks() { return OverdubRecorder.tickCount(); }
    public static boolean isCountingDown() { return countdownEndsAt != 0; }
    public static long countdownRemainingMillis() { return countdownEndsAt == 0 ? 0 : Math.max(0, countdownEndsAt - System.currentTimeMillis()); }
    public static boolean isRetakePending() { return pendingRetake != null; }

    /**
     * Saves the take being recorded and records another one from the same tick with the same character.
     * The saved take stays in the list, switched off, like any earlier attempt.
     */
    public static void retake() {
        Context active = context;
        if (stage != Stage.RECORDING || active == null || countdownEndsAt != 0 || OverdubRecorder.tickCount() == 0) return;
        pendingRetake = new Retake(active.tick, nextAttempt(active.replayId, active.slot, active.name), active.gameType, active.replacedPlayer, 0,
            active.slot, active.maxTicks, active.setup);
        finish();
    }

    private static int rewindSeconds() {
        return Math.clamp(Flashback.getConfig().internal.overdubRewindSeconds, 1, 30);
    }

    /**
     * Goes back a few seconds in the take being recorded and plays on from there: the world, the nearby entities
     * and the character return to that moment, the recording after it is dropped. The countdown runs again first.
     */
    public static void rewind(int seconds) {
        Context active = context;
        if (stage != Stage.RECORDING || active == null || active.player == null || countdownEndsAt != 0 || OverdubRecorder.tickCount() <= 1) return;
        var server = active.player.level().getServer();
        int ticks = Math.max(1, seconds) * 20;
        countdownEndsAt = Long.MAX_VALUE;
        server.submit(() -> {
            server.tickRateManager().setFrozen(true);
            return OverdubRecorder.rewind(server, ticks);
        }).whenComplete((position, error) -> Minecraft.getInstance().schedule(() -> {
            if (context != active || stage != Stage.RECORDING) return;
            if (error != null) Flashback.LOGGER.warn("Unable to rewind the take", error);
            Minecraft minecraft = Minecraft.getInstance();
            countdownPosition = position;
            int countdownSeconds = Math.max(0, Math.min(10, Flashback.getConfig().internal.overdubCountdownSeconds));
            if (countdownSeconds > 0 && position != null) {
                countdownEndsAt = System.currentTimeMillis() + countdownSeconds * 1000L;
                minecraft.gui.setScreen(new OverdubCountdownScreen());
            } else {
                countdownEndsAt = 0;
                countdownPosition = null;
                resume(active);
            }
        }));
    }

    public static String nextAttemptName(String name) {
        return nextAttemptName(name, OverdubClips.attemptNumber(name));
    }

    /** The name with the attempt after {@code highest}: "Walka (4)" for "Walka" or "Walka (2)" and 3. */
    public static String nextAttemptName(String name, int highest) {
        String next = OverdubClips.baseName(name) + " (" + (highest + 1) + ")";
        return next.length() > 128 ? name : next;
    }

    private static String nextAttempt(@Nullable UUID replayId, @Nullable UUID slot, String name) {
        EditorState editor = replayId == null ? null : EditorStateManager.get(replayId);
        return editor == null ? nextAttemptName(name) : OverdubClips.nextAttemptName(editor, slot, name);
    }

    /**
     * Records a take for a clip on the timeline: the replay goes to the start of the clip first, the recording
     * ends by itself after {@code maxTicks} and lands in the clip with this slot.
     */
    public static void startAt(int tick, String name, GameType gameType, @Nullable UUID replacedPlayer, @Nullable UUID slot, int maxTicks,
                               @Nullable Setup setup) {
        if (isBusy() || pendingRetake != null) return;
        lastError = "";
        lastNotice = "";
        pendingRetake = new Retake(Math.max(0, tick), name, gameType, replacedPlayer, 0, slot, Math.max(0, maxTicks), setup);
    }

    public static void start(String name, GameType gameType, @Nullable UUID replacedPlayer) {
        start(name, gameType, replacedPlayer, null, 0, null);
    }

    public static void start(String name, GameType gameType, @Nullable UUID replacedPlayer, @Nullable UUID slot, int maxTicks) {
        start(name, gameType, replacedPlayer, slot, maxTicks, null);
    }

    public static void start(String name, GameType gameType, @Nullable UUID replacedPlayer, @Nullable UUID slot, int maxTicks,
                             @Nullable Setup setup) {
        Minecraft minecraft = Minecraft.getInstance();
        ReplayServer replay = Flashback.getReplayServer();
        if (isBusy()) throw new IllegalStateException("An overdub session is already active");
        if (replay == null || minecraft.level == null || minecraft.player == null) throw new IllegalStateException("Open a replay first");
        if (Flashback.isExporting() || Flashback.RECORDER != null) throw new IllegalStateException("Finish the current recording/export first");
        if (gameType == GameType.SPECTATOR) throw new IllegalArgumentException("Choose a playable game mode");
        if (Flashback.getRecordingIncompatibleMods() != null) throw new IllegalStateException("Installed mods are incompatible with recording");
        Path replayPath = Flashback.getOpenedReplayPath();
        if (replayPath == null || !Files.isRegularFile(replayPath)) throw new IllegalStateException("The source replay archive is missing");

        EditorState editor = replay.getEditorState();
        Context next = new Context();
        next.replayId = replay.getMetadata().replayIdentifier;
        next.replayPath = replayPath;
        next.tick = replay.getReplayTick();
        next.name = name == null || name.isBlank() ? OverdubClips.nextTakeName(editor) : name.trim();
        if (next.name.length() > 128) throw new IllegalArgumentException("Take names may contain at most 128 characters");
        next.gameType = gameType;
        next.replacedPlayer = replacedPlayer;
        next.slot = slot != null ? slot : UUID.randomUUID();
        next.setup = setup;
        next.maxTicks = Math.clamp(maxTicks, 0, OverdubTake.MAX_DURATION_TICKS);
        next.dimension = minecraft.level.dimension().identifier().toString();
        next.profile = minecraft.getGameProfile();
        if (replacedPlayer != null) {
            if (!(minecraft.level.getEntities().get(replacedPlayer) instanceof Player source) || source == minecraft.player) {
                throw new IllegalArgumentException("The selected player is not loaded at this tick");
            }
            next.profile = editor.skinOverride.getOrDefault(replacedPlayer, source.getGameProfile());
            next.fileSkin = editor.skinOverrideFromFile.get(replacedPlayer);
            next.displayName = editor.nameOverride.getOrDefault(replacedPlayer, source.getGameProfile().name());
        } else if (setup != null) {
            FilePlayerSkin librarySkin = setup.skinSource() == null ? null : com.moulberry.flashback.skins.SkinLibrary.bySource(setup.skinSource());
            if (librarySkin != null) {
                // A new character in a skin from the library; like below, the name of the take is its nick
                String nick = OverdubClips.baseName(next.name).replaceAll("[^A-Za-z0-9_]", "_");
                if (nick.length() > 16) nick = nick.substring(0, 16);
                if (!nick.isBlank()) next.profile = new GameProfile(next.profile.id(), nick, next.profile.properties());
                next.fileSkin = librarySkin;
            } else if (setup.skinSource() != null && minecraft.level.getEntities().get(setup.skinSource()) instanceof Player source
                    && source != minecraft.player) {
                // A new character with the look of a recorded player; the name of the take is its nick
                GameProfile look = editor.skinOverride.getOrDefault(setup.skinSource(), source.getGameProfile());
                // Every attempt is the same character: "(2)" stays out of its nick
                String nick = OverdubClips.baseName(next.name).replaceAll("[^A-Za-z0-9_]", "_");
                if (nick.length() > 16) nick = nick.substring(0, 16);
                next.profile = new GameProfile(look.id(), nick.isBlank() ? look.name() : nick, look.properties());
                next.fileSkin = editor.skinOverrideFromFile.get(setup.skinSource());
            }
        }
        replay.replayPaused = true;
        switchOffPreviousAttempts(editor, next, slot);
        next.preparationServerTick = replay.getTickCount();
        context = next;
        OverdubClips.suppressedSlot = next.slot;
        lastError = "";
        lastNotice = "";
        stage = Stage.PREPARING;
        lapStartedAt = System.nanoTime();
        deadline = System.currentTimeMillis() + 30_000;
    }

    private static void switchOffPreviousAttempts(EditorState editor, Context next, @Nullable UUID slot) {
        long stamp = editor.acquireWrite();
        try {
            for (OverdubTake.Reference previous : editor.overdubTakes) {
                // Timeline attempts in this slot are suppressed individually below, without muting their whole row.
                if (previous.isPreviousAttempt(slot, next.tick, next.replacedPlayer)
                        && !(previous.onTimeline && next.slot.equals(previous.slot))) {
                    next.previousEnabled.put(previous.id, previous.enabled);
                    OverdubClips.setEnabled(editor, stamp, previous, false);
                }
            }
            if (!next.previousEnabled.isEmpty()) editor.markDirty();
        } finally {
            editor.release(stamp);
        }
    }

    private static volatile boolean leftoversChecked = false;

    /** Once per game start, at the title screen: worlds that older versions left after a take are removed. */
    private static void removeLeftoverWorlds(Minecraft minecraft) {
        if (leftoversChecked || stage != Stage.IDLE || context != null || minecraft.level != null || minecraft.getSingleplayerServer() != null
                || !(minecraft.gui.screen() instanceof net.minecraft.client.gui.screens.TitleScreen)) return;
        leftoversChecked = true;
        Path saves = minecraft.getLevelSource().getBaseDir();
        CompletableFuture.supplyAsync(() -> {
            int removed = 0;
            try {
                for (Path folder : OverdubWorlds.leftovers(saves, null)) {
                    try {
                        org.apache.commons.io.FileUtils.deleteDirectory(folder.toFile());
                        removed++;
                        Flashback.LOGGER.info("Removed the leftover overdub world {}", folder.getFileName());
                    } catch (Exception error) {
                        Flashback.LOGGER.warn("Unable to remove the leftover overdub world {}", folder, error);
                    }
                }
            } catch (Exception error) {
                Flashback.LOGGER.warn("Unable to look for leftover overdub worlds", error);
            }
            return removed;
        }).thenAccept(removed -> {
            if (removed > 0) minecraft.schedule(() -> net.minecraft.client.gui.components.toasts.SystemToast.add(minecraft.gui.toastManager(),
                com.moulberry.flashback.FlashbackSystemToasts.RECORDING_TOAST, Component.translatable("flashback.overdub.leftover_worlds.title"),
                Component.translatable("flashback.overdub.leftover_worlds.removed", removed)));
        });
    }

    private static void tick(Minecraft minecraft) {
        removeLeftoverWorlds(minecraft);
        if (openOnNextTick != null) {
            openPendingReplay();
            return;
        }
        while (Flashback.retakeOverdubKeyBind.consumeClick()) {
            if (stage == Stage.RECORDING) retake();
        }
        while (Flashback.rewindOverdubKeyBind.consumeClick()) {
            if (stage == Stage.RECORDING) rewind(rewindSeconds());
        }
        if (stage == Stage.IDLE && pendingRetake != null) {
            tryStartRetake(minecraft);
            return;
        }
        Context active = context;
        if (active == null) {
            if (stage == Stage.IDLE && Flashback.isInReplay() && minecraft.level != null) {
                EditorState editor = EditorStateManager.getCurrent();
                if (editor != null) OverdubClips.ensureClips(editor);
            }
            return;
        }
        try {
            if (stage == Stage.PREPARING) {
                ReplayServer replay = Flashback.getReplayServer();
                if (replay == null || !replay.getMetadata().replayIdentifier.equals(active.replayId)) throw new IllegalStateException("The replay was closed before the world was captured");
                if (active.ghostPhase == 1) {
                    // The replay runs through the range of the take so the others can be shown while recording
                    if (!OverdubGhosts.isCapturing()) {
                        lap("sampling the others");
                        active.ghostPhase = 2;
                        active.preparationServerTick = replay.getTickCount();
                    }
                    deadline = Math.max(deadline, System.currentTimeMillis() + 30_000);
                } else if (replay.isReadyForOverdub() && replay.getTickCount() > active.preparationServerTick + 1
                        && active.ghostPhase == 0 && Flashback.getConfig().internal.overdubShowGhosts) {
                    active.tick = replay.getReplayTick();
                    lap("settling the replay");
                    active.ghostPhase = 1;
                    // Without a length the take can go on until the replay ends
                    int wanted = active.maxTicks > 0 ? active.maxTicks : OverdubTake.MAX_DURATION_TICKS;
                    replay.submit(replay::findRecordedTerrain);
                    OverdubGhosts.startCapture(replay, active.tick, Math.max(1, Math.min(wanted, replay.getTotalReplayTicks() - active.tick)),
                        active.dimension, active.replacedPlayer);
                } else if (replay.isReadyForOverdub() && replay.getTickCount() > active.preparationServerTick + 1
                        && (active.ghostPhase != 2 || replay.getReplayTick() == active.tick)) {
                    active.tick = replay.getReplayTick();
                    lap("back at the start tick");
                    EditorStateManager.saveNow();
                    stage = Stage.LOADING;
                    deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(5);
                    Vec3 startPlace = active.setup == null ? null : active.setup.start();
                    var snapshot = com.moulberry.flashback.worldexport.ReplayWorldSnapshot.capture(minecraft, active.replacedPlayer,
                        startPlace, active.setup == null ? 0 : active.setup.yaw(), 0, true);
                    active.startState = snapshot.startState();
                    lap("world snapshot");
                    active.worldFolder = ReplayWorldExporter.exportAndOpen("Overdub - " + active.name + " - " + UUID.randomUUID().toString().substring(0, 8),
                        active.gameType, snapshot, player -> {
                            if (context == active && stage == Stage.LOADING) {
                                player.level().getServer().tickRateManager().setFrozen(true);
                                try {
                                    applyLoadout(player, active.setup);
                                    OverdubRecorder.start(player, active.replayId, active.tick, active.name, active.replacedPlayer, active.profile);
                                    active.player = player;
                                } catch (Exception e) {
                                    player.level().getServer().tickRateManager().setFrozen(false);
                                    minecraft.schedule(() -> fail(e));
                                }
                            }
                        }, true);
                }
            } else if (stage == Stage.LOADING && active.settleTicks > 0) {
                active.settleTicks--;
            } else if (stage == Stage.LOADING && active.player != null && minecraft.player != null
                    && minecraft.level != null && minecraft.getSingleplayerServer() == active.player.level().getServer()
                    && !Flashback.isInReplay()) {
                if (Flashback.RECORDER == null) Flashback.startRecordingReplay();
                if (Flashback.RECORDER == null) throw new IllegalStateException("The replay recorder could not be started");
                stage = Stage.RECORDING;
                lap(active.restartPosition != null ? "restoring the first frame" : "opening the playable world");
                int countdownSeconds = Math.max(0, Math.min(10, Flashback.getConfig().internal.overdubCountdownSeconds));
                if (countdownSeconds > 0) {
                    countdownPosition = active.restartPosition != null ? active.restartPosition : minecraft.player.position();
                    countdownEndsAt = System.currentTimeMillis() + countdownSeconds * 1000L;
                    minecraft.gui.setScreen(new OverdubCountdownScreen());
                } else {
                    minecraft.gui.setScreen(null);
                    resume(active);
                }
            } else if (stage == Stage.RECORDING && countdownEndsAt != 0) {
                // Players still move in a frozen world, so hold the actor where frame zero was captured
                if (minecraft.player != null && countdownPosition != null) {
                    minecraft.player.setPos(countdownPosition);
                    minecraft.player.setDeltaMovement(Vec3.ZERO);
                }
                if (System.currentTimeMillis() >= countdownEndsAt) {
                    countdownEndsAt = 0;
                    countdownPosition = null;
                    if (minecraft.gui.screen() instanceof OverdubCountdownScreen) minecraft.gui.setScreen(null);
                    resume(active);
                }
            } else if (stage == Stage.RETURNING) {
                ReplayServer replay = Flashback.getReplayServer();
                if (replay != null && replay.getMetadata().replayIdentifier.equals(active.replayId) && minecraft.player != null) {
                    replay.replayPaused = true;
                    replay.goToReplayTick(active.tick);
                    context = null;
                    stage = Stage.IDLE;
                    lap("returning to the replay");
                    throwingAway = null;
                    deleteTemporaryWorld(active.worldFolder);
                }
            } else if (stage == Stage.RECORDING && (OverdubRecorder.isAtLimit()
                    || active.maxTicks > 0 && OverdubRecorder.tickCount() >= active.maxTicks)) {
                if (OverdubRecorder.isOverSizeBudget()) {
                    // A longer take could not be saved; say why it stopped
                    lastNotice = net.minecraft.client.resources.language.I18n.get("flashback.overdub.size_limit", recordedTicks() / 20);
                    Flashback.LOGGER.warn("Overdub take reached the size limit after {} ticks", recordedTicks());
                }
                finish();
            }
            // A menu pausing the game stops the replay's ticks: the take goes on once it is closed
            if (stage == Stage.PREPARING && minecraft.isPaused()) deadline = Math.max(deadline, System.currentTimeMillis() + 30_000);
            if ((stage == Stage.PREPARING || stage == Stage.LOADING || stage == Stage.RETURNING) && System.currentTimeMillis() > deadline) {
                throw new IllegalStateException("Timed out waiting for the world to load");
            }
        } catch (Exception e) {
            fail(e);
        }
    }

    /** Lets the world of the take run, at the recording speed chosen in the editor. */
    private static void resume(Context active) {
        var server = active.player.level().getServer();
        float rate = 20f * Math.clamp(Flashback.getConfig().internal.overdubSpeedPercent, 10, 100) / 100f;
        server.execute(() -> {
            server.tickRateManager().setTickRate(rate);
            server.tickRateManager().setFrozen(false);
        });
    }

    private static void tryStartRetake(Minecraft minecraft) {
        Retake retake = pendingRetake;
        long now = System.currentTimeMillis();
        if (retake.deadline() == 0) {
            retake = new Retake(retake.tick(), retake.name(), retake.gameType(), retake.replacedPlayer(), now + 15_000,
                retake.slot(), retake.maxTicks(), retake.setup());
            pendingRetake = retake;
        }
        ReplayServer replay = Flashback.getReplayServer();
        if (replay != null && minecraft.player != null && minecraft.level != null && replay.jumpToTick < 0) {
            if (replay.getReplayTick() != retake.tick()) {
                replay.replayPaused = true;
                replay.goToReplayTick(retake.tick());
            } else {
                try {
                    start(retake.name(), retake.gameType(), retake.replacedPlayer(), retake.slot(), retake.maxTicks(), retake.setup());
                    pendingRetake = null;
                    return;
                } catch (Exception e) {
                    // The replaced player may not be loaded yet right after returning; try again next tick
                    lastError = e.getMessage() == null ? e.toString() : e.getMessage();
                }
            }
        }
        if (now > retake.deadline()) {
            pendingRetake = null;
            Flashback.LOGGER.warn("Could not start the next overdub take: {}", lastError);
        }
    }

    public static void finish() {
        Context active = context;
        if (stage == Stage.SAVE_FAILED && active != null && active.take != null) {
            // Trying again: the old error no longer applies
            lastError = "";
            stage = Stage.SAVING;
            saveFinishedCapture(active, active.take);
            return;
        }
        if (stage != Stage.RECORDING || active == null || active.player == null) return;
        if (OverdubRecorder.tickCount() == 0) return;
        stage = Stage.SAVING;
        lapStartedAt = System.nanoTime();
        // Both finish paths run on the same server thread as capture and the block hooks.
        try {
            // Another attempt follows: the world waits for it instead of being closed
            java.util.function.Supplier<OverdubTake> end = pendingRetake != null ? OverdubRecorder::finishHoldingWorld : OverdubRecorder::finish;
            active.player.level().getServer().submit(end).whenComplete((take, error) ->
                Minecraft.getInstance().schedule(() -> {
                    if (context != active) return;
                    if (error != null) fail(error);
                    else saveFinishedCapture(active, take);
                }));
        } catch (Exception error) {
            fail(error);
        }
    }

    private static void saveFinishedCapture(Context active, OverdubTake take) {
        if (context != active) return;
        // Retain the authoritative take before touching the optional vanilla backup.
        active.take = take;
        try {
            finishBackup(active);
            persist(active);
        } catch (Exception error) {
            fail(error);
        }
    }

    private static void finishBackup(Context active) throws Exception {
        if (active.pendingBackup == null && Flashback.RECORDER != null) {
            active.pendingBackup = Flashback.RECORDER;
            Flashback.RECORDER = null;
        }
        Recorder recorder = active.pendingBackup;
        if (recorder == null) return;
        Exception failure = null;
        try {
            recorder.endTickWithContext(true);
        } catch (Exception error) {
            failure = error;
        }
        // Even if the final client tick fails, close the writer and keep its existing files.
        try {
            active.recordingFolder = recorder.finish();
            active.pendingBackup = null;
        } catch (Exception error) {
            if (failure == null) failure = error;
            else if (failure != error) failure.addSuppressed(error);
        }
        if (failure != null) throw failure;
    }

    private static void persist(Context active) {
        OverdubTake recorded = active.take;
        CompletableFuture.supplyAsync(() -> {
            try {
                OverdubStore.save(recorded);
                if (active.recordingFolder != null && Files.exists(active.recordingFolder)) {
                    Path archive = OverdubStore.directory(active.replayId).resolve(recorded.id() + ".zip");
                    ReplayExporter.export(active.recordingFolder, archive, active.name);
                    if (!Files.isRegularFile(archive)) throw new IllegalStateException("Could not save the backup replay");
                }
                return recorded;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }).whenComplete((savedTake, error) -> Minecraft.getInstance().schedule(() -> {
            if (context != active) return;
            if (error != null) {
                fail(error);
                return;
            }
            active.take = savedTake;
            try {
                EditorState editor = EditorStateManager.get(active.replayId);
                long stamp = editor.acquireWrite();
                try {
                    for (OverdubTake.Reference previous : editor.overdubTakes) {
                        if (active.previousEnabled.containsKey(previous.id)) {
                            OverdubClips.setEnabled(editor, stamp, previous, false);
                        }
                    }
                    OverdubTake.Reference saved = editor.overdubTakes.stream().filter(ref -> ref.id.equals(active.take.id())).findFirst().orElse(null);
                    if (saved == null) {
                        saved = new OverdubTake.Reference(active.take);
                        editor.overdubTakes.add(saved);
                    } else saved.enabled = true;
                    // The take becomes a clip on the timeline: in the clip it was recorded for, or on a new track
                    OverdubClips.placeRecording(editor, stamp, saved, active.slot);
                    editor.skinOverride.put(active.take.actorUuid(), active.profile);
                    if (active.fileSkin != null) editor.skinOverrideFromFile.put(active.take.actorUuid(), active.fileSkin);
                    if (active.displayName != null) editor.nameOverride.put(active.take.actorUuid(), active.displayName);
                    editor.markDirty();
                } finally {
                    editor.release(stamp);
                }
                EditorStateManager.saveNow();
                // What "Jeszcze raz" records again: this take from the same tick
                lastTake = new Retake(active.tick, active.name, active.gameType, active.replacedPlayer, 0, active.slot, active.maxTicks, active.setup);
                lastTakeReplay = active.replayId;
                lastTakeSavedAt = System.currentTimeMillis();
                againDismissed = false;
                if (!restartInPlace(active)) returnToReplay(active);
            } catch (Exception e) {
                fail(e);
            }
        }));
    }

    /**
     * After a failed save: throws the unsaved take away and goes back to the replay, so a take that can't be saved
     * doesn't keep the game stuck. The backup recording stays on disk.
     */
    public static void discardFailed() {
        Context active = context;
        if (active == null || stage != Stage.SAVE_FAILED) return;
        Flashback.LOGGER.warn("Discarding the unsaved overdub take {}; backup recording kept in {}",
            active.take == null ? "?" : active.take.id(), active.recordingFolder);
        if (active.take != null) OverdubStore.discard(active.take);
        active.take = null;
        active.recordingFolder = null;
        lastError = "";
        stage = Stage.SAVING;
        finishCancellation(active, null);
    }

    public static void cancel() {
        Context active = context;
        if (active == null || stage == Stage.SAVING) return;
        pendingRetake = null;
        countdownEndsAt = 0;
        if (stage == Stage.SAVE_FAILED && active.take != null) return; // Keep the only unsaved copy available for retry.
        stage = Stage.SAVING;
        var server = Minecraft.getInstance().getSingleplayerServer();
        try {
            CompletableFuture<Void> cancelled = server != null && !(server instanceof ReplayServer)
                ? server.submit(OverdubRecorder::cancel) : CompletableFuture.completedFuture(null);
            cancelled.whenComplete((unused, error) -> Minecraft.getInstance().schedule(() -> finishCancellation(active, error)));
        } catch (Exception error) {
            finishCancellation(active, error);
        }
    }

    private static void finishCancellation(Context active, @Nullable Throwable cancellationError) {
        if (context != active) return;
        if (cancellationError != null) {
            Flashback.LOGGER.warn("Unable to stop the cancelled overdub capture cleanly", cancellationError);
            try {
                OverdubRecorder.cancel();
            } catch (Exception cleanupError) {
                Flashback.LOGGER.warn("Unable to clear cancelled overdub capture", cleanupError);
            }
        }
        // Delete only a successfully finalized, explicitly cancelled backup. Failed files stay recoverable.
        try {
            finishBackup(active);
            Path cancelledFolder = active.recordingFolder;
            if (cancelledFolder != null) {
                CompletableFuture.runAsync(() -> {
                    try {
                        org.apache.commons.io.FileUtils.deleteDirectory(cancelledFolder.toFile());
                    } catch (Exception cleanupError) {
                        Flashback.LOGGER.warn("Unable to remove cancelled overdub recording", cleanupError);
                    }
                });
            }
        } catch (Exception cleanupError) {
            Flashback.LOGGER.warn("Unable to finalize cancelled overdub backup; keeping its files for recovery", cleanupError);
        }
        try {
            restorePreviousTakes(active);
        } catch (Exception restorationError) {
            Flashback.LOGGER.error("Unable to save restored takes after cancellation", restorationError);
        }
        try {
            returnToReplay(active);
        } catch (Exception returnError) {
            fail(returnError);
        }
    }

    /**
     * The playable copy of the world only exists for recording a take. Once the take is saved (or cancelled)
     * and the replay is open again, it would only clutter the singleplayer world list.
     */
    public static void deleteTemporaryWorld(@Nullable Path worldFolder) {
        if (worldFolder == null) return;
        Path saves = Minecraft.getInstance().getLevelSource().getBaseDir().toAbsolutePath().normalize();
        Path folder = worldFolder.toAbsolutePath().normalize();
        if (!folder.startsWith(saves) || folder.equals(saves) || !folder.getFileName().toString().startsWith("Overdub - ")) return;
        CompletableFuture.runAsync(() -> {
            for (int attempt = 0; attempt < 10 && Files.exists(folder); attempt++) {
                try {
                    org.apache.commons.io.FileUtils.deleteDirectory(folder.toFile());
                } catch (Exception error) {
                    // The integrated server may still be closing its files
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException interrupted) {
                        return;
                    }
                }
            }
            if (Files.exists(folder)) {
                Flashback.LOGGER.warn("Unable to delete the temporary overdub world {}", folder);
            }
        });
    }

    /**
     * The next attempt without leaving the playable world: it goes back to its first frame and recording starts again,
     * which skips closing the world, reopening the replay and building a new world. False when there is no next
     * attempt to start here; the caller then returns to the replay, which starts it the long way if it is still pending.
     */
    private static boolean restartInPlace(Context finished) {
        Retake retake = pendingRetake;
        ServerPlayer player = finished.player;
        if (retake == null || finished.startState == null || player == null || !OverdubRecorder.isHoldingWorld()) return false;
        var server = player.level().getServer();
        Minecraft minecraft = Minecraft.getInstance();
        if (!server.isRunning() || minecraft.getSingleplayerServer() != server || minecraft.player == null) return false;

        Context next = new Context();
        next.replayId = finished.replayId;
        next.replayPath = finished.replayPath;
        next.tick = finished.tick;
        next.name = retake.name();
        next.replacedPlayer = finished.replacedPlayer;
        next.profile = finished.profile;
        next.fileSkin = finished.fileSkin;
        next.displayName = finished.displayName;
        next.gameType = finished.gameType;
        next.worldFolder = finished.worldFolder;
        next.slot = finished.slot;
        next.maxTicks = finished.maxTicks;
        next.dimension = finished.dimension;
        next.setup = finished.setup;
        next.ghostPhase = finished.ghostPhase;
        next.startState = finished.startState;
        EditorState editor = EditorStateManager.get(next.replayId);
        switchOffPreviousAttempts(editor, next, next.slot);
        EditorStateManager.saveNow();

        server.submit(() -> OverdubRecorder.restartHeld(server, next.startState, next.name, next.gameType))
            .whenComplete((restarted, error) -> minecraft.schedule(() -> {
                if (context != finished) return;
                if (error != null) Flashback.LOGGER.warn("Unable to start the next take in the same world", error);
                if (error != null || restarted == null) {
                    // The long way still works: the replay reopens and builds a fresh world
                    OverdubRecorder.cancel();
                    try {
                        restorePreviousTakes(next);
                        returnToReplay(finished);
                    } catch (Exception e) {
                        fail(e);
                    }
                    return;
                }
                next.player = restarted.player();
                next.restartPosition = restarted.position();
                next.settleTicks = 3;
                pendingRetake = null;
                context = next;
                stage = Stage.LOADING;
                deadline = System.currentTimeMillis() + 30_000;
            }));
        lap("saving the take");
        return true;
    }

    /**
     * The replay to go back to on the next client tick. Saving ends in a task of the client thread, and leaving a world
     * from inside such a task can wait forever for a server resource pack that is being unloaded by another task.
     */
    private static @Nullable Context openOnNextTick = null;

    // The world of a take that is over: saved or cancelled, nothing in it is needed any more
    private static volatile net.minecraft.server.@Nullable MinecraftServer throwingAway;

    public static boolean isThrowingAway(net.minecraft.server.MinecraftServer server) {
        return server != null && server == throwingAway;
    }

    private static void openPendingReplay() {
        Context active = openOnNextTick;
        if (active == null) return;
        openOnNextTick = null;
        if (context != active || stage != Stage.RETURNING) return;
        try {
            throwingAway = Minecraft.getInstance().getSingleplayerServer();
            Flashback.openReplayWorld(active.replayPath);
        } catch (Exception e) {
            fail(e);
        }
    }

    private static void returnToReplay(Context active) {
        // A take held for an attempt that won't start here
        if (OverdubRecorder.isHoldingWorld()) OverdubRecorder.cancel();
        OverdubGhosts.clear();
        OverdubClips.suppressedSlot = null;
        lap("saving the take");
        stage = Stage.RETURNING;
        deadline = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(5);
        openOnNextTick = active;
    }

    private static void restorePreviousTakes(Context active) {
        if (active.previousEnabled.isEmpty()) return;
        EditorState editor = EditorStateManager.get(active.replayId);
        long stamp = editor.acquireWrite();
        try {
            for (OverdubTake.Reference take : editor.overdubTakes) {
                Boolean enabled = active.previousEnabled.get(take.id);
                if (enabled != null) OverdubClips.setEnabled(editor, stamp, take, enabled);
            }
            editor.markDirty();
        } finally {
            editor.release(stamp);
        }
        EditorStateManager.saveNow();
    }

    private static void fail(Throwable error) {
        Flashback.LOGGER.error("Overdub session failed", error);
        throwingAway = null; // Its world may stay now
        Throwable cause = error;
        while (cause.getCause() != null) cause = cause.getCause();
        lastError = cause.getMessage() == null ? cause.toString() : cause.getMessage();
        pendingRetake = null;
        countdownEndsAt = 0;
        Context failed = context;
        boolean retry = failed != null && failed.take != null;
        if (!retry) {
            OverdubGhosts.clear();
            OverdubClips.suppressedSlot = null;
        }
        stage = retry ? Stage.SAVE_FAILED : Stage.IDLE;
        if (!retry) {
            try {
                if (failed != null && failed.player != null) {
                    var failedServer = failed.player.level().getServer();
                    try {
                        failedServer.execute(() -> failedServer.tickRateManager().setFrozen(false));
                    } catch (Exception cleanupError) {
                        Flashback.LOGGER.warn("Unable to resume the failed overdub server", cleanupError);
                    }
                }
                try {
                    OverdubRecorder.cancel();
                } catch (Exception cleanupError) {
                    Flashback.LOGGER.warn("Unable to stop failed overdub capture", cleanupError);
                }
                try {
                    // Keep the detached writer and its folder reachable until finalization completes.
                    if (failed != null) finishBackup(failed);
                    else {
                        Recorder recorder = Flashback.RECORDER;
                        Flashback.RECORDER = null;
                        if (recorder != null) {
                            try {
                                recorder.endTickWithContext(true);
                            } finally {
                                recorder.finish();
                            }
                        }
                    }
                } catch (Exception cleanupError) {
                    Flashback.LOGGER.error("Could not finalize failed overdub backup; keeping its files for recovery", cleanupError);
                }
                try {
                    ReplayWorldExporter.cancelPendingExport();
                } catch (Exception cleanupError) {
                    Flashback.LOGGER.warn("Unable to clear failed overdub world preparation", cleanupError);
                }
                if (failed != null) {
                    try {
                        restorePreviousTakes(failed);
                    } catch (Exception restorationError) {
                        Flashback.LOGGER.error("Unable to save restored takes after an overdub failure", restorationError);
                    }
                }
            } finally {
                // Cleanup must never leave a failed session stuck or discard a take awaiting retry.
                if (context == failed) context = null;
            }
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (retry) {
            minecraft.gui.setScreen(failedSaveScreen());
        } else {
            minecraft.gui.setScreen(new AlertScreen(() -> minecraft.gui.setScreen(null),
                Component.translatable("flashback.overdub.error"), Component.literal(lastError)));
        }
    }

    /**
     * After a failed save: try again or throw the take away. Only retrying (the old single "Back" button) kept
     * a save that fails every time coming back to this screen forever.
     */
    public static net.minecraft.client.gui.screens.Screen failedSaveScreen() {
        Minecraft minecraft = Minecraft.getInstance();
        return new net.minecraft.client.gui.screens.ConfirmScreen(retryIt -> {
            if (retryIt) {
                minecraft.gui.setScreen(null);
                finish();
            } else {
                minecraft.gui.setScreen(discardScreen(() -> minecraft.gui.setScreen(failedSaveScreen())));
            }
        }, Component.translatable("flashback.overdub.error"),
            Component.literal(lastError).append("\n\n").append(Component.translatable("flashback.overdub.save_failed_choice")),
            Component.translatable("flashback.overdub.retry_save"), Component.translatable("flashback.overdub.discard_ellipsis")) {
            @Override
            public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
                // Esc means "not now" (back to the game, the pause menu has both choices), never "discard"
                if (event.isEscape()) {
                    minecraft.gui.setScreen(null);
                    return true;
                }
                return super.keyPressed(event);
            }
        };
    }

    /** Asks before {@link #discardFailed()}; {@code back} runs when the player keeps the take. */
    public static net.minecraft.client.gui.screens.Screen discardScreen(Runnable back) {
        Minecraft minecraft = Minecraft.getInstance();
        return new net.minecraft.client.gui.screens.ConfirmScreen(discard -> {
            if (discard) {
                minecraft.gui.setScreen(null);
                discardFailed();
            } else {
                back.run();
            }
        }, Component.translatable("flashback.overdub.discard_confirm"), Component.translatable("flashback.overdub.discard_confirm_description"));
    }
}
