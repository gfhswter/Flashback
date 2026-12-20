package com.moulberry.flashback.scene;

import com.mojang.authlib.GameProfile;
import com.moulberry.flashback.FilePlayerSkin;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.FlashbackSystemToasts;
import com.moulberry.flashback.overdub.OverdubCountdownScreen;
import com.moulberry.flashback.overdub.OverdubSession;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.record.Recorder;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.worldexport.ReplayWorldExporter;
import com.moulberry.flashback.worldexport.ReplayWorldSnapshot;
import com.moulberry.flashback.worldexport.TakeTerrain;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.apache.commons.io.FileUtils;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * A scene played live from a moment of a replay: the world of that moment opens to be played in, the actors get ready
 * while it holds still, and everything from "action" on is recorded as a recording of its own.
 * <p>
 * State belongs to the client thread; the world is only touched on its server's thread.
 */
public final class LiveScene {
    public enum Phase {
        IDLE,
        /** The replay settles on the moment. */
        SETTLING,
        /** The world is being made. */
        OPENING,
        /** The world holds still, nothing is recorded: the actors get ready. */
        STAGE,
        /** 3, 2, 1. */
        COUNTDOWN,
        /** Recording. */
        ROLLING,
        /** Recording is stopped for a moment, the world holds still. */
        HELD,
        /** Going back to how everything was before "action". */
        RESETTING,
        SAVING,
        /** The replay opens again. */
        RETURNING
    }

    /**
     * @param name what the recording is called, null for the next free "Scene N"
     * @param cast whether the characters recorded nearby become actors
     * @param place where the player starts, null for the ground under the camera
     */
    public record Options(@Nullable String name, GameType mode, boolean cast, @Nullable Vec3 place, @Nullable Float yaw) {}

    /** A character of the replay who becomes an actor. */
    private record Recorded(UUID id, String name, Cast.Look look, Vec3 position, float yaw, float pitch, Map<EquipmentSlot, CompoundTag> worn) {}

    /** How everything was at "action". */
    private record Mark(ReplayWorldSnapshot.StartState world, CompoundTag player, int selectedSlot, Vec3 position, float yaw, float pitch, Cast.Memory cast) {}

    private static final class Context {
        final UUID id = UUID.randomUUID();
        String name;
        GameType mode;
        Path replayPath;
        UUID replayId;
        int tick;
        Vec3 place;
        boolean placeGiven;
        float yaw;
        int settledAt;
        List<Recorded> recorded = List.of();
        @Nullable UUID self;
        UUID playerId;
        volatile @Nullable MinecraftServer server;
        Path worldFolder;
        int attempt = 1;
        @Nullable Path recordingFolder;
        // Server thread
        ReplayWorldSnapshot.StartState opened;
        @Nullable Mark mark;
        @Nullable Vec3 heldPosition;
        Vec3 heldMotion = Vec3.ZERO;
        float heldYaw, heldPitch;
        // Where the editor opens afterwards
        Path returnPath;
        UUID returnId;
        int returnTick;
        boolean returning;
    }

    private static final int RECORDED_RADIUS = 64;

    private static volatile Phase phase = Phase.IDLE;
    private static @Nullable Context context;
    private static long deadline;
    private static long countdownEndsAt;
    private static @Nullable Vec3 countdownPosition;
    // Server thread writes, the screen reads
    private static volatile int ticks;
    private static volatile String lastError = "";
    private static @Nullable Place last;

    /** Where the last scene is now. */
    public record Place(String name, Path replay, int tick, Path recording) {}

    private LiveScene() {}

    // ---- What is going on; any thread ----

    public static Phase phase() {
        return phase;
    }

    public static boolean isActive() {
        return phase != Phase.IDLE;
    }

    /** Whether the world of the scene is there and the actors can be told what to do. */
    public static boolean isOpen() {
        return switch (phase) {
            case STAGE, COUNTDOWN, ROLLING, HELD -> true;
            default -> false;
        };
    }

    public static int recordedTicks() {
        return ticks;
    }

    public static String lastError() {
        return lastError;
    }

    public static @Nullable Place lastScene() {
        return last;
    }

    public static @Nullable String name() {
        Context scene = context;
        return scene == null ? null : scene.name;
    }

    /** The server of the open scene, null when there is none. */
    public static @Nullable MinecraftServer server() {
        Context scene = context;
        return scene == null || !isOpen() ? null : scene.server;
    }

