package com.moulberry.flashback.playback;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.IgnoredCustomPayloads;
import com.moulberry.flashback.PacketHelper;
import com.moulberry.flashback.configuration.FlashbackConfigV1;
import com.moulberry.flashback.ext.ConnectionExt;
import com.moulberry.flashback.ext.LevelChunkExt;
import com.moulberry.flashback.TempFolderProvider;
import com.moulberry.flashback.ext.ServerTickRateManagerExt;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.handler.ReplayServerKeyframeHandler;
import com.moulberry.flashback.keyframe.impl.BlockOverrideKeyframe;
import com.moulberry.flashback.keyframe.types.BlockOverrideKeyframeType;
import com.moulberry.flashback.packet.FlashbackAccurateEntityPosition;
import com.moulberry.flashback.packet.FlashbackClearBlockCracks;
import com.moulberry.flashback.packet.FlashbackClearEntities;
import com.moulberry.flashback.packet.FlashbackClearParticles;
import com.moulberry.flashback.packet.FlashbackForceClientTick;
import com.moulberry.flashback.packet.FlashbackInstantlyLerp;
import com.moulberry.flashback.packet.FlashbackRawCustomPayload;
import com.moulberry.flashback.packet.FlashbackRemoteExperience;
import com.moulberry.flashback.packet.FlashbackRemoteFoodData;
import com.moulberry.flashback.packet.FlashbackRemoteSelectHotbarSlot;
import com.moulberry.flashback.packet.FlashbackRemoteSetSlot;
import com.moulberry.flashback.packet.FlashbackSetBorderLerpStartTime;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.ext.MinecraftExt;
import com.moulberry.flashback.ext.ServerGamePacketListenerImplExt;
import com.moulberry.flashback.io.ReplayReader;
import com.moulberry.flashback.packet.FinishedServerTick;
import com.moulberry.flashback.project.PlaybackSource;
import com.moulberry.flashback.record.FlashbackChunkMeta;
import com.moulberry.flashback.record.FlashbackMeta;
import com.moulberry.flashback.record.Recorder;
import com.moulberry.flashback.state.KeyframeTrack;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.IntIterator;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.util.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.*;
import net.minecraft.network.protocol.configuration.ClientConfigurationPacketListener;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.ServerTickRateManager;
import net.minecraft.server.Services;
import net.minecraft.server.WorldStem;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.level.progress.LevelLoadListener;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.stats.ServerStatsCounter;
import net.minecraft.util.Mth;
import net.minecraft.world.BossEvent;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import com.moulberry.flashback.exception.UnsupportedPacketException;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.PrimaryLevelData;
import net.minecraft.world.level.storage.ServerLevelData;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

public class ReplayServer extends IntegratedServer {

    public static int REPLAY_VIEWER_IDS_START = -981723987;
    public static String REPLAY_VIEWER_NAME = "Replay Viewer";

    public volatile int jumpToTick = -1;
    public volatile boolean replayPaused = true;
    public AtomicBoolean forceApplyKeyframes = new AtomicBoolean(false);
    /**
     * For how many more ticks the keyframes are applied once a jump is over. They can be asked for before the replay is
     * there: in the middle of a server tick, or while the viewer enters the world of another recording. The camera would
     * stay where it was on the way.
     */
    private int keyframesWhenThere = 0;
    private static final int KEYFRAMES_WHEN_THERE = 5;

    private boolean isOnTheWay() {
        return this.jumpToTick >= 0 || this.currentTick != this.targetTick || this.isViewerAway();
    }
    public AtomicBoolean sendFinishedServerTick = new AtomicBoolean(false);
    /**
     * Set by the export while the game is being set up for another recording. That goes on with the ticks of the server,
     * and in an export its clock is far ahead: without this it would wait for the time to catch up.
     */
    public volatile boolean tickRightAway = false;
    /** Asked before this tick began. Asked in the middle of it, the answer would come with the world of the tick before. */
    private boolean finishThisTick = false;
    /** Moving several ticks at once, including the tick it lands on (which fastForwarding doesn't cover). */
    public volatile boolean jumping = false;
    private volatile float desiredTickRate = 20.0f;
    private volatile float desiredTickRateManual = 20.0f;
    private boolean desiredFrozen = false;
    private int desiredFrozenDelay = -1;
    private boolean isFrozen = false;
    private int frozenDelay = -1;

    public volatile boolean failedToLoadRegistryDataWarning = false;
    public volatile boolean failedToSpawnPlayerWarning = false;

    private volatile long lastTimeRtc = 0L;
    private volatile long timeRtc = 0L;
    private long pendingTimeRtc = 0L;

    private boolean hasNonSpectatorReplayViewer = false;

    private int currentTick = 0;
    private volatile int targetTick = 0;
    private final int totalTicks;
    public ResourceKey<Level> spawnLevel = null;
    private final ReplayGamePacketHandler gamePacketHandler;
    private final ReplayConfigurationPacketHandler configurationPacketHandler;
    private StreamCodec<ByteBuf, Packet<? super ClientGamePacketListener>> gamePacketCodec;
    private final StreamCodec<ByteBuf, Packet<? super ClientConfigurationPacketListener>> configurationPacketCodec;
    private final List<ReplayPlayer> replayViewers = new ArrayList<>();
    public boolean followLocalPlayerNextTickIfWrongDimension = false;
    public boolean isProcessingSnapshot = false;
    public List<FlashbackRawCustomPayload> customPacketsInSnapshot = new ArrayList<>();
    private boolean processedSnapshot = false;
    public volatile boolean fastForwarding = false;
    public volatile boolean hasServerResourcePack = false;

    private final com.moulberry.flashback.worldbuild.BuildLayer buildLayer = new com.moulberry.flashback.worldbuild.BuildLayer(this);
    private final com.moulberry.flashback.worldbuild.BuildEdits buildEdits = new com.moulberry.flashback.worldbuild.BuildEdits(this);

    private int printFailedDecodePacketCount = 8;

    private final UUID playbackUUID;
    private final FlashbackMeta metadata;
    private final TreeMap<Integer, PlayableChunk> playableChunksByStart = new TreeMap<>();
    private final List<PlaybackSource.Segment> segments = new ArrayList<>();
    private PlayableChunk currentPlayableChunk = null;
    /** The chunk start whose snapshot was just played, so it isn't played a second time from the same tick. */
    private int snapshotPlayedAtTick = -1;
    private int lastSnapshotSegment = 0;
    private boolean forceCachedChunks = false;
    private boolean followAfterSegmentChange = false;
    private final IntSet loadedChunkCacheFiles = new IntOpenHashSet();
    private ReplayReader currentReplayReader = null;

    private record RemotePack(UUID id, String url, String hash){}
    private final Map<UUID, RemotePack> oldRemotePacks = new HashMap<>();
    private final Map<UUID, RemotePack> remotePacks = new java.util.LinkedHashMap<>();
    /** The packs of all the recordings on the timeline: they are loaded together when it is opened, see ReplayPacks. */
    private java.util.Set<com.moulberry.flashback.packs.ProjectPacks.Sent> projectPacks = null;
    private boolean packsSwitchedOff = false;
    private final Map<UUID, BossEvent> bossEvents = new HashMap<>();
    private Component tabListHeader = Component.empty();
    private Component tabListFooter = Component.empty();
    private final Map<ResourceKey<Level>, IntSet> needsPositionUpdate = new HashMap<>();
    private final com.moulberry.flashback.overdub.OverdubPlayback overdubPlayback = new com.moulberry.flashback.overdub.OverdubPlayback(this);

    private Component shutdownReason = null;
    private final List<PlaybackSource> playbackSources;
    private boolean initializedWithSnapshot = false;

    /** A project is played (also one with a single recording), not a recording on its own. */
    private final boolean project;
    /** What is trimmed away from the recordings of the project: playback jumps over it. */
    private volatile com.moulberry.flashback.project.TimelineCuts cuts = com.moulberry.flashback.project.TimelineCuts.NONE;
    private volatile List<com.moulberry.flashback.project.RecordingCuts> recordingCuts = List.of();
    /** The empty room between the pieces: playback waits there, and the picture is black. */
    private volatile com.moulberry.flashback.project.TimelineGaps gaps = com.moulberry.flashback.project.TimelineGaps.NONE;
    /** The film is in the empty room in front of this tick, -1 when it is not in any. */
    private volatile int gapTick = -1;
    /** How many ticks of that empty room are over. */
    private volatile int gapElapsed = 0;
    /** Asked for together with {@link #jumpToTick}: go into the empty room in front of that tick. */
    private volatile int pendingGapTick = -1;
    private volatile int pendingGapElapsed = 0;
    /**
     * Set by the export together with {@link #jumpToTick} when that jump goes over a cut: what is between is then
     * passed quietly, as when the timeline is clicked, instead of being played into the film all at once.
     */
    public volatile boolean quietJump = false;
    /** Chunks whose light the light thread still works on. It is sent to the viewers when it is done. */
    public final java.util.concurrent.atomic.AtomicInteger lightOnItsWay = new java.util.concurrent.atomic.AtomicInteger();
    /** How often the light of a chunk was sent and not taken in yet. The client gets a packet of its own, so it goes by the place. */
    private final Long2IntOpenHashMap lightSent = new Long2IntOpenHashMap();

    public void lightWasSent(int x, int z) {
        synchronized (this.lightSent) {
            this.lightSent.addTo(ChunkPos.pack(x, z), 1);
        }
    }

    public void lightWasTakenIn(int x, int z) {
        synchronized (this.lightSent) {
            long pos = ChunkPos.pack(x, z);
            // The game sends light of its own too, nobody waits for that
            if (this.lightSent.containsKey(pos) && this.lightSent.addTo(pos, -1) <= 1) {
                this.lightSent.remove(pos);
            }
        }
    }

    public void forgetLostLight() {
        synchronized (this.lightSent) {
            this.lightSent.clear();
        }
    }

    /** Whether all the light of the recording is with the viewers. */
    public boolean isLightThere() {
        synchronized (this.lightSent) {
            return this.lightOnItsWay.get() <= 0 && this.lightSent.isEmpty();
        }
    }
    /**
     * Counts down after playback arrived at another recording of the project. The loading screens the game shows then
     * pause it for a moment, which must not stop a playback that was running.
     */
    private int loadingNextRecordingTicks = 0;
    /** While several steps are made in one go: the export is only told when the last one is done. */
    private boolean holdFinishedServerTick = false;

    private final IgnoredCustomPayloads ignoredCustomPayloads = new IgnoredCustomPayloads();

    public ReplayServer(Thread thread, Minecraft minecraft, LevelStorageSource.LevelStorageAccess levelStorageAccess, PackRepository packRepository, WorldStem worldStem,
                        Optional<GameRules> gameRules, Services services, LevelLoadListener levelLoadListener, MinecraftExt.StartReplayServerInfo info) {
        super(thread, minecraft, levelStorageAccess, packRepository, worldStem, gameRules, services, levelLoadListener);
        this.playbackUUID = info.playbackUUID();
        this.playbackSources = List.copyOf(info.sources());
        this.metadata = info.metadata();
        this.project = info.project();
        this.recordingCuts = List.copyOf(info.recordingCuts());
        int[] lengths = new int[this.playbackSources.size()];
        for (int i = 0; i < lengths.length; i++) {
            lengths[i] = com.moulberry.flashback.project.ReplayProject.durationOf(this.playbackSources.get(i).metadata());
        }
        this.cuts = com.moulberry.flashback.project.TimelineCuts.of(lengths, this.recordingCuts);
        this.gaps = com.moulberry.flashback.project.TimelineGaps.of(lengths, this.recordingCuts, this.cuts);

        this.gamePacketHandler = new ReplayGamePacketHandler(this);
        this.configurationPacketHandler = new ReplayConfigurationPacketHandler(this);

        this.gamePacketCodec = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(this.registryAccess())).codec();
        this.configurationPacketCodec = ConfigurationProtocols.CLIENTBOUND.codec();

