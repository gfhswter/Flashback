package com.moulberry.flashback.worldexport;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.QuartPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.util.FileUtil;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityProcessor;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.TagValueInput;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Creates a normal singleplayer world from a detached replay snapshot. */
public class ReplayWorldExporter {

    private record Pending(Path levelPath, ReplayWorldSnapshot snapshot, GameType gameType,
                           Consumer<ServerPlayer> ready, @Nullable ClientPacketListener sourceConnection,
                           long createdAt, boolean freezeSimulation) {}

    private static volatile @Nullable Pending pendingInjection;
    private static volatile @Nullable Pending pendingJoin;
    private static volatile @Nullable MinecraftServer targetServer;

    public static void register() {
        TakeTerrain.register();
        ServerLifecycleEvents.SERVER_STARTED.register(ReplayWorldExporter::onServerStarted);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            Pending pending = pendingJoin;
            if (server == targetServer || pending != null && matches(server, pending)) {
                cancelPendingExport();
            }
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> onPlayerJoin(handler.getPlayer(), server));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, minecraft) -> {
            Pending pending = pendingJoin;
            if (pending != null && handler != pending.sourceConnection) {
                cancelPendingExport();
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(minecraft -> {
            Pending pending = pendingJoin;
            // Creating a world can be cancelled by its loading/error screen without starting a server.
            if (pending != null && minecraft.level == null && minecraft.gui.screen() instanceof TitleScreen
                && System.nanoTime() - pending.createdAt > 1_000_000_000L) {
                cancelPendingExport();
            }
        });
    }

    public static void exportAndOpen(String worldName, GameType gameType) {
        exportAndOpen(worldName, gameType, (UUID) null, player -> {});
    }

    /** The ready callback runs on the new integrated server thread after all player state is restored. */
    public static void exportAndOpen(String worldName, GameType gameType, @Nullable UUID sourcePlayer,
                                     Consumer<ServerPlayer> ready) {
        exportAndOpen(worldName, gameType, sourcePlayer, ready, false);
    }

    /** With freezeSimulation, the caller resumes ticking after its recorder has captured the initial scene. */
    public static Path exportAndOpen(String worldName, GameType gameType, @Nullable UUID sourcePlayer,
                                     Consumer<ServerPlayer> ready, boolean freezeSimulation) {
        return exportAndOpen(worldName, gameType, ReplayWorldSnapshot.capture(Minecraft.getInstance(), sourcePlayer), ready, freezeSimulation);
    }

    /** Allows a caller to finish preparation and persist take metadata before leaving the replay. */
    public static void exportAndOpen(String worldName, GameType gameType, ReplayWorldSnapshot snapshot,
                                     Consumer<ServerPlayer> ready) {
        exportAndOpen(worldName, gameType, snapshot, ready, false);
    }

    /**
     * @return the folder of the new world
     */
    public static Path exportAndOpen(String worldName, GameType gameType, ReplayWorldSnapshot snapshot,
                                     Consumer<ServerPlayer> ready, boolean freezeSimulation) {
        Minecraft minecraft = Minecraft.getInstance();
        String levelId;
        try {
            levelId = FileUtil.findAvailableName(minecraft.getLevelSource().getBaseDir(), worldName, "");
        } catch (IOException e) {
            throw new RuntimeException("Unable to find a folder name for the exported world", e);
        }
        Path levelPath = minecraft.getLevelSource().getBaseDir().resolve(levelId).toAbsolutePath().normalize();
        Pending pending = new Pending(levelPath, snapshot, gameType, ready, minecraft.getConnection(), System.nanoTime(), freezeSimulation);
        Flashback.LOGGER.info("Exporting {} chunks and {} entities from the replay into new world '{}'",
            snapshot.chunks().size(), snapshot.entities().size(), levelId);

        cancelPendingExport();
        if (minecraft.level != null) {
            minecraft.level.disconnect(Component.empty());
        }
        minecraft.disconnectWithProgressScreen();
        minecraft.gui.setScreen(new TitleScreen());
        // Install only after leaving the replay: its disconnect/stop events must not cancel this export.
        pendingInjection = pending;
        pendingJoin = pending;
        try {
            LevelSettings settings = new LevelSettings(worldName, gameType, LevelSettings.DifficultySettings.DEFAULT, true,
                WorldDataConfiguration.DEFAULT);
            WorldOptions options = new WorldOptions(WorldOptions.randomSeed(), false, false);
            minecraft.createWorldOpenFlows().createFreshLevel(levelId, settings, options,
                VoidDimensions::create, new TitleScreen());
        } catch (Throwable error) {
            cancelPendingExport();
            throw error;
        }
        return levelPath;
    }

    public static void cancelPendingExport() {
        Pending pending = pendingJoin;
        MinecraftServer server = targetServer;
        clearPendingExport();
        if (pending != null && pending.freezeSimulation && server != null && server.isRunning()) {
            server.execute(() -> server.tickRateManager().setFrozen(false));
        }
    }

    private static void clearPendingExport() {
        pendingInjection = null;
        pendingJoin = null;
        targetServer = null;
    }

    private static boolean matches(MinecraftServer server, Pending pending) {
        return !(server instanceof ReplayServer) && server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize()
            .equals(pending.levelPath);
    }

    private static void onServerStarted(MinecraftServer server) {
        Pending pending = pendingInjection;
        if (pending == null) {
            return;
        }
        if (!matches(server, pending)) {
            // Folder identity, not a reusable display name, owns the pending injection.
            cancelPendingExport();
            return;
        }
        pendingInjection = null;
        targetServer = server;
        try {
            ReplayWorldSnapshot snapshot = pending.snapshot;
            ServerLevel level = server.getLevel(snapshot.dimension());
            if (level == null) {
                throw new IllegalStateException("The exported dimension is unavailable: " + snapshot.dimension().identifier());
            }
            long start = System.nanoTime();
            if (pending.freezeSimulation) server.tickRateManager().setFrozen(true);
            VoidDimensions.disableDragonFights(server);
            // Only a take's world holds still like the replay; a world exported to keep plays by the normal rules
            if (pending.freezeSimulation) prepareTakeWorld(server, snapshot);
            inject(level, snapshot, pending.freezeSimulation);
            Flashback.LOGGER.info("Injected {} chunks and {} entities in {}ms", snapshot.chunks().size(),
                snapshot.entities().size(), (System.nanoTime() - start) / 1_000_000);
            TakeTerrain.start(server, snapshot);
            runCommand(server, "time set " + clockTime(snapshot.dayTime()));
            runCommand(server, "weather " + (snapshot.thundering() ? "thunder" : snapshot.raining() ? "rain" : "clear"));
            // The command only starts a slow fade; the first frame has the weather of the replay
            level.setRainLevel(snapshot.raining() ? 1 : 0);
            level.setThunderLevel(snapshot.thundering() ? 1 : 0);
        } catch (Throwable error) {
            cancelPendingExport();
            throw error;
        }
    }

    /** The time of day with the moon phase (eight days), small enough for the command. */
    private static long clockTime(long dayTime) {
        return Math.floorMod(dayTime, 24000L * 8);
    }

    /**
     * A take's world: nothing appears that the replay doesn't have (it would be recorded into the film), the weather
     * stays as it is, and a player who dies comes back where the take began instead of in the void around 0,0.
     */
    private static void prepareTakeWorld(MinecraftServer server, ReplayWorldSnapshot snapshot) {
        var rules = server.getGameRules();
        rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_MOBS, false, server);
        rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_PATROLS, false, server);
        rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_PHANTOMS, false, server);
        rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_WARDENS, false, server);
        rules.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_WANDERING_TRADERS, false, server);
        rules.set(net.minecraft.world.level.gamerules.GameRules.ADVANCE_WEATHER, false, server);
        rules.set(net.minecraft.world.level.gamerules.GameRules.RESPAWN_RADIUS, 0, server);
        server.setRespawnData(net.minecraft.world.level.storage.LevelData.RespawnData.of(snapshot.dimension(),
            BlockPos.containing(snapshot.position()), snapshot.yRot(), snapshot.xRot()));
    }

    private static void onPlayerJoin(ServerPlayer player, MinecraftServer server) {
        Pending pending = pendingJoin;
        if (pending == null || server != targetServer || !matches(server, pending)) {
            return;
        }
        // A frozen overdub remains frozen until the caller has initialized both recorders.
        clearPendingExport();
        ReplayWorldSnapshot snapshot = pending.snapshot;
        ServerLevel level = server.getLevel(snapshot.dimension());
        if (level == null) {
            throw new IllegalStateException("The exported dimension is unavailable");
        }
        player.teleportTo(level, snapshot.position().x, snapshot.position().y, snapshot.position().z, Set.of(),
            snapshot.yRot(), snapshot.xRot(), true);
        if (snapshot.playerState() != null) {
            snapshot.playerState().restore(player);
        }
        // The requested game mode governs permissions even when the recorded actor was creative/spectator.
        player.setGameMode(pending.gameType);
        pending.gameType.updatePlayerAbilities(player.getAbilities());
        if (player.getAbilities().mayfly) {
            player.getAbilities().flying = pending.gameType == GameType.SPECTATOR || snapshot.playerState() == null
                || snapshot.playerState().abilities().flying();
        }
        player.onUpdateAbilities();
        player.resetSentInfo();
        player.inventoryMenu.sendAllDataToRemote();
        player.connection.send(new ClientboundSetHeldSlotPacket(player.getInventory().getSelectedSlot()));
        player.connection.send(new ClientboundSetEntityMotionPacket(player.getId(), player.getDeltaMovement()));
        // The character taken over was riding at this moment: it goes on riding
        if (snapshot.playerState() != null && snapshot.playerState().vehicle() != null
                && level.getEntity(snapshot.playerState().vehicle()) instanceof Entity vehicle) {
            player.startRiding(vehicle, true, false);
        }
        pending.ready.accept(player);
    }

    private static void runCommand(MinecraftServer server, String command) {
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
    }

    /**
     * Server thread: puts what a block history can't bring back to how the world opened: containers and other block
     * data, every entity, the time and the weather. Players and entities accepted by {@code keep} are left alone.
     */
    public static void restoreStart(MinecraftServer server, ReplayWorldSnapshot.StartState start, Predicate<Entity> keep) {
        ServerLevel level = server.getLevel(start.dimension());
        if (level == null) throw new IllegalStateException("The dimension of the take is unavailable");
        for (CompoundTag tag : start.blockEntities()) {
            BlockPos pos = new BlockPos(tag.getIntOr("x", 0), tag.getIntOr("y", 0), tag.getIntOr("z", 0));
            if (!level.hasChunkAt(pos)) continue;
            BlockEntity blockEntity = level.getBlockEntity(pos);
            if (blockEntity == null || blockEntity.saveWithFullMetadata(level.registryAccess()).equals(tag)) continue;
            blockEntity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), tag.copy()));
            blockEntity.setChanged();
            var state = level.getBlockState(pos);
            level.sendBlockUpdated(pos, state, state, net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        }

        Map<UUID, ReplayWorldSnapshot.CapturedEntity> wanted = new HashMap<>();
        for (ReplayWorldSnapshot.CapturedEntity captured : start.entities()) {
            captured.tag().read("UUID", net.minecraft.core.UUIDUtil.CODEC).ifPresent(id -> wanted.put(id, captured));
        }
        for (ServerLevel each : server.getAllLevels()) {
            java.util.List<Entity> present = new java.util.ArrayList<>();
            each.getAllEntities().forEach(present::add);
            for (Entity entity : present) {
                if (entity instanceof Player || entity.isRemoved() || keep.test(entity)) continue;
                if (each != level || !wanted.containsKey(entity.getUUID())) entity.discard();
            }
        }
        Map<UUID, Entity> restored = new HashMap<>();
        for (Map.Entry<UUID, ReplayWorldSnapshot.CapturedEntity> entry : wanted.entrySet()) {
            try (ProblemReporter.ScopedCollector problems = new ProblemReporter.ScopedCollector(Flashback.LOGGER)) {
                CompoundTag tag = entry.getValue().tag().copy();
                Entity entity = level.getEntity(entry.getKey());
                if (entity != null && !entity.isRemoved()) {
                    entity.load(TagValueInput.create(problems, level.registryAccess(), tag));
                } else {
                    entity = EntityType.loadEntityRecursive(TagValueInput.create(problems, level.registryAccess(), tag), level,
                        EntitySpawnReason.LOAD, EntityProcessor.NOP);
                    if (entity == null || entity instanceof Player || !level.addFreshEntity(entity)) continue;
                }
                if (entity instanceof net.minecraft.world.entity.Mob mob) mob.setPersistenceRequired();
                restored.put(entry.getKey(), entity);
            } catch (RuntimeException e) {
                Flashback.LOGGER.warn("Unable to put entity {} back", entry.getKey(), e);
            }
        }
        for (Map.Entry<UUID, Entity> entry : restored.entrySet()) {
            Entity entity = entry.getValue();
            UUID vehicleId = wanted.get(entry.getKey()).vehicle();
            Entity vehicle = vehicleId == null ? null : restored.get(vehicleId);
            if (entity.getVehicle() == vehicle) continue;
            entity.stopRiding();
            if (vehicle != null) entity.startRiding(vehicle, true, false);
        }
        runCommand(server, "time set " + clockTime(start.dayTime()));
        runCommand(server, "weather " + (start.thundering() ? "thunder" : start.raining() ? "rain" : "clear"));
        // The command only starts a slow fade; the attempt has to open in the weather of the first one
        float rain = start.raining() ? 1 : 0;
        float thunder = start.thundering() ? 1 : 0;
        level.setRainLevel(rain);
        level.setThunderLevel(thunder);
        var players = server.getPlayerList();
        players.broadcastAll(new ClientboundGameEventPacket(start.raining() ? ClientboundGameEventPacket.START_RAINING
            : ClientboundGameEventPacket.STOP_RAINING, 0), level.dimension());
        players.broadcastAll(new ClientboundGameEventPacket(ClientboundGameEventPacket.RAIN_LEVEL_CHANGE, rain), level.dimension());
        players.broadcastAll(new ClientboundGameEventPacket(ClientboundGameEventPacket.THUNDER_LEVEL_CHANGE, thunder), level.dimension());
    }

    /** Puts copied chunks into a world, replacing what is there. */
    interface Injector {
        void put(ReplayWorldSnapshot.Chunk chunk);
    }

    static Injector injector(ServerLevel level) {
        HolderLookup.RegistryLookup<Biome> biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
        Holder<Biome> fallbackBiome = biomes.getOrThrow(Biomes.PLAINS);
        Map<Holder<Biome>, Holder<Biome>> biomeMapping = new HashMap<>();
        ThreadedLevelLightEngine lightEngine = level.getChunkSource().getLightEngine();
        return captured -> {
            LevelChunk chunk = injectBlocks(level, captured, biomes, fallbackBiome, biomeMapping, lightEngine);
            findSurface(chunk);
            light(level, chunk, lightEngine);
        };
    }

    /** @param keepMobs a take's world: mobs of the replay don't despawn, the take would count them as killed */
    static void inject(ServerLevel level, ReplayWorldSnapshot snapshot, boolean keepMobs) {
        HolderLookup.RegistryLookup<Biome> biomes = level.registryAccess().lookupOrThrow(Registries.BIOME);
        Holder<Biome> fallbackBiome = biomes.getOrThrow(Biomes.PLAINS);
        Map<Holder<Biome>, Holder<Biome>> biomeMapping = new HashMap<>();
        ThreadedLevelLightEngine lightEngine = level.getChunkSource().getLightEngine();

        // Asked for one by one, each empty chunk is waited for until several threads have passed it on to each other.
        // Asked for all at once, they are made side by side
        for (ReplayWorldSnapshot.Chunk captured : snapshot.chunks()) {
            level.getChunkSource().addTicketWithRadius(net.minecraft.server.level.TicketType.UNKNOWN,
                new net.minecraft.world.level.ChunkPos(captured.x(), captured.z()), 0);
        }

        // One broken chunk or entity must not stop the rest of the world from being exported
        int failedChunks = 0;
        java.util.List<LevelChunk> chunks = new java.util.ArrayList<>();
        for (ReplayWorldSnapshot.Chunk captured : snapshot.chunks()) {
            try {
                chunks.add(injectBlocks(level, captured, biomes, fallbackBiome, biomeMapping, lightEngine));
            } catch (RuntimeException e) {
                if (failedChunks++ == 0) {
                    Flashback.LOGGER.error("Unable to export chunk {} {}", captured.x(), captured.z(), e);
                }
            }
        }
        // Each looks at the blocks of its own chunk only, and nothing changes them meanwhile
        chunks.parallelStream().forEach(chunk -> {
            try {
                findSurface(chunk);
            } catch (RuntimeException e) {
                Flashback.LOGGER.error("Unable to find the surface of chunk {}", chunk.getPos(), e);
            }
        });
        for (LevelChunk chunk : chunks) light(level, chunk, lightEngine);
        if (failedChunks > 0) {
            Flashback.LOGGER.warn("{} chunks could not be exported", failedChunks);
        }

        Map<UUID, Entity> restored = new HashMap<>();
        int failedEntities = 0;
        for (ReplayWorldSnapshot.CapturedEntity captured : snapshot.entities()) {
            try (ProblemReporter.ScopedCollector problems = new ProblemReporter.ScopedCollector(Flashback.LOGGER)) {
                Entity entity = EntityType.loadEntityRecursive(
                    TagValueInput.create(problems, level.registryAccess(), captured.tag()), level,
                    EntitySpawnReason.LOAD, EntityProcessor.NOP);
                if (entity != null && !(entity instanceof Player) && level.addFreshEntity(entity)) {
                    if (keepMobs && entity instanceof net.minecraft.world.entity.Mob mob) mob.setPersistenceRequired();
                    restored.put(entity.getUUID(), entity);
                }
            } catch (RuntimeException e) {
                if (failedEntities++ == 0) {
                    Flashback.LOGGER.error("Unable to export an entity", e);
                }
            }
        }
        if (failedEntities > 0) {
            Flashback.LOGGER.warn("{} entities could not be exported", failedEntities);
        }
        for (ReplayWorldSnapshot.CapturedEntity captured : snapshot.entities()) {
            if (captured.vehicle() != null) {
                // The UUID is preserved by Minecraft's entity save/load format.
                Entity vehicle = restored.get(captured.vehicle());
                try {
                    captured.tag().read("UUID", net.minecraft.core.UUIDUtil.CODEC).map(restored::get)
                        .filter(entity -> vehicle != null).ifPresent(entity -> entity.startRiding(vehicle, true, false));
                } catch (RuntimeException e) {
                    Flashback.LOGGER.warn("Unable to put an exported entity back on its vehicle", e);
                }
            }
        }
    }

    private static LevelChunk injectBlocks(ServerLevel level, ReplayWorldSnapshot.Chunk captured, HolderLookup.RegistryLookup<Biome> biomes,
                                           Holder<Biome> fallbackBiome, Map<Holder<Biome>, Holder<Biome>> biomeMapping,
                                           ThreadedLevelLightEngine lightEngine) {
        LevelChunk chunk = level.getChunk(captured.x(), captured.z());
        LevelChunkSection[] sections = chunk.getSections();

        for (int i = 0; i < captured.sections().length; i++) {
            int sectionY = captured.minSectionY() + i;
            int index = chunk.getSectionIndexFromSectionY(sectionY);
            if (index < 0 || index >= sections.length) {
                continue;
            }

            LevelChunkSection source = captured.sections()[i];
            LevelChunkSection section = new LevelChunkSection(source.getStates().copy(), sections[index].getBiomes());

            // Biome holders from the replay belong to the client's registry, look them up again by key
            int quartX = QuartPos.fromSection(captured.x());
            int quartY = QuartPos.fromSection(sectionY);
            int quartZ = QuartPos.fromSection(captured.z());
            section.fillBiomesFromNoise((x, y, z, sampler) -> {
                Holder<Biome> original = source.getNoiseBiome(x - quartX, y - quartY, z - quartZ);
                return biomeMapping.computeIfAbsent(original, holder -> holder.unwrapKey()
                    .<Holder<Biome>>flatMap(biomes::get)
                    .orElse(fallbackBiome));
            }, null, quartX, quartY, quartZ);

            boolean wasEmpty = sections[index].hasOnlyAir();
            sections[index] = section;

            SectionPos sectionPos = SectionPos.of(captured.x(), sectionY, captured.z());
            if (wasEmpty != section.hasOnlyAir()) {
                lightEngine.updateSectionStatus(sectionPos, section.hasOnlyAir());
            }
            level.getPoiManager().checkConsistencyWithBlocks(sectionPos, section);
        }

        for (CompoundTag tag : captured.blockEntities()) {
            BlockPos pos = new BlockPos(tag.getIntOr("x", 0), tag.getIntOr("y", 0), tag.getIntOr("z", 0));
            // A replay world taller than the Overworld loses what is above or below its build height
            if (level.isOutsideBuildHeight(pos)) continue;
            BlockEntity blockEntity = BlockEntity.loadStatic(pos, chunk.getBlockState(pos), tag, level.registryAccess());
            if (blockEntity != null) {
                chunk.setBlockEntity(blockEntity);
            }
        }

        return chunk;
    }

    /** Any thread, while nothing changes the blocks of the chunk. */
    private static void findSurface(LevelChunk chunk) {
        Heightmap.primeHeightmaps(chunk, ChunkStatus.FULL.heightmapsAfter());
        chunk.initializeLightSources();
    }

    private static void light(ServerLevel level, LevelChunk chunk, ThreadedLevelLightEngine lightEngine) {
        lightEngine.lightChunk(chunk, false).thenRunAsync(() -> {
            // Only when somebody already sees the place empty
            for (ServerPlayer player : level.players()) {
                if (player.getChunkTrackingView().contains(chunk.getPos())) player.connection.chunkSender.markChunkPendingToSend(chunk);
            }
        }, level.getServer());
        chunk.markUnsaved();
    }

}