    /** Server thread: who the person in front of the game plays. */
    public static @Nullable ServerPlayer player() {
        Context scene = context;
        MinecraftServer server = scene == null ? null : scene.server;
        return server == null ? null : server.getPlayerList().getPlayer(scene.playerId);
    }

    /** What new actors are told apart by: the same name in another scene is somebody else. */
    static String castKey() {
        Context scene = context;
        return scene == null ? "" : scene.id.toString();
    }

    // ---- Starting ----

    public static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(LiveScene::tick);
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("flashback", "live_scene"), (graphics, delta) -> drawHud(graphics));
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            Context scene = context;
            if (scene == null || scene.server != server) return;
            Cast.tick();
            if (phase == Phase.ROLLING && server.tickRateManager().runsNormally()) ticks++;
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            Context scene = context;
            if (scene == null || scene.server != server || scene.returning) return;
            // Save and quit, or the game closes: what was recorded is kept
            Minecraft.getInstance().schedule(() -> {
                if (context == scene && !scene.returning) end(scene, ticks > 0);
            });
        });
    }

    /** Client thread, in a replay. */
    public static void start(Options options) {
        Minecraft minecraft = Minecraft.getInstance();
        ReplayServer replay = Flashback.getReplayServer();
        if (OverdubSession.isBusy() || OverdubSession.isRetakePending()) throw new IllegalStateException(text("flashback.scene.error.busy"));
        if (replay == null || minecraft.level == null || minecraft.player == null) throw new IllegalStateException(text("flashback.scene.error.no_replay"));
        if (Flashback.isExporting() || Flashback.RECORDER != null) throw new IllegalStateException(text("flashback.scene.error.busy"));
        if (options.mode() == GameType.SPECTATOR) throw new IllegalArgumentException("Choose a playable game mode");
        if (Flashback.getRecordingIncompatibleMods() != null) throw new IllegalStateException(text("flashback.scene.error.mods"));
        Path path = Flashback.getOpenedReplayPath();
        if (path == null || !Files.isRegularFile(path)) throw new IllegalStateException(text("flashback.scene.error.no_replay"));

        Context scene = new Context();
        scene.replayPath = path;
        scene.replayId = replay.getMetadata().replayIdentifier;
        scene.name = options.name() == null || options.name().isBlank() ? SceneSaver.nextName(path) : options.name().strip();
        if (scene.name.length() > 80) scene.name = scene.name.substring(0, 80).strip();
        scene.mode = options.mode();
        Entity camera = minecraft.getCameraEntity() != null ? minecraft.getCameraEntity() : minecraft.player;
        scene.place = options.place() != null ? options.place() : ground(minecraft, camera);
        scene.placeGiven = options.place() != null;
        scene.yaw = options.yaw() != null ? options.yaw() : camera.getYRot();
        scene.playerId = minecraft.getGameProfile().id();
        scene.recorded = options.cast() ? List.of() : null;
        scene.returnPath = path;
        scene.returnId = scene.replayId;

        replay.replayPaused = true;
        replay.submit(replay::findRecordedTerrain);
        scene.settledAt = replay.getTickCount();
        lastError = "";
        ticks = 0;
        context = scene;
        phase = Phase.SETTLING;
        deadline = System.currentTimeMillis() + 30_000;
    }

    private static String text(String key, Object... arguments) {
        return Component.translatable(key, arguments).getString();
    }

    /** The floor under the camera; the camera itself when there is nothing below. */
    private static Vec3 ground(Minecraft minecraft, Entity camera) {
        Vec3 eye = camera.getEyePosition();
        HitResult hit = minecraft.level.clip(new ClipContext(eye, eye.add(0, -80, 0), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, camera));
        return hit.getType() == HitResult.Type.MISS ? camera.position() : hit.getLocation();
    }

    private static List<Recorded> recordedNearby(Minecraft minecraft, Vec3 place, @Nullable UUID self) {
        EditorState editor = EditorStateManager.getCurrent();
        List<Recorded> found = new ArrayList<>();
        for (Player player : minecraft.level.players()) {
            if (player == minecraft.player || player.getUUID().equals(self) || player.isSpectator() || !player.isAlive()
                || player.position().distanceTo(place) > RECORDED_RADIUS || found.size() >= Cast.MOST) continue;
            UUID id = player.getUUID();
            GameProfile look = editor == null ? player.getGameProfile() : editor.skinOverride.getOrDefault(id, player.getGameProfile());
            FilePlayerSkin file = editor == null ? null : editor.skinOverrideFromFile.get(id);
            Map<EquipmentSlot, CompoundTag> worn = new EnumMap<>(EquipmentSlot.class);
            for (EquipmentSlot slot : EquipmentSlot.values()) {
                ItemStack stack = player.getItemBySlot(slot);
                if (stack.isEmpty()) continue;
                TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, player.registryAccess());
                output.store("item", ItemStack.OPTIONAL_CODEC, stack);
                worn.put(slot, output.buildResult());
            }
            found.add(new Recorded(id, player.getGameProfile().name(), new Cast.Look(look, file == null ? null : file.getPath()),
                player.position(), player.getYRot(), player.getXRot(), worn));
        }
        return found;
    }

    /** The character of the person recording, as the replay knows them. */
    private static @Nullable UUID self(Minecraft minecraft) {
        GameProfile profile = minecraft.getGameProfile();
        UUID byName = null;
        for (Player player : minecraft.level.players()) {
            if (player == minecraft.player) continue;
            if (player.getUUID().equals(profile.id())) return player.getUUID();
            if (player.getGameProfile().name().equalsIgnoreCase(profile.name())) byName = player.getUUID();
        }
        return byName;
    }

    private static void open(Minecraft minecraft, Context scene) {
        scene.self = self(minecraft);
        if (scene.recorded != null) scene.recorded = recordedNearby(minecraft, scene.place, scene.self);
        EditorStateManager.saveNow();
        ReplayWorldSnapshot snapshot = ReplayWorldSnapshot.capture(minecraft, null, scene.place, scene.yaw, 0, true);
        if (scene.self != null) snapshot = snapshot.withPlayer(ReplayWorldSnapshot.playerState(minecraft, scene.self));
        scene.opened = snapshot.startState();
        phase = Phase.OPENING;
        deadline = System.currentTimeMillis() + 300_000;
        scene.worldFolder = ReplayWorldExporter.exportAndOpen("Overdub - " + scene.name.replaceAll("[^\\p{L}\\p{N} _-]", "_") + " - " + scene.id.toString().substring(0, 8),
            GameType.CREATIVE, snapshot, player -> {
                if (context != scene || phase != Phase.OPENING) return;
                MinecraftServer server = player.level().getServer();
                server.tickRateManager().setFrozen(true);
                try {
                    prepare(scene, server, player);
                    scene.server = server;
                } catch (Exception e) {
                    minecraft.schedule(() -> fail(e));
                }
            }, true);
    }

    /** Server thread, once the player is in the world. */
    private static void prepare(Context scene, MinecraftServer server, ServerPlayer player) {
        var rules = server.getGameRules();
        // They would be read out in the chat, in the middle of the film
        rules.set(GameRules.SHOW_DEATH_MESSAGES, false, server);
        rules.set(GameRules.SHOW_ADVANCEMENT_MESSAGES, false, server);
        scene.playerId = player.getUUID();
        SceneBlocks.open(server);
        Cast.clear();
        player.getAbilities().flying = false;
        player.onUpdateAbilities();
        for (Recorded recorded : scene.recorded == null ? List.<Recorded>of() : scene.recorded) {
            try {
                Cast.Member member = Cast.add(player.level(), recorded.id(), recorded.name(), recorded.look(), recorded.position(), recorded.yaw());
                recorded.worn().forEach((slot, tag) -> Cast.equip(member.actor(), slot,
                    TagValueInput.create(ProblemReporter.DISCARDING, player.registryAccess(), tag).read("item", ItemStack.OPTIONAL_CODEC).orElse(ItemStack.EMPTY)));
                Cast.showEquipment(member.actor());
            } catch (RuntimeException e) {
                Flashback.LOGGER.warn("Unable to put {} on the stage", recorded.name(), e);
            }
        }
        if (!scene.placeGiven) stepAside(player);
    }

    /** The camera is often right in the head of a recorded player: then whoever plays begins behind it. */
    private static void stepAside(ServerPlayer player) {
        Vec3 here = player.position();
        if (Cast.actors().stream().noneMatch(actor -> actor.position().distanceToSqr(here) < 0.8)) return;
        WalkGrid grid = new WalkGrid(player.level());
        Vec3 from = grid.ground(here.x, here.y, here.z, 3, 1);
        if (from == null) return;
        for (double away : new double[]{3, 2, 1.3}) {
            for (int turn : new int[]{180, 140, -140, 90, -90, 0}) {
                Vec3 wanted = from.add(Vec3.directionFromRotation(0, player.getYRot() + turn).scale(away));
                Vec3 to = grid.ground(wanted.x, wanted.y, wanted.z, 1, 1);
                if (to == null || !grid.straight(from, new Vec3(to.x, from.y, to.z)) && to.y == from.y) continue;
                if (Cast.actors().stream().anyMatch(actor -> actor.position().distanceToSqr(to) < 1)) continue;
                float yaw = (float) Math.toDegrees(Math.atan2(-(here.x - to.x), here.z - to.z));
                player.teleportTo(player.level(), to.x, to.y, to.z, Set.of(), yaw, 0, true);
                return;
            }
        }
    }

    // ---- Every client tick ----

    private static void tick(Minecraft minecraft) {
        Context scene = context;
        if (scene == null) return;
        // The keys of a take do the same here
        while (Flashback.rewindOverdubKeyBind.consumeClick()) toggle();
        while (Flashback.retakeOverdubKeyBind.consumeClick()) retake();
        try {
            switch (phase) {
                case SETTLING -> {
                    ReplayServer replay = Flashback.getReplayServer();
                    if (replay == null || !replay.getMetadata().replayIdentifier.equals(scene.replayId)) throw new IllegalStateException(text("flashback.scene.error.no_replay"));
                    if (minecraft.isPaused()) deadline = Math.max(deadline, System.currentTimeMillis() + 30_000);
                    if (replay.isReadyForOverdub() && replay.getTickCount() > scene.settledAt + 1) {
                        scene.tick = scene.returnTick = replay.getReplayTick();
                        open(minecraft, scene);
                    }
                }
                case OPENING -> {
                    if (scene.server != null && minecraft.player != null && minecraft.level != null && !Flashback.isInReplay()
                        && minecraft.getSingleplayerServer() == scene.server) {
                        phase = Phase.STAGE;
                        minecraft.gui.setScreen(null);
                    }
                }
                case COUNTDOWN -> {
                    // Players still move while the world holds still
                    if (minecraft.player != null && countdownPosition != null) {
                        minecraft.player.setPos(countdownPosition);
                        minecraft.player.setDeltaMovement(Vec3.ZERO);
                    }
                    if (System.currentTimeMillis() >= countdownEndsAt) roll(minecraft, scene);
                }
                case RETURNING -> {
                    if (!scene.returning) {
                        // Not from inside a task: leaving a world there can wait forever for one that comes after it
                        scene.returning = true;
                        Flashback.openReplayWorld(scene.returnPath);
                    } else {
                        ReplayServer replay = Flashback.getReplayServer();
                        if (replay != null && replay.getMetadata().replayIdentifier.equals(scene.returnId) && minecraft.player != null) {
                            replay.replayPaused = true;
                            replay.goToReplayTick(scene.returnTick);
                            close(scene);
                            if (!lastError.isEmpty()) alert(minecraft);
                        }
                    }
                }
                default -> {}
            }
            if ((phase == Phase.SETTLING || phase == Phase.OPENING || phase == Phase.RETURNING) && System.currentTimeMillis() > deadline) {
                throw new IllegalStateException(text("flashback.scene.error.timeout"));
            }
        } catch (Exception e) {
            fail(e);
        }
    }

    // ---- Directing; client thread ----

    private static <T> CompletableFuture<T> onServer(Context scene, Function<MinecraftServer, T> task) {
        MinecraftServer server = scene.server;
        if (server == null || !server.isRunning()) return CompletableFuture.failedFuture(new IllegalStateException("The world of the scene is closed"));
        return server.submit(() -> task.apply(server));
    }

    /** "Action" when nothing is recorded, "stop" while it is. */
    public static void toggle() {
        if (phase == Phase.ROLLING) hold();
        else action();
    }

    /** Starts recording, or goes on with it after {@link #hold()}. */
    public static void action() {
        Context scene = context;
        if (scene == null || phase != Phase.STAGE && phase != Phase.HELD) return;
        boolean first = phase == Phase.STAGE;
        phase = Phase.COUNTDOWN;
        countdownEndsAt = Long.MAX_VALUE;
        countdownPosition = null;
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.gui.setScreen(null);
        onServer(scene, server -> first ? begin(scene, server) : resume(scene, server)).whenComplete((position, error) -> minecraft.schedule(() -> {
            if (context != scene || phase != Phase.COUNTDOWN) return;
            if (error != null) {
                fail(error);
                return;
            }
            int seconds = Math.clamp(Flashback.getConfig().internal.overdubCountdownSeconds, 0, 10);
            countdownPosition = position;
            countdownEndsAt = System.currentTimeMillis() + seconds * 1000L;
            if (seconds > 0) minecraft.gui.setScreen(new OverdubCountdownScreen(Component.translatable("flashback.scene.countdown", scene.name),
                Component.translatable("flashback.scene.countdown_hint", Flashback.rewindOverdubKeyBind.getTranslatedKeyMessage()),
                () -> Math.max(0, countdownEndsAt - System.currentTimeMillis())));
        }));
    }

    private static void roll(Minecraft minecraft, Context scene) {
        if (minecraft.gui.screen() instanceof OverdubCountdownScreen) minecraft.gui.setScreen(null);
        countdownPosition = null;
        if (Flashback.RECORDER == null) Flashback.RECORDER = new Recorder(minecraft.player.registryAccess());
        else Flashback.RECORDER.setPaused(false);
        phase = Phase.ROLLING;
        Vec3 motion = scene.heldMotion;
        onServer(scene, server -> {
            server.tickRateManager().setFrozen(false);
            ServerPlayer player = server.getPlayerList().getPlayer(scene.playerId);
            if (player != null && motion.lengthSqr() > 0) player.connection.send(new ClientboundSetEntityMotionPacket(player.getId(), motion));
            return null;
        });
    }

    /** Stops recording for a moment: everything stands still and the actors can be told what comes next. */
    public static void hold() {
        Context scene = context;
        if (scene == null || phase != Phase.ROLLING) return;
        phase = Phase.HELD;
        if (Flashback.RECORDER != null) Flashback.RECORDER.setPaused(true);
        Player local = Minecraft.getInstance().player;
        Vec3 motion = local == null ? Vec3.ZERO : local.getDeltaMovement();
        onServer(scene, server -> {
            server.tickRateManager().setFrozen(true);
            ServerPlayer player = server.getPlayerList().getPlayer(scene.playerId);
            if (player != null && player.isAlive()) {
                scene.heldPosition = player.position();
                scene.heldYaw = player.getYRot();
                scene.heldPitch = player.getXRot();
                scene.heldMotion = motion;
                free(player);
            } else {
                scene.heldPosition = null;
            }
            return null;
        });
    }

    /** Throws the attempt off the stage, though not away, and puts everything back to how it was at "action". */
    public static void retake() {
        Context scene = context;
        if (scene == null || phase != Phase.ROLLING && phase != Phase.HELD) return;
        phase = Phase.RESETTING;
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.gui.setScreen(null);
        int recorded = ticks;
        if (Flashback.RECORDER != null) Flashback.RECORDER.setPaused(true);
        onServer(scene, server -> {
            server.tickRateManager().setFrozen(true);
            return null;
        }).whenComplete((unused, frozenError) -> minecraft.schedule(() -> {
            if (context != scene || phase != Phase.RESETTING) return;
            try {
                stopRecorder(scene);
            } catch (Exception e) {
                fail(e);
                return;
            }
            keepAttempt(scene, recorded);
            ticks = 0;
            onServer(scene, server -> {
                reset(scene, server);
                return null;
            }).whenComplete((done, error) -> minecraft.schedule(() -> {
                if (context != scene || phase != Phase.RESETTING) return;
                if (error != null) fail(error);
                else phase = Phase.STAGE;
            }));
        }));
    }

    /** An attempt that didn't make it stays in the list of recordings; one of a second or two isn't worth it. */
    private static void keepAttempt(Context scene, int recorded) {
        Path folder = scene.recordingFolder;
        scene.recordingFolder = null;
        if (folder == null) return;
        String name = text("flashback.scene.attempt", scene.name, scene.attempt);
        boolean keep = recorded >= 60;
        if (keep) scene.attempt++;
        CompletableFuture.runAsync(() -> {
            try {
                if (keep) SceneSaver.pack(folder, name);
                FileUtils.deleteDirectory(folder.toFile());
            } catch (Exception e) {
                Flashback.LOGGER.warn("Unable to keep an attempt at a scene; its files are in {}", folder, e);
            }
        });
    }

    /** Saves the scene and goes back to the editor, to its beginning. */
    public static void finish() {
        Context scene = context;
        if (scene != null && (isOpen() || phase == Phase.RESETTING)) end(scene, ticks > 0);
    }

    /** Back to the editor without the scene. */
    public static void cancel() {
        Context scene = context;
        if (scene == null) return;
        if (phase == Phase.SETTLING) close(scene);
        else if (isOpen() || phase == Phase.RESETTING) end(scene, false);
    }

    private static void end(Context scene, boolean save) {
        if (phase == Phase.SAVING || phase == Phase.RETURNING || phase == Phase.IDLE) return;
        phase = Phase.SAVING;
        countdownPosition = null;
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.gui.setScreen(null);
        // Nothing that happens from now on belongs to it
        if (Flashback.RECORDER != null) Flashback.RECORDER.setPaused(true);
        onServer(scene, server -> {
            server.tickRateManager().setFrozen(true);
            return null;
        }).whenComplete((unused, frozenError) -> minecraft.schedule(() -> {
            if (context != scene) return;
            Path folder;
            try {
                stopRecorder(scene);
                folder = scene.recordingFolder;
            } catch (Exception e) {
                fail(e);
                return;
            }
            if (!save || folder == null) {
                if (folder != null) CompletableFuture.runAsync(() -> FileUtils.deleteQuietly(folder.toFile()));
                scene.recordingFolder = null;
                goBack(scene);
                return;
            }
            Map<UUID, FilePlayerSkin> skins = Cast.skins();
            CompletableFuture.supplyAsync(() -> {
                try {
                    return SceneSaver.pack(folder, scene.name);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).whenComplete((recording, error) -> minecraft.schedule(() -> {
                if (context != scene) return;
                if (error != null) {
                    fail(error);
                    return;
                }
                scene.recordingFolder = null;
                CompletableFuture.runAsync(() -> FileUtils.deleteQuietly(folder.toFile()));
                try {
                    SceneSaver.Place place = SceneSaver.attach(scene.replayPath, recording, skins);
                    scene.returnPath = place.replay();
                    scene.returnId = place.id();
                    scene.returnTick = place.tick();
                    last = new Place(scene.name, place.replay(), place.tick(), recording);
                    SystemToast.add(minecraft.gui.toastManager(), FlashbackSystemToasts.RECORDING_TOAST,
                        Component.translatable("flashback.scene.saved", scene.name), Component.translatable("flashback.scene.saved.description"));
                } catch (Exception e) {
                    // It is in the list of recordings all the same
                    Flashback.LOGGER.error("Unable to put the scene {} into the project", recording, e);
                    lastError = text("flashback.scene.error.attach", recording.getFileName().toString());
                }
                goBack(scene);
            }));
        }));
    }

    private static void goBack(Context scene) {
        phase = Phase.RETURNING;
        deadline = System.currentTimeMillis() + 300_000;
    }

    private static void stopRecorder(Context scene) throws Exception {
        Recorder recorder = Flashback.RECORDER;
        Flashback.RECORDER = null;
        if (recorder == null) return;
        Exception failure = null;
        try {
            recorder.endTickWithContext(true);
        } catch (Exception e) {
            failure = e;
        }
        scene.recordingFolder = recorder.finish();
        if (failure != null) throw failure;
    }

    private static void close(Context scene) {
        if (context != scene) return;
        context = null;
        phase = Phase.IDLE;
        Cast.clear();
        SceneBlocks.close();
        OverdubSession.deleteTemporaryWorld(scene.worldFolder);
    }

    private static void alert(Minecraft minecraft) {
        minecraft.gui.setScreen(new AlertScreen(() -> minecraft.gui.setScreen(null), Component.translatable("flashback.scene.error"), Component.literal(lastError)));
    }

    private static void fail(Throwable error) {
        Flashback.LOGGER.error("The live scene failed", error);
        Throwable cause = error;
        while (cause.getCause() != null) cause = cause.getCause();
        lastError = cause.getMessage() == null ? cause.toString() : cause.getMessage();
        Context scene = context;
        Minecraft minecraft = Minecraft.getInstance();
        if (scene != null) {
            try {
                stopRecorder(scene);
            } catch (Exception e) {
                Flashback.LOGGER.error("Unable to finish the recording of the scene", e);
            }
            // Whatever was recorded is offered like any other recording
            if (scene.recordingFolder != null && ticks > 0) Flashback.offerReplaySave(scene.recordingFolder);
            scene.recordingFolder = null;
            ReplayWorldExporter.cancelPendingExport();
            boolean away = scene.server != null && !scene.returning;
            if (away) {
                goBack(scene);
                return;
            }
            context = null;
            phase = Phase.IDLE;
            Cast.clear();
            SceneBlocks.close();
        }
        alert(minecraft);
    }

    // ---- The world; server thread ----

    private static ServerPlayer alive(Context scene, MinecraftServer server) {
        ServerPlayer player = server.getPlayerList().getPlayer(scene.playerId);
        if (player == null) throw new IllegalStateException("The player isn't in the world of the scene");
        if (player.isDeadOrDying()) {
            player.connection.handleClientCommand(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
            player = server.getPlayerList().getPlayer(scene.playerId);
        }
        player.closeContainer();
        return player;
    }

    /** While the world holds still the player looks around freely and has everything at hand. */
    private static void free(ServerPlayer player) {
        player.setGameMode(GameType.CREATIVE);
        player.onUpdateAbilities();
    }

    /** "Action": everything is remembered as it is now. */
    private static Vec3 begin(Context scene, MinecraftServer server) {
        ServerPlayer player = alive(scene, server);
        player.setGameMode(scene.mode);
        if (!player.getAbilities().mayfly && !player.onGround()) {
            // Nobody starts a scene by falling out of the sky
            Vec3 at = player.position();
            HitResult hit = player.level().clip(new ClipContext(at.add(0, 0.5, 0), at.add(0, -120, 0), ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, player));
            if (hit.getType() != HitResult.Type.MISS) move(player, hit.getLocation(), player.getYRot(), player.getXRot());
        }
        scene.heldMotion = Vec3.ZERO;
        scene.mark = mark(scene, server, player);
        return player.position();
    }

    private static Mark mark(Context scene, MinecraftServer server, ServerPlayer player) {
        ServerLevel level = player.level();
        ReplayWorldSnapshot.StartState world = new ReplayWorldSnapshot.StartState(level.dimension(),
            ReplayWorldSnapshot.captureEntities(level, entity -> true), SceneBlocks.blockData(level, scene.opened.blockEntities()),
            level.getOverworldClockTime(), level.isRaining(), level.isThundering(),
            player.getVehicle() == null ? null : player.getVehicle().getUUID());
        TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, player.registryAccess());
        player.saveWithoutId(output);
        SceneBlocks.mark();
        return new Mark(world, output.buildResult(), player.getInventory().getSelectedSlot(), player.position(), player.getYRot(), player.getXRot(), Cast.remember());
    }

    private static Vec3 resume(Context scene, MinecraftServer server) {
        ServerPlayer player = alive(scene, server);
        player.setGameMode(scene.mode);
        if (scene.heldPosition != null) move(player, scene.heldPosition, scene.heldYaw, scene.heldPitch);
        else scene.heldMotion = Vec3.ZERO;
        return player.position();
    }

    private static void move(ServerPlayer player, Vec3 position, float yaw, float pitch) {
        player.teleportTo(player.level(), position.x, position.y, position.z, Set.of(), yaw, pitch, true);
        player.setDeltaMovement(Vec3.ZERO);
        player.fallDistance = 0;
    }

    private static void reset(Context scene, MinecraftServer server) {
        Mark mark = scene.mark;
        if (mark == null) return;
        ServerPlayer player = alive(scene, server);
        player.stopRiding();
        ServerLevel level = server.getLevel(mark.world().dimension());
        SceneBlocks.restore();
        ReplayWorldExporter.restoreStart(server, mark.world(), entity -> false);
        Cast.restore(level, mark.cast());
        try {
            player.load(TagValueInput.create(ProblemReporter.DISCARDING, player.registryAccess(), mark.player().copy()));
        } catch (RuntimeException e) {
            Flashback.LOGGER.warn("Unable to bring back how the player was", e);
        }
        player.getInventory().setSelectedSlot(Math.clamp(mark.selectedSlot(), 0, 8));
        player.teleportTo(level, mark.position().x, mark.position().y, mark.position().z, Set.of(), mark.yaw(), mark.pitch(), true);
        player.setDeltaMovement(Vec3.ZERO);
        player.fallDistance = 0;
        if (mark.world().playerVehicle() != null && level.getEntity(mark.world().playerVehicle()) instanceof Entity vehicle) player.startRiding(vehicle, true, false);
        free(player);
        player.resetSentInfo();
        player.inventoryMenu.sendAllDataToRemote();
        player.connection.send(new ClientboundSetHeldSlotPacket(player.getInventory().getSelectedSlot()));
        player.connection.send(new ClientboundSetEntityMotionPacket(player.getId(), Vec3.ZERO));
    }

    // ---- On the screen ----

    private static String time(int ticks) {
        int tenths = ticks / 2;
        return String.format(java.util.Locale.ROOT, "%d:%02d.%d", tenths / 600, tenths / 10 % 60, tenths % 10);
    }

    private static void drawHud(GuiGraphicsExtractor graphics) {
        Phase now = phase;
        Context scene = context;
        if (scene == null || now == Phase.IDLE || now == Phase.SETTLING || now == Phase.OPENING || now == Phase.COUNTDOWN) return;
        Font font = Minecraft.getInstance().font;
        Component key = Flashback.rewindOverdubKeyBind.getTranslatedKeyMessage();
        Component again = Flashback.retakeOverdubKeyBind.getTranslatedKeyMessage();
        Component title, hint;
        int color;
        switch (now) {
            case ROLLING -> {
                title = Component.literal("\u25CF " + time(ticks) + "  ").append(scene.name);
                hint = Component.translatable("flashback.scene.hud.rolling", key, again);
                color = System.currentTimeMillis() % 1200 < 800 ? 0xFFFF5555 : 0xFFB03A3A;
            }
            case HELD -> {
                title = Component.translatable("flashback.scene.hud.held_title", time(ticks));
                hint = Component.translatable("flashback.scene.hud.held", key, again);
                color = 0xFFFFC247;
            }
            case STAGE -> {
                title = Component.translatable("flashback.scene.hud.stage_title", scene.name);
                hint = Component.translatable("flashback.scene.hud.stage", key);
                color = 0xFF7FD6FF;
            }
            case RESETTING -> {
                title = Component.translatable("flashback.scene.hud.resetting");
                hint = Component.empty();
                color = 0xFF7FD6FF;
            }
            default -> {
                title = Component.translatable("flashback.scene.hud.saving");
                hint = Component.empty();
                color = 0xFFFFFFFF;
            }
        }
        int width = Math.max(font.width(title), font.width(hint)) + 16;
        int left = (graphics.guiWidth() - width) / 2;
        int height = hint.getString().isEmpty() ? 18 : 30;
        graphics.fill(left, 4, left + width, 4 + height, 0xA0101014);
        graphics.fill(left, 4 + height, left + width, 5 + height, color);
        graphics.centeredText(font, title, graphics.guiWidth() / 2, 9, color);
        if (height > 18) graphics.centeredText(font, hint, graphics.guiWidth() / 2, 21, 0xFFC8C8C8);

        int edge = TakeTerrain.edgeBlocks();
        if (edge >= 0 && now == Phase.ROLLING) {
            graphics.centeredText(font, Component.translatable("flashback.overdub.edge_hud", edge), graphics.guiWidth() / 2, graphics.guiHeight() / 2 + 24, 0xFFFFAA00);
        }
        if (now == Phase.STAGE || now == Phase.HELD) drawCast(graphics, font);
    }

    private static void drawCast(GuiGraphicsExtractor graphics, Font font) {
        List<Cast.Line> lines = Cast.lines();
        int y = 8;
        graphics.text(font, lines.isEmpty() ? Component.translatable("flashback.scene.hud.no_cast") : Component.translatable("flashback.scene.hud.cast", lines.size()), 8, y, 0xFF7FD6FF, true);
        int shown = Math.min(lines.size(), 12);
        for (int i = 0; i < shown; i++) {
            Cast.Line line = lines.get(i);
            y += 11;
            Component doing = line.health() <= 0 ? Component.translatable("flashback.scene.hud.dead")
                : line.doing() == null ? Component.translatable("flashback.scene.order.stay")
                : Component.translatable("flashback.scene.order." + line.doing().name().toLowerCase(java.util.Locale.ROOT)).append(line.target().isEmpty() ? "" : " \u2192 " + line.target());
            graphics.text(font, Component.literal(line.name() + "  ").append(doing.copy().withStyle(style -> style.withColor(0xA8A8A8))), 8, y, 0xFFFFFFFF, true);
        }
        if (lines.size() > shown) graphics.text(font, Component.literal("+" + (lines.size() - shown)), 8, y + 11, 0xFFA8A8A8, true);
    }
}