        int ticks = 0;
        for (int segment = 0; segment < this.playbackSources.size(); segment++) {
            PlaybackSource source = this.playbackSources.get(segment);
            ReplayChunkCache chunkCache = new ReplayChunkCache(source.fileSystem());
            int segmentStart = ticks;
            boolean firstOfSegment = true;
            for (Map.Entry<String, FlashbackChunkMeta> entry : source.metadata().chunks.entrySet()) {
                FlashbackChunkMeta chunkMeta = entry.getValue();
                if (this.playbackSources.size() > 1 && chunkMeta.duration <= 0) {
                    continue; // Would take the place of the next recording's start
                }
                if (segment > 0 && firstOfSegment) {
                    // Another recording starts here: nothing carries over, its snapshot has to be played
                    FlashbackChunkMeta forced = new FlashbackChunkMeta();
                    forced.duration = chunkMeta.duration;
                    forced.forcePlaySnapshot = true;
                    chunkMeta = forced;
                }
                firstOfSegment = false;
                this.playableChunksByStart.put(ticks, new PlayableChunk(chunkMeta,
                    source.fileSystem().getPath("/"+entry.getKey()), segment, chunkCache));
                ticks += chunkMeta.duration;
            }
            this.segments.add(new PlaybackSource.Segment(source.metadata().name, segmentStart, ticks - segmentStart));
        }

        this.totalTicks = ticks;

        // A project whose start is trimmed away opens where its film starts
        int firstPlayed = this.cuts.skip(0);
        if (firstPlayed > 0 && firstPlayed < ticks) {
            this.jumpToTick = firstPlayed;
        }
        // And a film that starts with empty room starts in it
        if (firstPlayed < ticks && this.gaps.at(firstPlayed) > 0) {
            this.gapTick = firstPlayed;
            this.gapElapsed = 0;
            this.pendingGapTick = firstPlayed;
            this.pendingGapElapsed = 0;
        }
    }

    /** The index of the recording shown when playback arrives at this tick: at a boundary still the one that ends. */
    public int getSegmentShownAt(int tick) {
        List<PlaybackSource.Segment> segments = this.getSegments();
        int shown = 0;
        for (int i = 1; i < segments.size(); i++) {
            if (segments.get(i).startTick() < tick) {
                shown = i;
            }
        }
        return shown;
    }

    /** The recordings on the timeline, one after another. One in a normal replay. */
    public List<PlaybackSource.Segment> getSegments() {
        return this.segments;
    }

    public boolean isProject() {
        return this.project;
    }


    public com.moulberry.flashback.project.TimelineCuts getCuts() {
        return this.cuts;
    }

    /** How each recording on the timeline is cut up in the editor, in order. */
    public List<com.moulberry.flashback.project.RecordingCuts> getRecordingCuts() {
        return this.recordingCuts;
    }

    public void setRecordingCuts(List<com.moulberry.flashback.project.RecordingCuts> recordingCuts) {
        List<PlaybackSource.Segment> segments = this.getSegments();
        int[] lengths = new int[segments.size()];
        for (int i = 0; i < lengths.length; i++) {
            lengths[i] = segments.get(i).lengthTicks();
        }
        this.recordingCuts = List.copyOf(recordingCuts);
        this.cuts = com.moulberry.flashback.project.TimelineCuts.of(lengths, this.recordingCuts);
        this.gaps = com.moulberry.flashback.project.TimelineGaps.of(lengths, this.recordingCuts, this.cuts);
    }

    public com.moulberry.flashback.project.TimelineGaps getGaps() {
        return this.gaps;
    }

    /** The tick the film is waiting in front of, in the empty room between two pieces; -1 when it is not in any. */
    public int getGapTick() {
        int pending = this.pendingGapTick;
        if (pending >= 0 && this.jumpToTick == pending) {
            return pending;
        }
        int tick = this.gapTick;
        return tick >= 0 && this.gaps.at(tick) > 0 ? tick : -1;
    }

    /** How many ticks of the empty room the film is in are still to come. */
    public int getGapRemaining() {
        int pending = this.pendingGapTick;
        if (pending >= 0 && this.jumpToTick == pending) {
            return Math.max(0, this.gaps.at(pending) - this.pendingGapElapsed);
        }
        int tick = this.gapTick;
        return tick < 0 ? 0 : Math.max(0, this.gaps.at(tick) - this.gapElapsed);
    }

    /** Into the empty room in front of this tick, with this many ticks of it over. */
    public void goToGap(int tick, int elapsed) {
        this.pendingGapElapsed = Math.max(0, elapsed);
        this.pendingGapTick = tick;
        this.jumpToTick = tick;
    }

    private ReplayReader useChunk(PlayableChunk chunk) {
        this.currentPlayableChunk = chunk;
        return chunk.getOrLoadReplayReader(this.registryAccess());
    }

    public FlashbackMeta getMetadata() {
        return this.metadata;
    }

    private volatile boolean recipesLeftOut = false;

    /**
     * Recipes, advancements and loot tables are read again for every recording from another server, half a second each
     * time. Nothing of it is in a film, so an export goes without them. They are read once when it is over, for takes and
     * live scenes.
     */
    public boolean leavesOutRecipes() {
        return this.recipesLeftOut;
    }

    @Override
    public CompletableFuture<Void> reloadResources(Collection<String> packs) {
        this.recipesLeftOut = Flashback.isExporting();
        return super.reloadResources(packs);
    }

    public void updateRegistry(FeatureFlagSet featureFlagSet,
                               List<Packet<? super ClientConfigurationPacketListener>> initialPackets,
                               List<ConfigurationTask> configurationTasks,
                               @Nullable Collection<String> knownPackIds) {
        if (this.worldData instanceof PrimaryLevelData primaryLevelData) {
            primaryLevelData.settings = new LevelSettings(
                primaryLevelData.settings.levelName(),
                primaryLevelData.settings.gameType(),
                primaryLevelData.settings.difficultySettings(),
                primaryLevelData.settings.allowCommands(),
                new WorldDataConfiguration(
                    this.worldData.getDataConfiguration().dataPacks(),
                    featureFlagSet
                )
            );
        } else {
            this.worldData.setDataConfiguration(new WorldDataConfiguration(
                this.worldData.getDataConfiguration().dataPacks(),
                featureFlagSet
            ));
        }

        this.gameRules = this.gameRules.copy(featureFlagSet);

        this.reloadResources(knownPackIds != null ? knownPackIds : this.getPackRepository().getSelectedIds());
        this.clockManager().init(this);

        this.gamePacketCodec = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(this.registryAccess())).codec();

        if (this.currentReplayReader != null) {
            this.currentReplayReader.changeRegistryAccess(this.registryAccess());
        }

        boolean switched = false;
        List<ServerPlayer> players = new ArrayList<>(this.getPlayerList().getPlayers());
        for (ServerPlayer player : players) {
            if (player instanceof ReplayPlayer) {
                ((ServerGamePacketListenerImplExt)player.connection).flashback$switchToConfigWithTasks(initialPackets, configurationTasks);
                this.awayViewers.add(player.connection);
                this.viewersAwaySince = System.currentTimeMillis();
            } else {
                continue;
            }
            switched = true;
        }
        if (!switched) {
            // The timeline went on to yet another recording before the viewer even left the world: only the last one counts
            for (var connection : this.awayViewers) {
                ((ServerGamePacketListenerImplExt)connection).flashback$changeConfigTasks(initialPackets, configurationTasks);
            }
        }
        this.replayViewers.clear();
    }

    /**
     * Viewers whose game is being set up for a recording from another server. They are in no world meanwhile, and would
     * never come back when the timeline moved on to another recording: they'd be told about the wrong one.
     */
    private final List<net.minecraft.server.network.ServerGamePacketListenerImpl> awayViewers = Collections.synchronizedList(new ArrayList<>());
    private long viewersAwaySince = 0;
    private static final long MOST_AWAY_MILLIS = 20_000;

    /** Whether a viewer is still being set up for another recording and in no world. */
    public boolean areViewersAway() {
        return !this.awayViewers.isEmpty();
    }

    /** While true the timeline waits. An export moves the client by itself, it can't wait for it. */
    private boolean isViewerAway() {
        if (this.awayViewers.isEmpty() || Flashback.EXPORT_JOB != null) {
            return false;
        }
        if (System.currentTimeMillis() - this.viewersAwaySince > MOST_AWAY_MILLIS) {
            Flashback.LOGGER.warn("The viewer didn't come back from the change of recordings in time");
            this.awayViewers.clear();
            return false;
        }
        return true;
    }

    private final AtomicInteger newPlayerIds = new AtomicInteger(REPLAY_VIEWER_IDS_START);
    public ReplayPlayer createPlayer(ServerLevel level, GameProfile gameProfile, ClientInformation clientInformation) {
        if (spawnLevel != null) {
            ServerLevel serverLevel = ReplayServer.this.getLevel(spawnLevel);
            if (serverLevel != null) {
                level = serverLevel;
            }
        }

        ReplayPlayer player = new ReplayPlayer(ReplayServer.this, level, gameProfile, clientInformation);
        player.setId(newPlayerIds.getAndDecrement());
        player.followLocalPlayerNextTick = true;
        return player;
    }

    @Override
    public boolean initServer() {
        this.setPlayerList(new PlayerList(this, this.registries(), this.playerDataStorage, this.notificationManager()) {
            @Override
            public void placeNewPlayer(Connection connection, ServerPlayer serverPlayer, CommonListenerCookie commonListenerCookie) {
                if (Flashback.getConfig().internal.filterUnnecessaryPackets) {
                    ((ConnectionExt)connection).flashback$setFilterUnnecessaryPackets();
                }
                super.placeNewPlayer(connection, serverPlayer, commonListenerCookie);
                if (serverPlayer instanceof ReplayPlayer) {
                    ReplayServer.this.awayViewers.clear();
                }
            }

            @Override
            public boolean canBypassPlayerLimit(NameAndId nameAndId) {
                return true;
            }

            @Override
            public void broadcastSystemMessage(Component component, Function<ServerPlayer, Component> function, boolean bl) {
            }

            @Override
            public void sendPlayerPermissionLevel(ServerPlayer serverPlayer) {
                if (serverPlayer instanceof FlashbackFakePlayer) {
                    return;
                }
                super.sendPlayerPermissionLevel(serverPlayer);
            }

            @Override
            public void sendAllPlayerInfo(ServerPlayer serverPlayer) {
                if (serverPlayer instanceof FlashbackFakePlayer) {
                    return;
                }
                super.sendAllPlayerInfo(serverPlayer);
            }

            @Override
            public void broadcastAll(Packet<?> packet) {
                if (packet instanceof ClientboundSetBorderLerpSizePacket) {
                    long time = ReplayServer.this.currentTick * 50L;
                    for (ReplayPlayer replayViewer : replayViewers) {
                        ServerPlayNetworking.send(replayViewer, new FlashbackSetBorderLerpStartTime(time));
                    }
                }

                super.broadcastAll(packet);
            }

            @Override
            public void broadcast(@Nullable Player player, double x, double y, double z, double distance, ResourceKey<Level> resourceKey, Packet<?> packet) {
                UUID audioSourceEntity = null;

                EditorState editorState = ReplayServer.this.getEditorState();
                if (editorState != null) {
                    audioSourceEntity = editorState.audioSourceEntity;
                }

                for (ReplayPlayer replayViewer : ReplayServer.this.replayViewers) {
                    if (replayViewer != player && replayViewer.level().dimension() == resourceKey) {
                        Vec3 source = replayViewer.position();

                        if (audioSourceEntity != null) {
                            Entity entity = replayViewer.level().getEntity(audioSourceEntity);
                            if (entity != null) {
                                source = entity.position();
                            }
                        }

                        double dx = x - source.x;
                        double dy = y - source.y;
                        double dz = z - source.z;
                        if (dx*dx + dy*dy + dz*dz < distance*distance) {
                            replayViewer.connection.send(packet);
                        }
                    }
                }
            }

            @Override
            public void sendLevelInfo(ServerPlayer serverPlayer, ServerLevel serverLevel) {
                if (serverPlayer instanceof FlashbackFakePlayer) {
                    return;
                }

                super.sendLevelInfo(serverPlayer, serverLevel);

                // Send all resource packs
                serverPlayer.connection.send(new ClientboundResourcePackPopPacket(Optional.empty()));

                EditorState editorState = ReplayServer.this.getEditorState();
                if (!editorState.replayVisuals.disableServerResourcePack) {
                    for (RemotePack remotePack : remotePacks.values()) {
                        serverPlayer.connection.send(new ClientboundResourcePackPushPacket(remotePack.id,
                            remotePack.url, remotePack.hash, true, Optional.empty()));
                    }
                    otherPacks().forEach(serverPlayer.connection::send);
                } else {
                    // Switched off while nobody was there to be told
                    serverPlayer.connection.send(new ClientboundResourcePackPopPacket(Optional.of(com.moulberry.flashback.packs.ReplayPacks.UNLOAD)));
                }

                // Tick resource packs to prevent race condition with pack being loaded in between now and tick
                ReplayServer.this.tickResourcePacks(editorState);

                // Send tab list customization
                serverPlayer.connection.send(new ClientboundTabListPacket(tabListHeader, tabListFooter));

                // Send world border
                serverPlayer.connection.send(new ClientboundInitializeBorderPacket(serverLevel.getWorldBorder()));

                // Send custom payloads found during snapshot
                ReplayServer.this.customPacketsInSnapshot.removeIf(packet -> {
                    try {
                        ServerPlayNetworking.send(serverPlayer, packet);
                        return false;
                    } catch (Exception e) {
                        return true;
                    }
                });
            }

            @Override
            protected void save(ServerPlayer serverPlayer) {
            }

            @Override
            public void saveAll() {
            }

            @Override
            public void removeAll() {
                if (shutdownReason == null) {
                    super.removeAll();
                } else {
                    List<ServerPlayer> players = this.getPlayers();
                    for (ServerPlayer player : players) {
                        player.connection.disconnect(shutdownReason);
                    }
                }
            }

            @Override
            public ServerStatsCounter getPlayerStats(Player player) {
                File statsDir = this.getServer().getWorldPath(LevelResource.PLAYER_STATS_DIR).toFile();
                File statsFile = new File(statsDir, player.getUUID() + ".json");
                return new ServerStatsCounter(this.getServer(), statsFile.toPath());
            }
        });

        super.initServer();

        return true;
    }

    public void pushRemotePack(UUID uuid, String url, String hash) {
        this.remotePacks.put(uuid, new RemotePack(uuid, url, hash));
    }

    public void popRemotePack(UUID uuid) {
        this.remotePacks.remove(uuid);
    }

    public void popAllRemotePacks() {
        this.remotePacks.clear();
    }

    public void setTabListCustomization(Component header, Component footer) {
        this.tabListHeader = header;
        this.tabListFooter = footer;
        this.getPlayerList().broadcastAll(new ClientboundTabListPacket(header, footer));
    }

    public void goToReplayTick(int tick) {
        this.pendingGapTick = -1;
        this.jumpToTick = tick;
        LockSupport.unpark(this.getRunningThread()); // It may be asleep until its next tick
    }

    public float getDesiredTickRate(boolean manual) {
        if (manual) {
            return this.desiredTickRateManual;
        } else {
            return this.desiredTickRate;
        }
    }

    public void setDesiredTickRate(float tickrate, boolean manual) {
        if (manual) {
            this.desiredTickRateManual = tickrate;
        } else {
            this.desiredTickRate = tickrate;
        }
    }

    public void setFrozen(boolean frozen, int delay) {
        this.desiredFrozen = frozen;
        this.desiredFrozenDelay = delay;
    }

    public int getReplayTick() {
        return this.targetTick;
    }

    private int lastReplayTick;
    private long lastTickTimeNanos;

    public double getPartialReplayTick() {
        if (this.replayPaused || this.isPaused()) {
            return this.targetTick;
        } else {
            long currentNanos = Util.getNanos();
            long nanosPerTick = this.tickRateManager().nanosecondsPerTick();

            double partial = (currentNanos - this.lastTickTimeNanos) / (double) nanosPerTick;
            partial = Math.max(0, Math.min(1, partial));

            return this.lastReplayTick + partial;
        }
    }

    /** The end of the timeline: of the recording, or of a take that goes on after it. */
    public int getTotalReplayTicks() {
        return this.overdubPlayback.totalTicks(this.totalTicks);
    }

    public com.moulberry.flashback.worldbuild.BuildLayer buildLayer() {
        return this.buildLayer;
    }

    public com.moulberry.flashback.worldbuild.BuildEdits buildEdits() {
        return this.buildEdits;
    }

    public com.moulberry.flashback.overdub.OverdubPlayback getOverdubPlayback() {
        return this.overdubPlayback;
    }

    public boolean isReadyForOverdub() {
        // A frozen world never catches up with the timeline, but it is a settled state to start a take from
        return this.initializedWithSnapshot && (this.currentTick == this.targetTick || this.isFrozen) && this.jumpToTick < 0 && !this.isProcessingSnapshot
            && this.awayViewers.isEmpty();
    }

    public void markOverdubPositionUpdate(Entity entity) {
        this.needsPositionUpdate.computeIfAbsent(entity.level().dimension(), ignored -> new IntOpenHashSet()).add(entity.getId());
    }

    public boolean doClientRendering() {
        return !this.isProcessingSnapshot && !this.processedSnapshot && !this.fastForwarding;
    }

    public void updateBossBar(ClientboundBossEventPacket packet) {
        packet.dispatch(new ClientboundBossEventPacket.Handler() {
            @Override
            public void add(UUID uuid, Component component, float progress, BossEvent.BossBarColor bossBarColor, BossEvent.BossBarOverlay bossBarOverlay, boolean darkenScreen, boolean playBossMusic, boolean createWorldFog) {
                BossEvent old = bossEvents.remove(uuid);
                BossEvent newEvent = new BossEvent(uuid, component, bossBarColor, bossBarOverlay) {};
                newEvent.setProgress(progress);
                newEvent.setDarkenScreen(darkenScreen);
                newEvent.setPlayBossMusic(playBossMusic);
                newEvent.setCreateWorldFog(createWorldFog);
                if (old != null) {
                    if (old.getProgress() != progress) {
                        getPlayerList().broadcastAll(ClientboundBossEventPacket.createUpdateProgressPacket(newEvent));
                    }
                    if (!old.getName().equals(component)) {
                        getPlayerList().broadcastAll(ClientboundBossEventPacket.createUpdateNamePacket(newEvent));
                    }
                    if (!old.getColor().equals(bossBarColor) || !old.getOverlay().equals(bossBarOverlay)) {
                        getPlayerList().broadcastAll(ClientboundBossEventPacket.createUpdateStylePacket(newEvent));
                    }
                    if (old.shouldDarkenScreen() != darkenScreen || old.shouldPlayBossMusic() != playBossMusic || old.shouldCreateWorldFog() != createWorldFog) {
                        getPlayerList().broadcastAll(ClientboundBossEventPacket.createUpdatePropertiesPacket(newEvent));
                    }
                } else {
                    getPlayerList().broadcastAll(ClientboundBossEventPacket.createAddPacket(newEvent));
                }
                bossEvents.put(uuid, newEvent);
            }

            @Override
            public void remove(UUID uuid) {
                if (bossEvents.remove(uuid) != null) {
                    getPlayerList().broadcastAll(ClientboundBossEventPacket.createRemovePacket(uuid));
                }
            }

            @Override
            public void updateProgress(UUID uuid, float progress) {
                BossEvent current = bossEvents.get(uuid);
                if (current != null) {
                    current.setProgress(progress);
                    getPlayerList().broadcastAll(ClientboundBossEventPacket.createUpdateProgressPacket(current));
                }
            }

            @Override
            public void updateName(UUID uuid, Component component) {
                BossEvent current = bossEvents.get(uuid);
                if (current != null) {
                    current.setName(component);
                    getPlayerList().broadcastAll(ClientboundBossEventPacket.createUpdateNamePacket(current));
                }
            }

            @Override
            public void updateStyle(UUID uuid, BossEvent.BossBarColor bossBarColor, BossEvent.BossBarOverlay bossBarOverlay) {
                BossEvent current = bossEvents.get(uuid);
                if (current != null) {
                    current.setColor(bossBarColor);
                    current.setOverlay(bossBarOverlay);
                    getPlayerList().broadcastAll(ClientboundBossEventPacket.createUpdateStylePacket(current));
                }
            }

            @Override
            public void updateProperties(UUID uuid, boolean darkenScreen, boolean playBossMusic, boolean createWorldFog) {
                BossEvent current = bossEvents.get(uuid);
                if (current != null) {
                    current.setDarkenScreen(darkenScreen);
                    current.setPlayBossMusic(playBossMusic);
                    current.setCreateWorldFog(createWorldFog);
                    getPlayerList().broadcastAll(ClientboundBossEventPacket.createUpdatePropertiesPacket(current));
                }
            }
        });
    }

    public Collection<ReplayPlayer> getReplayViewers() {
        return this.replayViewers;
    }

    public int getLocalPlayerId() {
        return this.gamePacketHandler.localPlayerId;
    }

    public void setTimeRtc(long rtc) {
        this.pendingTimeRtc = rtc;
    }

    public void updateTimeRtc(byte delta) {
        if (this.pendingTimeRtc == 0) {
            this.pendingTimeRtc = this.timeRtc;
        }
        this.pendingTimeRtc += 50L + delta;
    }

    public boolean hasRtcData() {
        return this.lastTimeRtc != 0 || this.timeRtc != 0 || this.pendingTimeRtc != 0;
    }

    public long getInterpolatedRtc() {
        if (this.replayPaused || this.isPaused() || this.timeRtc < this.lastTimeRtc) {
            return this.timeRtc;
        } else {
            long currentNanos = Util.getNanos();
            long nanosPerTick = this.tickRateManager().nanosecondsPerTick();

            double partial = (currentNanos - this.lastTickTimeNanos) / (double) nanosPerTick;
            partial = Math.max(0, Math.min(1, partial));

            return this.lastTimeRtc + (long)((this.timeRtc - this.lastTimeRtc) * partial);
        }
    }

    public void handleNextTick() {
        if (this.isProcessingSnapshot) {
            throw new IllegalStateException("Can't go to next tick while processing snapshot");
        }

        this.gamePacketHandler.flushPendingEntities();
        this.currentTick += 1;
        this.updateRtc();
    }

    private void updateRtc() {
        if (!this.hasRtcData()) {
            return;
        }

        if (this.pendingTimeRtc == 0 && this.timeRtc != 0) {
            this.pendingTimeRtc = this.timeRtc + 50L;
        }
        if (this.lastTimeRtc == 0 || this.lastTimeRtc > this.pendingTimeRtc) {
            this.lastTimeRtc = this.pendingTimeRtc;
        } else {
            this.lastTimeRtc = this.timeRtc;
        }
        this.timeRtc = this.pendingTimeRtc;
        this.pendingTimeRtc = 0L;
    }

    public void handleConfigurationPacket(RegistryFriendlyByteBuf friendlyByteBuf) {
        Packet<? super ClientConfigurationPacketListener> packet = this.configurationPacketCodec.decode(friendlyByteBuf);
        this.gamePacketHandler.flushPendingEntities();
        packet.handle(this.configurationPacketHandler);
    }

    public void handleGamePacket(RegistryFriendlyByteBuf friendlyByteBuf) {
        this.configurationPacketHandler.flushPendingConfiguration();

        int start = friendlyByteBuf.readerIndex();
        Packet<? super ClientGamePacketListener> packet;
        try {
            packet = this.gamePacketCodec.decode(friendlyByteBuf);
        } catch (DecoderException decoderException) {
            // Failed to decode packet, lets try ignoring it
            if (printFailedDecodePacketCount > 0) {
                Flashback.LOGGER.error("Failed to decode packet from replay stream", decoderException);
                printFailedDecodePacketCount -= 1;
            }

            this.gamePacketHandler.flushPendingEntities();
            friendlyByteBuf.readerIndex(friendlyByteBuf.writerIndex());
            return;
        }
        int end = friendlyByteBuf.readerIndex();

        if (!AllowPendingEntityPacketSet.allowPendingEntity(packet)) {
            this.gamePacketHandler.flushPendingEntities();
        }

        // Special case for custom payloads to avoid reserialization
        // This is necessary because some mods are poorly written and
        // the packet != encode(decode(packet))
        if (packet instanceof ClientboundCustomPayloadPacket custom) {
            try {
                var id = custom.payload().type().id();
                this.ignoredCustomPayloads.setFromConfigString(Flashback.getConfig().advanced.ignoredCustomPayloads);
                if (this.ignoredCustomPayloads.isIgnored(id)) {
                    return;
                }

                friendlyByteBuf.readerIndex(start);
                friendlyByteBuf.readVarInt(); // skip packet id
                int dataSize = end - friendlyByteBuf.readerIndex();
                if (dataSize < 0) return;
                byte[] rawBytes = ByteBufUtil.getBytes(friendlyByteBuf.readBytes(dataSize));

                var rawCustomPayload = new FlashbackRawCustomPayload(rawBytes, false);

                if (this.isProcessingSnapshot) {
                    this.customPacketsInSnapshot.add(rawCustomPayload);
                }

                for (ServerPlayer replayViewer : this.getReplayViewers()) {
                    ServerPlayNetworking.send(replayViewer, rawCustomPayload);
                }
            } catch (Exception ignored) {}
            friendlyByteBuf.readerIndex(end);
            return;
        }

        if (packet instanceof net.minecraft.network.protocol.BundleDelimiterPacket) {
            // Only in recordings converted from an older version of the game: the converter marks packets that
            // belong together. A replay handles a whole tick at once, so the marks mean nothing here.
            return;
        }

        try {
            packet.handle(this.gamePacketHandler);
        } catch (UnsupportedPacketException e) {
            // One packet a replay has no use for is no reason to lose the whole recording
            if (this.skippedPackets.add(packet.type().id().toString())) {
                Flashback.LOGGER.warn("{}, the replay goes on without it", e.getMessage());
            }
        }
    }

    private final java.util.Set<String> skippedPackets = new java.util.HashSet<>();

    public void handleCreateLocalPlayer(RegistryFriendlyByteBuf friendlyByteBuf) {
        this.configurationPacketHandler.flushPendingConfiguration();
        this.gamePacketHandler.flushPendingEntities();
        this.gamePacketHandler.handleCreateLocalPlayer(friendlyByteBuf);
    }

    public void handleAccuratePlayerPosition(RegistryFriendlyByteBuf friendlyByteBuf) {
        FlashbackConfigV1 config = Flashback.getConfig();
        if (config.advanced.disableIncreasedFirstPersonUpdates) {
            friendlyByteBuf.readerIndex(friendlyByteBuf.writerIndex());
            return;
        }

        var packet = FlashbackAccurateEntityPosition.STREAM_CODEC.decode(friendlyByteBuf);

        for (ReplayPlayer replayViewer : this.replayViewers) {
            ServerPlayNetworking.send(replayViewer, packet);
        }
    }

    public void handleMoveEntities(RegistryFriendlyByteBuf friendlyByteBuf) {
        this.gamePacketHandler.flushPendingEntities();
        this.configurationPacketHandler.flushPendingConfiguration();

        int levelCount = friendlyByteBuf.readVarInt();
        for (int i = 0; i < levelCount; i++) {
            ResourceKey<Level> dimension = friendlyByteBuf.readResourceKey(Registries.DIMENSION);
            ServerLevel level = this.levels.get(dimension);

            IntSet positionUpdateSet = null;
            if (level != null) {
                positionUpdateSet = this.needsPositionUpdate.computeIfAbsent(dimension, k -> new IntOpenHashSet());
            }

            int count = friendlyByteBuf.readVarInt();
            for (int j = 0; j < count; j++) {
                int id = friendlyByteBuf.readVarInt();
                double x = friendlyByteBuf.readDouble();
                double y = friendlyByteBuf.readDouble();
                double z = friendlyByteBuf.readDouble();
                float yaw = friendlyByteBuf.readFloat();
                float pitch = friendlyByteBuf.readFloat();
                float headYaw = friendlyByteBuf.readFloat();
                boolean onGround = friendlyByteBuf.readBoolean();

                if (level != null) {
                    Entity entity = level.getEntity(id);
                    if (entity != null) {
                        if (entity.isPassenger()) {
                            entity.setYRot(yaw);
                            entity.setXRot(pitch);
                        } else {
                            entity.snapTo(x, y, z, yaw, pitch);
                            updatePositionOfPassengers(entity);
                        }

                        entity.setYHeadRot(headYaw);
                        if (entity.onGround() != onGround) {
                            entity.setOnGround(onGround);
                        }

                        if (entity instanceof ItemEntity || entity instanceof ExperienceOrb) {
                            continue;
                        }

                        positionUpdateSet.add(id);
                    } else if (!this.isFrozen) {
                        byte yRot = (byte) Mth.floor(yaw * 256.0F / 360.0F);
                        byte xRot = (byte) Mth.floor(pitch * 256.0F / 360.0F);
                        this.getPlayerList().broadcastAll(PacketHelper.createTeleportForUnknown(id, x, y, z, yRot, xRot, onGround));
                    }
                }
            }
        }
    }

    private void updatePositionOfPassengers(Entity vehicle) {
        for (Entity passenger : vehicle.getPassengers()) {
            vehicle.positionRider(passenger);
            updatePositionOfPassengers(passenger);
        }
    }

    public void handleLevelChunkCached(int index) {
        PlayableChunk playableChunk = this.currentPlayableChunk;
        ClientboundLevelChunkWithLightPacket packet = playableChunk.chunkCache.getOrLoad(index, this.registryAccess(), this.gamePacketCodec);
        int cachedChunkId = playableChunk.uniqueCachedChunkId(index);

        if (packet != null) {
            this.configurationPacketHandler.flushPendingConfiguration();
            this.gamePacketHandler.flushPendingEntities();

            try {
                int x = packet.getX();
                int z = packet.getZ();
                LevelChunk chunk = this.gamePacketHandler.level().getChunk(x, z);

                if (Flashback.EXPORT_JOB != null || this.forceCachedChunks || !doesCachedChunkIdMatch(chunk, cachedChunkId) || this.gamePacketHandler.forceSendChunksDueToMovingPistonShenanigans.contains(ChunkPos.pack(x, z))) {
                    packet.handle(this.gamePacketHandler);

                    if (chunk instanceof LevelChunkExt ext) {
                        ext.flashback$setCachedChunkId(cachedChunkId);
                    }
                }
            } catch (Exception ignored) {
                // Some mods are apparently incapable of returning a chunk when requesting it which causes an error here
                // Why a mod would be designed to do that? Only god knows
            }
        } else {
            Flashback.LOGGER.error("Missing cached level chunk: {}", index);
        }
    }

    private java.util.concurrent.CompletableFuture<RecordedTerrain> recordedTerrain;

    /** Replay server thread: starts looking for all terrain of the recording, so it is known once it is needed. */
    public java.util.concurrent.CompletableFuture<RecordedTerrain> findRecordedTerrain() {
        if (this.recordedTerrain == null) {
            TreeMap<Integer, PlayableChunk> recording = new TreeMap<>(this.playableChunksByStart);
            var registries = this.registryAccess();
            var codec = this.gamePacketCodec;
            this.recordedTerrain = java.util.concurrent.CompletableFuture.supplyAsync(() -> RecordedTerrain.of(recording, registries, codec));
        }
        return this.recordedTerrain;
    }

    private PlayableChunk recordingAt(int tick) {
        Map.Entry<Integer, PlayableChunk> entry = this.playableChunksByStart.floorEntry(Math.max(0, tick));
        return entry == null ? this.playableChunksByStart.firstEntry().getValue() : entry.getValue();
    }

    /**
     * Replay server thread: the chunks the recording has anywhere in this world and {@code skip} doesn't know, as they
     * were around {@code tick}; the {@code limit} nearest to {@code center}.
     */
    public it.unimi.dsi.fastutil.longs.Long2ObjectMap<ClientboundLevelChunkWithLightPacket> recordedChunks(ResourceKey<Level> dimension, int tick,
            ChunkPos center, java.util.function.LongPredicate skip, int limit) {
        RecordedTerrain terrain = this.findRecordedTerrain().join();
        PlayableChunk recording = this.recordingAt(tick);
        it.unimi.dsi.fastutil.longs.LongArrayList places = new it.unimi.dsi.fastutil.longs.LongArrayList();
        for (long pos : terrain.places(recording.segment, dimension)) if (!skip.test(pos)) places.add(pos);
        places.sort((a, b) -> Double.compare(Math.hypot(ChunkPos.getX(a) - center.x(), ChunkPos.getZ(a) - center.z()),
            Math.hypot(ChunkPos.getX(b) - center.x(), ChunkPos.getZ(b) - center.z())));
        if (places.size() > limit) places.size(limit);
        // In the order of the cache, its files are read one after another
        it.unimi.dsi.fastutil.ints.IntArrayList indices = new it.unimi.dsi.fastutil.ints.IntArrayList();
        for (long pos : places) indices.add(terrain.at(recording.segment, dimension, pos, tick));
        indices.sort(null);
        var found = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<ClientboundLevelChunkWithLightPacket>();
        for (int index : indices) {
            ClientboundLevelChunkWithLightPacket packet = recording.chunkCache.getOrLoad(index, this.registryAccess(), this.gamePacketCodec);
            if (packet != null) found.put(ChunkPos.pack(packet.getX(), packet.getZ()), packet);
        }
        return found;
    }

    /**
     * Replay server thread: terrain around a place that the recording has at some other time but didn't have loaded
     * until now. A take can go there; without this its character would walk over nothing.
     */
    public void showRecordedTerrain(ServerLevel level, ChunkPos center, int radius, int limit) {
        if (level != this.gamePacketHandler.level()) return;
        var sendable = (com.moulberry.flashback.ext.ServerLevelExt) level;
        RecordedTerrain terrain = null;
        PlayableChunk recording = this.recordingAt(this.currentTick);
        int shown = 0;
        for (int ring = 0; ring <= radius; ring++) {
            for (int x = -ring; x <= ring; x++) {
                for (int z = -ring; z <= ring; z++) {
                    if (Math.max(Math.abs(x), Math.abs(z)) != ring) continue;
                    long pos = ChunkPos.pack(center.x() + x, center.z() + z);
                    if (sendable.flashback$shouldSendChunk(pos)) continue;
                    if (terrain == null) {
                        var finding = this.findRecordedTerrain();
                        if (Flashback.EXPORT_JOB == null && !finding.isDone()) return;
                        terrain = finding.join();
                    }
                    int index = terrain.at(recording.segment, level.dimension(), pos, this.currentTick);
                    ClientboundLevelChunkWithLightPacket packet = index < 0 ? null
                        : recording.chunkCache.getOrLoad(index, this.registryAccess(), this.gamePacketCodec);
                    if (packet == null) continue;
                    packet.handle(this.gamePacketHandler);
                    if (level.getChunk(packet.getX(), packet.getZ()) instanceof LevelChunkExt ext) {
                        ext.flashback$setCachedChunkId(recording.uniqueCachedChunkId(index));
                    }
                    if (++shown >= limit) return;
                }
            }
        }
    }

    private static boolean doesCachedChunkIdMatch(LevelChunk chunk, int chunkId) {
        if (chunk instanceof LevelChunkExt ext) {
            return ext.flashback$getCachedChunkId() == chunkId;
        }
        return false;
    }

    public static final TicketType ENTITY_LOAD_TICKET = new TicketType(20L, TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION);

    @Override
    public void loadLevel() {
        super.loadLevel();

        for (ServerLevel level : this.levels.values()) {
            level.noSave = true;
        }
    }

    public void closeLevel(ServerLevel serverLevel) {
        if (serverLevel == null) {
            return;
        }
        this.clearLevel(serverLevel);
        this.forgetMapViewers(serverLevel);
        ServerLevelEvents.UNLOAD.invoker().onLevelUnload(this, serverLevel);
        try {
            serverLevel.close();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * A map remembers every player it was sent to, and through them the whole world they were in. In a replay the game
     * never takes them off that list again (see MixinMapItemSavedData), so a level that is closed has to: with a map on
     * a wall all of its terrain stayed in memory, for each time the dimension changed.
     */
    private void forgetMapViewers(ServerLevel closing) {
        for (java.util.Optional<net.minecraft.world.level.saveddata.SavedData> data :
                ((com.moulberry.flashback.mixin.playback.AccessorSavedDataStorage) this.getDataStorage()).flashback$getCache().values()) {
            if (data.isPresent() && data.get() instanceof net.minecraft.world.level.saveddata.maps.MapItemSavedData) {
                var map = (com.moulberry.flashback.mixin.playback.AccessorMapItemSavedData) data.get();
                map.flashback$getCarriedBy().removeIf(viewer -> viewer.player.isRemoved() || viewer.player.level() == closing);
                map.flashback$getCarriedByPlayers().keySet().removeIf(player -> player.isRemoved() || player.level() == closing);
            }
        }
    }

    public void clearLevel(ServerLevel serverLevel) {
        if (serverLevel == null) {
            return;
        }
        for (ServerPlayer player : new ArrayList<>(serverLevel.players())) {
            if (player instanceof ReplayPlayer replayPlayer) {
                replayPlayer.lastFirstPersonDataUUID = null;
                continue;
            }
            player.discard();
        }
        List<Entity> entities = new ArrayList<>();
        for (Entity entity : serverLevel.getAllEntities()) {
            if (entity instanceof ServerPlayer) {
                continue;
            }
            entities.add(entity);
        }
        for (Entity entity : entities) {
            if (entity != null) {
                entity.discard();
            }
        }

        for (ServerPlayer player : serverLevel.players()) {
            if (player instanceof ReplayPlayer replayPlayer) {
                ServerPlayNetworking.send(replayPlayer, FlashbackClearEntities.INSTANCE);
            }
        }
    }

    public EditorState getEditorState() {
        if (Flashback.isExporting()) {
            return Flashback.EXPORT_JOB.getSettings().editorState();
        }
        return EditorStateManager.get(this.metadata.replayIdentifier);
    }

    @Override
    public boolean isReady() {
        return super.isReady() && this.initializedWithSnapshot;
    }

    @Override
    public void tickServer(BooleanSupplier booleanSupplier) {
        this.tickRightAway = false;
        if (!this.initializedWithSnapshot) {
            this.initializedWithSnapshot = true;

            // Play initial snapshot
            ReplayReader replayReader = this.useChunk(this.playableChunksByStart.get(0));
            replayReader.handleSnapshot(this);
            this.gamePacketHandler.flushPendingEntities();
            this.updateRtc();
        }

        if (this.recipesLeftOut && Flashback.EXPORT_JOB == null) {
            this.reloadResources(this.getPackRepository().getSelectedIds());
        }

        EditorState editorState = this.getEditorState();

        this.lastReplayTick = this.targetTick;
        this.keepClockNear();
        this.lastTickTimeNanos = this.nextTickTimeNanos - this.tickRateManager().nanosecondsPerTick();

        // Update list of replay viewers
        this.replayViewers.clear();
        this.hasNonSpectatorReplayViewer = false;

        for (ServerPlayer player : this.getPlayerList().getPlayers()) {
            if (player instanceof ReplayPlayer replayPlayer) {
                if (replayPlayer.isShiftKeyDown()) {
                    replayPlayer.spectatingUuid = null;
                    replayPlayer.spectatingUuidTickCount = 0;
                    replayPlayer.forceRespectateTickCount = 0;
                } else {
                    Entity cameraEntity = replayPlayer.getCamera();
                    if (cameraEntity != null && cameraEntity != replayPlayer) {
                        replayPlayer.spectatingUuid = cameraEntity.getUUID();
                        replayPlayer.spectatingUuidTickCount = 20;
                    } else if (replayPlayer.spectatingUuidTickCount > 0) {
                        replayPlayer.spectatingUuidTickCount -= 1;
                    } else {
                        replayPlayer.spectatingUuid = null;
                    }
                }
                if (!replayPlayer.isSpectator()) {
                    this.hasNonSpectatorReplayViewer = true;
                }
                this.replayViewers.add(replayPlayer);
            }
        }

        // Pause replay if game is paused (by opening the ESC pause menu for example)
        boolean waitingForWorld = false;
        if (!this.replayPaused && this.isPaused()) {
            if (this.loadingNextRecordingTicks > 0 && !(Minecraft.getInstance().gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen)) {
                // The game only stands still for the loading screens of the next recording of the project:
                // playback goes on by itself when its world is there
                waitingForWorld = true;
            } else {
                this.replayPaused = true;
            }
        }
        if (this.loadingNextRecordingTicks > 0) {
            this.loadingNextRecordingTicks -= 1;
        }

        boolean viewerAway = this.isViewerAway();
        if (!viewerAway) {
            com.moulberry.flashback.overdub.OverdubGhosts.drive(this);
        }

        // Update current tick
        boolean normalPlayback = false;
        boolean quietly = false;
        this.finishThisTick |= this.sendFinishedServerTick.getAndSet(false);
        if (viewerAway) {
            // Stays where it is, a jump waits too
        } else if (this.jumpToTick >= 0) {
            this.targetTick = this.jumpToTick;
            this.jumpToTick = -1;
            quietly = this.quietJump;
            this.quietJump = false;
            // Any jump leaves the empty room between two pieces, unless it was a jump into one
            if (this.pendingGapTick == this.targetTick && this.gaps.at(this.targetTick) > 0) {
                this.gapElapsed = this.pendingGapElapsed;
                this.gapTick = this.targetTick;
            } else {
                this.gapTick = -1;
            }
            this.pendingGapTick = -1;
        } else if (waitingForWorld) {
            // Stays where it is
        } else if (!this.replayPaused && this.gapTick >= 0) {
            // Empty room between two pieces: nothing moves until it is over
            this.gapElapsed += 1;
            // A take that is being played over the recording has no such room: it goes straight on
            if (this.gapElapsed >= this.gaps.at(this.gapTick) || com.moulberry.flashback.overdub.OverdubSession.isBusy()) {
                int next = this.gapTick;
                this.gapTick = -1;
                if (next == this.targetTick + 1) {
                    this.targetTick = next;
                    normalPlayback = true;
                } else if (next <= this.getTotalReplayTicks()) {
                    this.targetTick = next;
                }
            }
        } else if (!this.replayPaused && this.targetTick < this.getTotalReplayTicks() && Flashback.EXPORT_JOB == null
                && !com.moulberry.flashback.overdub.OverdubSession.isBusy()
                && this.gaps.at(this.cuts.skip(this.targetTick + 1)) > 0) {
            // The next piece was moved away from this one: first the empty room in between
            this.gapTick = this.cuts.skip(this.targetTick + 1);
            this.gapElapsed = 0;
        } else if (!this.replayPaused && this.targetTick < this.getTotalReplayTicks()) {
            int next = this.cuts.skip(this.targetTick + 1);
            if (next == this.targetTick + 1) {
                // Normal playback
                this.targetTick += 1;
                normalPlayback = true;
            } else if (next > this.getTotalReplayTicks()) {
                // The rest of the timeline is trimmed away: the film ends here
                this.replayPaused = true;
            } else {
                // Over what is trimmed away, like a click further on the timeline
                this.targetTick = next;
            }
        } else if (this.targetTick >= this.getTotalReplayTicks() && this.currentTick >= this.getTotalReplayTicks()) {
            // Pause when reaching end of replay
            this.replayPaused = true;
        }

        ServerTickRateManager tickRateManager = this.tickRateManager();
        ((ServerTickRateManagerExt)tickRateManager).flashback$setSuppressClientUpdates(true);
        this.moveToTarget(booleanSupplier, normalPlayback, quietly);
        // Sampling the others before a take: as many steps as fit in this tick, so it takes what the computer needs
        long sampleUntil = System.nanoTime() + com.moulberry.flashback.overdub.OverdubGhosts.SAMPLE_BUDGET_NANOS;
        while (!this.isViewerAway() && com.moulberry.flashback.overdub.OverdubGhosts.keepSampling(this) && System.nanoTime() < sampleUntil) {
            com.moulberry.flashback.overdub.OverdubGhosts.drive(this);
            this.finishThisTick |= this.sendFinishedServerTick.getAndSet(false);
            if (this.jumpToTick < 0) break;
            this.targetTick = this.jumpToTick;
            this.jumpToTick = -1;
            this.moveToTarget(booleanSupplier, false, false);
        }
        ((ServerTickRateManagerExt)tickRateManager).flashback$setSuppressClientUpdates(false);

        if (this.forceApplyKeyframes.compareAndSet(true, false)) {
            ((MinecraftExt)Minecraft.getInstance()).flashback$applyKeyframes();
            this.keyframesWhenThere = this.isOnTheWay() ? KEYFRAMES_WHEN_THERE : 0;
        } else if (this.keyframesWhenThere > 0 && !this.isOnTheWay()) {
            this.keyframesWhenThere -= 1;
            ((MinecraftExt)Minecraft.getInstance()).flashback$applyKeyframes();
        }

        this.tryFollowLocalPlayer();
        com.moulberry.flashback.visuals.SpectateCamera.updateFromServer(this.replayViewers);

        // Update first person data
        for (ReplayPlayer replayViewer : this.replayViewers) {
            // Ensure replay viewers are still spectating
            if (replayViewer.spectatingUuid != null) {
                Entity camera = replayViewer.getCamera();
                if (replayViewer.forceRespectateTickCount > 0 || camera == null || camera == replayViewer || camera.isRemoved()) {
                    Entity targetEntity = replayViewer.level().getEntity(replayViewer.spectatingUuid);
                    if (targetEntity != null && !targetEntity.isRemoved()) {
                        replayViewer.setCamera(null);
                        replayViewer.setCamera(targetEntity);
                        replayViewer.spectatingUuid = targetEntity.getUUID();

                        if (replayViewer.forceRespectateTickCount == 0) {
                            replayViewer.forceRespectateTickCount = 5;
                        }
                    }
                }
            }
            if (replayViewer.forceRespectateTickCount > 0) {
                replayViewer.forceRespectateTickCount -= 1;
            }

            Entity camera = replayViewer.getCamera();
            if (camera != replayViewer && camera instanceof Player playerCamera) {
                Inventory inventory = playerCamera.getInventory();
                if (!Objects.equals(replayViewer.lastFirstPersonDataUUID, playerCamera.getUUID())) {
                    replayViewer.lastFirstPersonDataUUID = playerCamera.getUUID();

                    replayViewer.lastFirstPersonExperienceProgress = playerCamera.experienceProgress;
                    replayViewer.lastFirstPersonTotalExperience = playerCamera.totalExperience;
                    replayViewer.lastFirstPersonExperienceLevel = playerCamera.experienceLevel;
                    ServerPlayNetworking.send(replayViewer, new FlashbackRemoteExperience(playerCamera.getId(), playerCamera.experienceProgress,
                        playerCamera.totalExperience, playerCamera.experienceLevel));

                    FoodData foodData = playerCamera.getFoodData();
                    replayViewer.lastFirstPersonFoodLevel = foodData.getFoodLevel();
                    replayViewer.lastFirstPersonSaturationLevel = foodData.getSaturationLevel();
                    ServerPlayNetworking.send(replayViewer, new FlashbackRemoteFoodData(playerCamera.getId(), foodData.getFoodLevel(), foodData.getSaturationLevel()));

                    replayViewer.lastFirstPersonSelectedSlot = inventory.getSelectedSlot();
                    ServerPlayNetworking.send(replayViewer, new FlashbackRemoteSelectHotbarSlot(playerCamera.getId(), inventory.getSelectedSlot()));

                    for (int i = 0; i < 9; i++) {
                        ItemStack hotbarItem = inventory.getItem(i);
                        replayViewer.lastFirstPersonHotbarItems[i] = hotbarItem.copy();
                        ServerPlayNetworking.send(replayViewer, new FlashbackRemoteSetSlot(playerCamera.getId(), i, hotbarItem.copy()));
                    }
                } else {
                    if (replayViewer.lastFirstPersonExperienceProgress != playerCamera.experienceProgress ||
                            replayViewer.lastFirstPersonTotalExperience != playerCamera.totalExperience ||
                            replayViewer.lastFirstPersonExperienceLevel != playerCamera.experienceLevel) {
                        replayViewer.lastFirstPersonExperienceProgress = playerCamera.experienceProgress;
                        replayViewer.lastFirstPersonTotalExperience = playerCamera.totalExperience;
                        replayViewer.lastFirstPersonExperienceLevel = playerCamera.experienceLevel;
                        ServerPlayNetworking.send(replayViewer, new FlashbackRemoteExperience(playerCamera.getId(), playerCamera.experienceProgress,
                            playerCamera.totalExperience, playerCamera.experienceLevel));
                    }

                    FoodData foodData = playerCamera.getFoodData();
                    if (replayViewer.lastFirstPersonFoodLevel != foodData.getFoodLevel() || replayViewer.lastFirstPersonSaturationLevel != foodData.getSaturationLevel()) {
                        replayViewer.lastFirstPersonFoodLevel = foodData.getFoodLevel();
                        replayViewer.lastFirstPersonSaturationLevel = foodData.getSaturationLevel();
                        ServerPlayNetworking.send(replayViewer, new FlashbackRemoteFoodData(playerCamera.getId(), foodData.getFoodLevel(), foodData.getSaturationLevel()));
                    }

                    if (replayViewer.lastFirstPersonSelectedSlot != inventory.getSelectedSlot()) {
                        replayViewer.lastFirstPersonSelectedSlot = inventory.getSelectedSlot();
                        ServerPlayNetworking.send(replayViewer, new FlashbackRemoteSelectHotbarSlot(playerCamera.getId(), inventory.getSelectedSlot()));
                    }

                    for (int i = 0; i < 9; i++) {
                        ItemStack hotbarItem = inventory.getItem(i);
                        if (!ItemStack.matches(replayViewer.lastFirstPersonHotbarItems[i], hotbarItem)) {
                            replayViewer.lastFirstPersonHotbarItems[i] = hotbarItem.copy();
                            ServerPlayNetworking.send(replayViewer, new FlashbackRemoteSetSlot(playerCamera.getId(), i, hotbarItem.copy()));
                        }
                    }
                }
            } else {
                replayViewer.lastFirstPersonDataUUID = null;
            }
        }

        tickResourcePacks(editorState);
        this.overdubPlayback.sendAnimationUpdates();

        if (!this.holdFinishedServerTick && this.finishThisTick) {
            this.finishThisTick = false;
            for (ReplayPlayer replayViewer : this.replayViewers) {
                ServerPlayNetworking.send(replayViewer, FinishedServerTick.INSTANCE);
            }
            if (this.replayViewers.isEmpty() && Flashback.EXPORT_JOB != null) {
                Flashback.EXPORT_JOB.onFinishedServerTick();
            }
        } else if (Flashback.EXPORT_JOB == null && !this.fastForwarding && !this.replayViewers.isEmpty()) {
            ReplayPlayer replayViewer = this.replayViewers.get(0);
            LiveCuts.sent(replayViewer, this.currentTick);
            ServerPlayNetworking.send(replayViewer, FinishedServerTick.INSTANCE);
        }
    }

    private void moveToTarget(BooleanSupplier booleanSupplier, boolean normalPlayback, boolean quietly) {
        if ((Flashback.EXPORT_JOB != null && !quietly) || this.targetTick == this.currentTick || normalPlayback || this.isFrozen) {
            this.runUpdates(booleanSupplier);
        } else {
            int realTargetTick = this.targetTick;

            if (this.targetTick < this.currentTick) {
                int minTick = this.playableChunksByStart.floorKey(this.targetTick) + 1;
                this.targetTick = Math.max(minTick, realTargetTick - 20);
            } else {
                this.targetTick = Math.max(this.currentTick+1, realTargetTick - 20);
            }

            if (this.targetTick >= realTargetTick) {
                this.targetTick = realTargetTick;
                this.runUpdates(booleanSupplier);
            } else {
                this.jumping = true;
                try {
                    while (this.targetTick <= realTargetTick) {
                        this.fastForwarding = this.targetTick < realTargetTick;
                        this.holdFinishedServerTick = this.fastForwarding;

                        this.runUpdates(booleanSupplier);

                        if (this.targetTick == realTargetTick) {
                            break;
                        } else {
                            this.targetTick += 1;
                        }
                    }
                } finally {
                    this.jumping = false;
                    this.fastForwarding = false;
                    this.holdFinishedServerTick = false;
                }
            }
        }
    }

    private java.util.Set<com.moulberry.flashback.packs.ProjectPacks.Sent> projectPacks() {
        if (this.projectPacks == null) {
            this.projectPacks = java.util.Set.of();
            if (this.playbackSources.size() > 1) {
                long started = System.nanoTime();
                // The same recording can be on the timeline many times
                Map<String, Path> chunks = new java.util.LinkedHashMap<>();
                for (Map.Entry<Integer, PlayableChunk> entry : this.playableChunksByStart.entrySet()) {
                    PlayableChunk chunk = entry.getValue();
                    // Looking through what is trimmed away would take long, and nobody sees its packs
                    if (this.cuts.skip(entry.getKey()) > entry.getKey() + chunk.chunkMeta.duration) continue;
                    chunks.putIfAbsent(this.playbackSources.get(chunk.segment).metadata().replayIdentifier + "" + chunk.path, chunk.path);
                }
                var registries = this.registryAccess();
                var gameCodec = this.gamePacketCodec;
                // Each of them is in memory as a whole, so only a few at a time
                try (var few = new java.util.concurrent.ForkJoinPool(4)) {
                    this.projectPacks = few.submit(() -> chunks.values().parallelStream()
                        .map(path -> com.moulberry.flashback.packs.ProjectPacks.in(path, registries, this.configurationPacketCodec, gameCodec))
                        .flatMap(java.util.Set::stream).collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new))).join();
                }
                Flashback.LOGGER.info("Found {} server resource packs in {} parts of the project, took {} ms", this.projectPacks.size(), chunks.size(),
                    (System.nanoTime() - started) / 1_000_000);
            }
        }
        return this.projectPacks;
    }

    /** Those of the other recordings, not required: they are only loaded, not shown. */
    private List<ClientboundResourcePackPushPacket> otherPacks() {
        List<ClientboundResourcePackPushPacket> packets = new ArrayList<>();
        for (var pack : projectPacks()) {
            if (!new RemotePack(pack.id(), pack.url(), pack.hash()).equals(this.remotePacks.get(pack.id()))) {
                packets.add(new ClientboundResourcePackPushPacket(pack.id(), pack.url(), pack.hash(), false, Optional.empty()));
            }
        }
        return packets;
    }

    private void tickResourcePacks(EditorState editorState) {
        if (this.packsSwitchedOff != editorState.replayVisuals.disableServerResourcePack) {
            this.packsSwitchedOff = editorState.replayVisuals.disableServerResourcePack;
            if (this.packsSwitchedOff) {
                this.oldRemotePacks.clear();
                this.getPlayerList().broadcastAll(new ClientboundResourcePackPopPacket(Optional.of(com.moulberry.flashback.packs.ReplayPacks.UNLOAD)));
            } else {
                otherPacks().forEach(this.getPlayerList()::broadcastAll);
            }
        }
        if (this.remotePacks.isEmpty() || editorState.replayVisuals.disableServerResourcePack) {
            if (!this.oldRemotePacks.isEmpty()) {
                this.oldRemotePacks.clear();
                this.getPlayerList().broadcastAll(new ClientboundResourcePackPopPacket(Optional.empty()));
            }
        } else {
            for (Map.Entry<UUID, RemotePack> entry : this.remotePacks.entrySet()) {
                RemotePack remotePack = entry.getValue();
                RemotePack oldRemotePack = this.oldRemotePacks.get(entry.getKey());
                if (oldRemotePack == null) {
                    this.getPlayerList().broadcastAll(new ClientboundResourcePackPushPacket(remotePack.id, remotePack.url, remotePack.hash,
                        true, Optional.empty()));
                } else if (!oldRemotePack.equals(remotePack)) {
                    this.getPlayerList().broadcastAll(new ClientboundResourcePackPopPacket(Optional.of(remotePack.id)));
                    this.getPlayerList().broadcastAll(new ClientboundResourcePackPushPacket(remotePack.id, remotePack.url, remotePack.hash,
                        true, Optional.empty()));
                }
                this.oldRemotePacks.put(entry.getKey(), remotePack);
            }
            this.oldRemotePacks.keySet().removeIf(uuid -> {
                if (!this.remotePacks.containsKey(uuid)) {
                    this.getPlayerList().broadcastAll(new ClientboundResourcePackPopPacket(Optional.of(uuid)));
                    return true;
                } else {
                    return false;
                }
            });
        }
        this.hasServerResourcePack = !this.remotePacks.isEmpty() || this.projectPacks != null && !this.projectPacks.isEmpty();
    }

    private void runUpdates(BooleanSupplier booleanSupplier) {
        this.desiredTickRate = 20.0f;
        this.desiredFrozen = false;
        this.getEditorState().applyKeyframes(new ReplayServerKeyframeHandler(this), this.targetTick);

        if (this.desiredFrozen && this.frozenDelay < 0) {
            if (this.desiredFrozenDelay <= 0) {
                this.frozenDelay = 1;
            } else if (this.desiredFrozenDelay <= 5) {
                this.frozenDelay = 2;
            } else {
                this.frozenDelay = 3;
            }
        }

        float tickRate = this.desiredTickRate;
        if (Flashback.EXPORT_JOB == null) {
            tickRate *= this.desiredTickRateManual / 20f;
        }

        if (this.desiredFrozen) {
            if (this.frozenDelay > 0) {
                this.frozenDelay -= 1;
            }
            if (this.frozenDelay == 0) {
                this.isFrozen = true;
            }
        } else {
            this.frozenDelay = -1;
            this.isFrozen = false;
        }

        // Update tick rate & frozen state
        ServerTickRateManager tickRateManager = this.tickRateManager();
        if (tickRateManager.tickrate() != tickRate) {
            tickRateManager.setTickRate(tickRate);
        }
        if (tickRateManager.isFrozen() != isFrozen) {
            tickRateManager.setFrozen(isFrozen);
        }

        boolean tickChanged = this.targetTick != this.currentTick;

        // Built since the last tick, in the world as it was shown then
        this.buildEdits.adopt(this.currentTick);

        // Live: what goes and what comes in this tick reaches the client together, at the end of it
        if (Flashback.EXPORT_JOB == null) {
            for (ReplayPlayer replayViewer : this.replayViewers) {
                if (replayViewer.connection != null) replayViewer.connection.suspendFlushing();
            }
        }

        // Always take the previous overlay off before reading the original stream. Otherwise an original packet
        // could record a block or entity of a take as its baseline.
        this.overdubPlayback.beforeReplayActions();

        if (this.isFrozen && this.targetTick >= this.currentTick) {
            tickChanged = false;
        } else {
            this.handleActions();
        }

        this.buildLayer.update(this.currentTick);
        this.overdubPlayback.apply(this.currentTick);
        // Last, on top of wherever the recording put everybody: characters a take hit stand off their place
        this.overdubPlayback.applyReactions();
        com.moulberry.flashback.overdub.OverdubGhosts.afterReplayTick(this, this.currentTick);

        this.removeOldLightning();

        // Add tickets for keeping entities loaded
        for (ServerLevel level : this.getAllLevels()) {
            // Once for a chunk is enough, most entities stand together in a few of them
            LongOpenHashSet held = new LongOpenHashSet();
            for (Entity entity : level.getAllEntities()) {
                ChunkPos chunkPos = ChunkPos.containing(entity.blockPosition());
                if (held.add(ChunkPos.pack(chunkPos.x(), chunkPos.z()))) {
                    level.getChunkSource().addTicketWithRadius(ENTITY_LOAD_TICKET, chunkPos, 3);
                }
            }
        }

        // Whoever is in the shot of this tick goes to the client in this tick, not in the next one
        boolean viewerLed = false;
        if (tickChanged && !this.fastForwarding) {
            viewerLed = ViewerLead.apply(this, this.getEditorState(), this.targetTick);
        }

        // Tick underlying server
        this.buildEdits.setTicking(true, this.hasNonSpectatorReplayViewer);
        try {
            super.tickServer(booleanSupplier);
        } finally {
            this.buildEdits.setTicking(false, false);
            // The game itself doesn't get to it when it stands still
            for (ReplayPlayer replayViewer : this.replayViewers) {
                if (replayViewer.connection != null) replayViewer.connection.resumeFlushing();
            }
        }

        if (!this.fastForwarding && (Flashback.EXPORT_JOB != null || viewerLed || this.replayPaused)) {
            this.trackEntities();
        }

        // Blocks built during this tick go onto the timeline
        this.buildEdits.adopt(this.currentTick);

        // Teleport entities
        if (!this.isFrozen && !this.needsPositionUpdate.isEmpty()) {
            for (Map.Entry<ResourceKey<Level>, IntSet> entry : this.needsPositionUpdate.entrySet()) {
                ResourceKey<Level> dimension = entry.getKey();
                IntSet entities = entry.getValue();

                ServerLevel level = this.getLevel(dimension);
                if (level != null) {
                    Int2ObjectMap<ChunkMap.TrackedEntity> entityMap = level.getChunkSource().chunkMap.entityMap;

                    IntIterator iterator = entities.intIterator();
                    while (iterator.hasNext()) {
                        int entityId = iterator.nextInt();

                        ChunkMap.TrackedEntity trackedEntity = entityMap.get(entityId);
                        if (trackedEntity == null) {
                            continue;
                        }

                        ServerEntity serverEntity = trackedEntity.serverEntity;

                        Vec3 trackingPosition = serverEntity.entity.trackingPosition();

                        byte quantizedYRot = (byte) Mth.floor(serverEntity.entity.getYRot() * 256.0F / 360.0F);
                        byte quantizedXRot = (byte) Mth.floor(serverEntity.entity.getXRot() * 256.0F / 360.0F);

                        if (!serverEntity.entity.isPassenger() && !serverEntity.positionCodec.getBase().equals(trackingPosition)) {
                            trackedEntity.sendToTrackingPlayers(new ClientboundEntityPositionSyncPacket(serverEntity.entity.getId(),
                                    PositionMoveRotation.of(serverEntity.entity), serverEntity.wasOnGround));
                            serverEntity.positionCodec.setBase(trackingPosition);
                            serverEntity.lastSentYRot = quantizedYRot;
                            serverEntity.lastSentXRot = quantizedXRot;
                        } else if (quantizedYRot != serverEntity.lastSentYRot || quantizedXRot != serverEntity.lastSentXRot) {
                            trackedEntity.sendToTrackingPlayers(new ClientboundMoveEntityPacket.Rot(entityId, quantizedYRot, quantizedXRot, serverEntity.wasOnGround));
                            serverEntity.lastSentYRot = quantizedYRot;
                            serverEntity.lastSentXRot = quantizedXRot;
                        }
                    }
                }
            }
            this.needsPositionUpdate.clear();
        }

        if (Flashback.EXPORT_JOB == null) {
            if (this.processedSnapshot) {
                this.processedSnapshot = false;

                for (ReplayPlayer replayViewer : this.replayViewers) {
                    replayViewer.connection.chunkSender.sendNextChunks(replayViewer);
                    ServerPlayNetworking.send(replayViewer, FlashbackInstantlyLerp.INSTANCE);
                    ServerPlayNetworking.send(replayViewer, FlashbackClearParticles.INSTANCE);
                }
                for (ServerLevel level : this.getAllLevels()) {
                    for (ServerPlayer player : level.players()) {
                        if (player instanceof ReplayPlayer) {
                            // Called twice, first one will update the chunk tracking & second one will update the entity tracking
                            level.getChunkSource().move(player);
                            level.getChunkSource().move(player);
                        }
                    }
                }
            }

            if (this.replayPaused) {
                if (tickChanged) {
                    if (tickRateManager.isFrozen()) {
                        tickRateManager.setFrozen(false);
                    }
                    ((ServerTickRateManagerExt)tickRateManager).flashback$setSuppressClientUpdates(false);
                    for (ReplayPlayer replayViewer : this.replayViewers) {
                        ServerPlayNetworking.send(replayViewer, FlashbackForceClientTick.INSTANCE);
                    }
                    tickRateManager.setFrozen(true);
                    ((ServerTickRateManagerExt)tickRateManager).flashback$setSuppressClientUpdates(true);
                } else if (!tickRateManager.isFrozen()) {
                    tickRateManager.setFrozen(true);
                }
            } else if (tickRateManager.isFrozen() != isFrozen) {
                tickRateManager.setFrozen(isFrozen);
            }
        } else if (!tickRateManager.isFrozen()) {
            tickRateManager.setFrozen(true);
        }
    }

    /**
     * The game looks for the entities a viewer can see only when the viewer moves, and leaves out those in a chunk that
     * is still to be sent. After a jump the camera arrives before the chunks do and then may stand still: the characters
     * came only when it moved again, some frames into the shot. The chunks of this tick have been sent by now.
     */
    private void trackEntities() {
        for (ReplayPlayer viewer : this.replayViewers) {
            if (!viewer.isRemoved()) {
                viewer.level().getChunkSource().move(viewer);
            }
        }
    }

    // Entity id of each lightning bolt of the recording and the tick it is first seen in
    private final Map<Integer, Integer> lightning = new java.util.concurrent.ConcurrentHashMap<>();

    void lightningStruck(int entityId) {
        this.lightning.put(entityId, this.currentTick + 1);
    }

    /** How long ago the bolt struck at this tick, 0 when it isn't one of the recording. */
    public int lightningAge(int entityId, int tick) {
        return Math.max(0, tick - this.lightning.getOrDefault(entityId, tick));
    }

    /**
     * Bolts go out by themselves in the game, a recording needn't say when. Entities don't age here, so without this one
     * from long before would strike again for a viewer who comes near it later.
     */
    private void removeOldLightning() {
        if (this.lightning.isEmpty()) return;
        this.lightning.entrySet().removeIf(bolt -> {
            int age = this.currentTick - bolt.getValue();
            if (age >= -1 && age <= LIGHTNING_TICKS) return false;
            for (ServerLevel level : this.getAllLevels()) {
                if (level.getEntity(bolt.getKey()) instanceof net.minecraft.world.entity.LightningBolt entity) entity.discard();
            }
            return true;
        });
    }

    private static final int LIGHTNING_TICKS = 40;

    private void handleActions() {
        int timelineTarget = Math.max(0, Math.min(this.getTotalReplayTicks(), this.targetTick));
        this.targetTick = Math.min(timelineTarget, this.totalTicks);
        this.currentTick = Math.min(this.currentTick, this.totalTicks);
        try {
            this.handleOriginalActions();
        } finally {
            // The original stream ends here, but an overdub can extend the editor timeline.
            if (this.currentTick >= this.totalTicks && timelineTarget > this.totalTicks) {
                this.currentTick = timelineTarget;
            }
            // Unless the stream stopped early, it was the target of the whole timeline that was reached
            if (this.targetTick >= Math.min(timelineTarget, this.totalTicks)) {
                this.targetTick = timelineTarget;
            }
        }
    }

    private void handleOriginalActions() {
        this.targetTick = Math.max(0, Math.min(this.totalTicks, this.targetTick));

        if (this.targetTick == this.currentTick) {
            return;
        }

        Map.Entry<Integer, PlayableChunk> oldEntry = this.playableChunksByStart.floorEntry(this.currentTick);

        int duration;
        if (oldEntry != null) {
            duration = oldEntry.getValue().chunkMeta.duration;
        } else {
            duration = Recorder.CHUNK_LENGTH_SECONDS * 20;
        }
        duration = Math.max(60 * 20, duration);

        boolean shouldJump = this.targetTick < this.currentTick;
        if (this.targetTick > this.currentTick + duration) {
            if (oldEntry != null) {
                Map.Entry<Integer, PlayableChunk> targetEntry = this.playableChunksByStart.floorEntry(this.targetTick);
                shouldJump |= oldEntry.getValue() != targetEntry.getValue();
            } else {
                shouldJump = true;
            }
        }

        if (shouldJump) {
            Map.Entry<Integer, PlayableChunk> entry = this.playableChunksByStart.floorEntry(this.targetTick);
            this.playSnapshot(entry.getValue());
            this.currentTick = entry.getKey();
            this.snapshotPlayedAtTick = this.currentTick;
        }

        Map.Entry<Integer, PlayableChunk> entry = this.playableChunksByStart.floorEntry(this.currentTick);
        if (entry == null) {
            return;
        }

        this.currentReplayReader = this.useChunk(entry.getValue());
        if (this.currentReplayReader.isAtStart() && this.currentTick != entry.getKey()) {
            String message = "Replay reader is at wrong position. Should be at start (" + entry.getKey() + ") but instead is at " + this.currentTick;
            Flashback.LOGGER.error(message);
            this.stopWithReason(Component.literal(message));
            return;
        }
        if (this.currentTick == entry.getKey()) {
            this.currentReplayReader.resetToStart();

            if (this.snapshotPlayedAtTick != this.currentTick && entry.getValue().chunkMeta.forcePlaySnapshot) {
                this.playSnapshot(entry.getValue());
                this.snapshotPlayedAtTick = this.currentTick;
            }
        }
        if (this.targetTick != this.currentTick) {
            this.snapshotPlayedAtTick = -1;
        }

        EditorState editorState = getEditorState();
        long stamp = editorState.acquireRead();
        try {
            EditorScene scene = editorState.getCurrentScene(stamp);
            Map<Integer, Keyframe> blockOverrideKeyframes = null;

            for (KeyframeTrack keyframeTrack : scene.keyframeTracks) {
                if (keyframeTrack.enabled && keyframeTrack.keyframeType == BlockOverrideKeyframeType.INSTANCE) {
                    blockOverrideKeyframes = keyframeTrack.keyframesByTick;
                    break;
                }
            }

            if (blockOverrideKeyframes == null) {
                editorState.release(stamp);
                stamp = 0L;
            }

            int lastActualTick = this.currentTick;
            while (this.currentTick < this.targetTick) {
                if (lastActualTick != this.currentTick) {
                    if (blockOverrideKeyframes != null) {
                        applyBlockOverrideKeyframes(blockOverrideKeyframes, lastActualTick);
                    }
                    // Advance game time on the server
                    for (ServerLevel level : this.getAllLevels()) {
                        if (level.getLevelData() instanceof ServerLevelData serverLevelData) {
                            serverLevelData.setGameTime(serverLevelData.getGameTime() + this.currentTick - lastActualTick);
                        }
                    }
                    lastActualTick = this.currentTick;
                }

                if (!this.currentReplayReader.handleNextAction(this)) {
                    Map.Entry<Integer, PlayableChunk> newEntry = this.playableChunksByStart.floorEntry(this.currentTick);
                    if (newEntry.getValue() == entry.getValue()) {
                        this.targetTick = this.currentTick;
                        this.replayPaused = true;
                        return;
                    }
                    entry = newEntry;

                    if (newEntry.getKey() != this.currentTick) {
                        Flashback.LOGGER.error("Error processing replay: ran out of entries before expected end of PlayableChunk");
                        Flashback.LOGGER.error("Current tick: {}", this.currentTick);
                        Flashback.LOGGER.error("New entry start: {}", newEntry.getKey());
                        this.stopWithReason(Component.literal("Error processing replay: ran out of entries before expected end of PlayableChunk"));
                        return;
                    }

                    this.currentReplayReader = this.useChunk(entry.getValue());
                    this.currentReplayReader.resetToStart();

                    if (entry.getValue().chunkMeta.forcePlaySnapshot) {
                        this.playSnapshot(entry.getValue());
                    }
                }

                if (entry.getKey() + entry.getValue().chunkMeta.duration < this.currentTick) {
                    Flashback.LOGGER.error("Error processing replay: actual duration of PlayableChunk inconsistent with recorded duration");
                    Flashback.LOGGER.error("Current tick: {}", this.currentTick);
                    Flashback.LOGGER.error("PlayableChunk tick base: {}", entry.getKey());
                    Flashback.LOGGER.error("PlayableChunk duration: {}", entry.getValue().chunkMeta.duration);
                    this.stopWithReason(Component.literal("Error processing replay: actual duration of PlayableChunk inconsistent with recorded duration"));
                    return;
                }
            }

            if (lastActualTick != this.currentTick) {
                if (blockOverrideKeyframes != null) {
                    applyBlockOverrideKeyframes(blockOverrideKeyframes, lastActualTick);
                }
                // Advance game time on the server
                for (ServerLevel level : this.getAllLevels()) {
                    if (level.getLevelData() instanceof ServerLevelData serverLevelData) {
                        serverLevelData.setGameTime(serverLevelData.getGameTime() + this.currentTick - lastActualTick);
                    }
                }
                lastActualTick = this.currentTick;
            }

            if (blockOverrideKeyframes != null) {
                applyBlockOverrideKeyframes(blockOverrideKeyframes, this.currentTick);
            }
        } finally {
            if (stamp != 0) {
                editorState.release(stamp);
            }
        }
    }

    private void playSnapshot(PlayableChunk playableChunk) {
        this.processedSnapshot = true;
        for (ReplayPlayer replayViewer : this.replayViewers) {
            ServerPlayNetworking.send(replayViewer, FlashbackClearBlockCracks.INSTANCE);
        }

        ReplayReader replayReader = this.useChunk(playableChunk);
        boolean changedSegment = playableChunk.segment != this.lastSnapshotSegment;
        this.lastSnapshotSegment = playableChunk.segment;
        if (changedSegment) {
            this.loadingNextRecordingTicks = 200;
            for (ServerLevel level : this.getAllLevels()) {
                ((com.moulberry.flashback.ext.ServerLevelExt) level).flashback$clearSendableChunks();
            }
            this.followAfterSegmentChange = Flashback.EXPORT_JOB == null;
        }

        this.clearDataForPlayingSnapshot();
        this.forceCachedChunks = changedSegment;
        try {
            replayReader.handleSnapshot(this);
        } finally {
            this.forceCachedChunks = false;
        }
        this.gamePacketHandler.flushPendingEntities();
        if (changedSegment) {
            this.forgetOldTerrain();
        }
        this.updateRtc();

        replayReader.resetToStart();
    }

    /**
     * Another recording can be of another world: none of the terrain shown so far may stay around it. Only chunks the
     * new recording doesn't have are dropped. The client would stop drawing one that is dropped and sent again in the
     * same frame, it applies all removals after the additions.
     */
    private void forgetOldTerrain() {
        for (ReplayPlayer replayViewer : this.replayViewers) {
            com.moulberry.flashback.ext.ServerLevelExt level = (com.moulberry.flashback.ext.ServerLevelExt) replayViewer.level();
            replayViewer.getChunkTrackingView().forEach(pos -> {
                if (!level.flashback$shouldSendChunk(pos.pack())) {
                    replayViewer.connection.chunkSender.dropChunk(replayViewer, pos);
                }
            });
        }
    }

    private void applyBlockOverrideKeyframes(Map<Integer, Keyframe> blockOverrideKeyframes, int tick) {
        ServerLevel level = this.gamePacketHandler.level();
        if (level != null) {
            BlockOverrideKeyframe keyframe = (BlockOverrideKeyframe) blockOverrideKeyframes.get(tick);
            if (keyframe != null) {
                BlockPos.MutableBlockPos mutableBlockPos = new BlockPos.MutableBlockPos();
                BlockState emptyState = BlockOverrideKeyframe.EMPTY_STATE;
                for (Long2ObjectMap.Entry<PalettedContainer<BlockState>> chunkEntry : keyframe.blocks.long2ObjectEntrySet()) {
                    long chunkPos = chunkEntry.getLongKey();
                    int chunkX = BlockPos.getX(chunkPos);
                    int chunkY = BlockPos.getY(chunkPos);
                    int chunkZ = BlockPos.getZ(chunkPos);

                    if (chunkY < level.getMinSectionY() || chunkY > level.getMaxSectionY()) {
                        continue;
                    }

                    PalettedContainer<BlockState> container = chunkEntry.getValue();

                    LevelChunk levelChunk = level.getChunk(chunkX, chunkZ);
                    for (int x = 0; x < 16; x++) {
                        for (int y = 0; y < 16; y++) {
                            for (int z = 0; z < 16; z++) {
                                BlockState blockState = container.get(x, y, z);
                                if (blockState == emptyState) continue;

                                mutableBlockPos.set((chunkX << 4) + x, (chunkY << 4) + y, (chunkZ << 4) + z);
                                if (this.buildLayer.recordingSets(level, mutableBlockPos, blockState)) continue;
                                BlockState old = ((LevelChunkExt)levelChunk).flashback$setBlockStateWithoutUpdates(mutableBlockPos, blockState);
                                if (old != null) {
                                    level.sendBlockUpdated(mutableBlockPos, old, blockState, 3);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private void clearDataForPlayingSnapshot() {
        for (ReplayPlayer replayViewer : this.replayViewers) {
            for (UUID uuid : this.bossEvents.keySet()) {
                replayViewer.connection.send(ClientboundBossEventPacket.createRemovePacket(uuid));
            }
        }
        this.bossEvents.clear();
        this.gamePacketHandler.clearDataForPlayingSnapshot();
    }

    private void tryFollowLocalPlayer() {
        if (this.spawnLevel == null) {
            return;
        }

        ServerLevel currentLevel = this.getLevel(this.spawnLevel);
        if (currentLevel == null) {
            return;
        }

        Entity follow = currentLevel.getEntity(this.gamePacketHandler.localPlayerId);
        if (follow == null || (follow.getX() == 0.0 && follow.getY() == 0.0 && follow.getZ() == 0.0)) {
            return;
        }

        for (ReplayPlayer replayViewer : this.getReplayViewers()) {
            boolean shouldFollow = replayViewer.followLocalPlayerNextTick;
            if (this.followLocalPlayerNextTickIfWrongDimension) {
                shouldFollow |= replayViewer.level() != currentLevel;
            }
            if (this.followAfterSegmentChange && replayViewer.distanceToSqr(follow) > 128 * 128) {
                // The next recording plays somewhere else, don't leave the viewer in an empty place
                shouldFollow |= replayViewer.spectatingUuid == null || currentLevel.getEntity(replayViewer.spectatingUuid) == null;
            }
            if (shouldFollow) {
                replayViewer.followLocalPlayerNextTick = false;
                replayViewer.teleportTo(currentLevel, follow.getX(), follow.getY(), follow.getZ(), Set.of(),
                    follow.getYRot(), follow.getXRot(), false);
            }
        }

        this.followLocalPlayerNextTickIfWrongDimension = false;
        this.followAfterSegmentChange = false;
    }

    /**
     * Every tick moves the time of the next one a twentieth of a second on, also when an export or a jump runs through its
     * ticks much faster than that. Left alone, the server would then stand still until the real time catches up: after an
     * export that took ten seconds less than its film, the timeline and even closing did nothing for ten seconds.
     */
    private void keepClockNear() {
        if (Flashback.EXPORT_JOB == null) {
            this.nextTickTimeNanos = Math.min(this.nextTickTimeNanos, Util.getNanos() + this.tickRateManager().nanosecondsPerTick());
        }
    }

    @Override
    public boolean haveTime() {
        this.keepClockNear(); // Also here, because the end of an export finds the server already waiting
        // When jumping to a tick, we want to tick asap
        return super.haveTime() && (this.jumpToTick == -1 || this.isViewerAway()) && !this.sendFinishedServerTick.get() && !this.tickRightAway;
    }

    @Override
    protected void waitForTasks() {
        if (this.jumpToTick != -1 || Flashback.EXPORT_JOB != null) {
            // When jumping to a tick in an export, don't wait for the full tick
            LockSupport.parkNanos("waiting for tasks", 100000L);
        } else {
            super.waitForTasks();
        }
    }

    private void stopWithReason(Component reason) {
        this.shutdownReason = reason;
        this.halt(false);
    }

    @Override
    public boolean saveEverything(boolean bl, boolean bl2, boolean bl3) {
        return false;
    }

    @Override
    public boolean saveAllChunks(boolean bl, boolean bl2, boolean bl3) {
        return false;
    }

    /**
     * The server also stops by itself once it notices that the viewer left. What the game wants to run on its thread
     * right then can come after the last look at the queue, and the game would wait for it forever: closing a replay
     * or starting a take froze now and then. A server that is gone has nothing left to run it for.
     */
    @Override
    public void executeBlocking(Runnable runnable) {
        if (this.isSameThread()) {
            runnable.run();
            return;
        }
        java.util.concurrent.CompletableFuture<Void> done = java.util.concurrent.CompletableFuture.runAsync(runnable, this);
        while (true) {
            try {
                done.get(50, java.util.concurrent.TimeUnit.MILLISECONDS);
                return;
            } catch (java.util.concurrent.TimeoutException e) {
                if (this.isShutdown() && !done.isDone()) {
                    Flashback.LOGGER.info("The replay server stopped before it ran everything, going on without it");
                    return;
                }
            } catch (java.util.concurrent.ExecutionException e) {
                throw new java.util.concurrent.CompletionException(e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @Override
    public void stopServer() {
        // Remove all levels
        for (ServerLevel level : this.levels.values()) {
            if (level == null) {
                continue;
            }
            try {
                level.close();
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
        this.levels.clear();

        // Stop server
        super.stopServer();
        TempFolderProvider.deleteTemp(TempFolderProvider.TempFolderType.SERVER, this.playbackUUID);

        for (PlaybackSource source : this.playbackSources) {
            try {
                source.fileSystem().close();
            } catch (IOException e) {
                Flashback.LOGGER.error("Failed to close playback zip", e);
            }
        }

        for (PlayableChunk playableChunk : this.playableChunksByStart.values()) {
            playableChunk.chunkCache.clear();
        }
        this.playableChunksByStart.clear();
    }

    public void clearReplayTempFolder() {
        Path temp = TempFolderProvider.createTemp(TempFolderProvider.TempFolderType.SERVER, this.playbackUUID);

        // Delete all files, but not directories
        try {
            Files.walkFileTree(temp, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (file.getFileName().toString().equals("DistantHorizons.sqlite")) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (!Files.isDirectory(file)) {
                        Files.deleteIfExists(file);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            Flashback.LOGGER.error("Unable to delete replay temp folder", e);
        }
    }

    @Override
    public boolean isSingleplayerOwner(NameAndId nameAndId) {
        return nameAndId.name().equals(REPLAY_VIEWER_NAME);
    }
}
