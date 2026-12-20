package com.moulberry.flashback.worldexport;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayPlayer;
import com.moulberry.flashback.playback.ReplayServer;
import net.minecraft.client.Minecraft;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** A detached, registry-aware copy of the loaded replay scene, captured on its server thread. */
public record ReplayWorldSnapshot(ResourceKey<Level> dimension, List<Chunk> chunks, List<CapturedEntity> entities,
                                  Vec3 position, float yRot, float xRot, long dayTime, boolean raining,
                                  boolean thundering, @Nullable PlayerState playerState,
                                  @Nullable TakeTerrain.Source moreTerrain) {

    private static final int SEARCH_RADIUS = 64;
    // How much more terrain of the recording a take keeps ready, nearest first; about 1600 blocks to every side
    private static final int MORE_CHUNKS = 40_000;
    private static final long BYTES_PER_CHUNK = 60_000;

    public record Chunk(int x, int z, int minSectionY, LevelChunkSection[] sections, List<CompoundTag> blockEntities) {}

    public record CapturedEntity(CompoundTag tag, @Nullable UUID vehicle) {}

    /** What a playable world needs to go back to how it opened, without keeping the copied chunks in memory. */
    public record StartState(ResourceKey<Level> dimension, List<CapturedEntity> entities, List<CompoundTag> blockEntities,
                             long dayTime, boolean raining, boolean thundering, @Nullable UUID playerVehicle) {}

    public StartState startState() {
        List<CompoundTag> blockEntities = new ArrayList<>();
        for (Chunk chunk : this.chunks) blockEntities.addAll(chunk.blockEntities());
        return new StartState(this.dimension, this.entities, List.copyOf(blockEntities), this.dayTime, this.raining, this.thundering,
            this.playerState == null ? null : this.playerState.vehicle());
    }

    /** Only gameplay state is transferred; account UUID, permissions and replay-player identity are never loaded. */
    public record PlayerState(List<CompoundTag> inventory, Map<EquipmentSlot, CompoundTag> equipment, int selectedSlot,
                              float health, float absorption, CompoundTag food, int experienceLevel,
                              int totalExperience, float experienceProgress, Abilities.Packed abilities,
                              Vec3 velocity, boolean onGround, double fallDistance,
                              List<net.minecraft.world.effect.MobEffectInstance> effects, @Nullable UUID vehicle) {
        private static PlayerState capture(Player player) {
            List<CompoundTag> inventory = new ArrayList<>();
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                inventory.add(saveItem(player.getInventory().getItem(i), player.registryAccess()));
            }
            Map<EquipmentSlot, CompoundTag> equipment = new EnumMap<>(EquipmentSlot.class);
            for (EquipmentSlot slot : EquipmentSlot.values()) {
                equipment.put(slot, saveItem(player.getItemBySlot(slot), player.registryAccess()));
            }
            TagValueOutput food = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, player.registryAccess());
            player.getFoodData().addAdditionalSaveData(food);
            return new PlayerState(List.copyOf(inventory), Map.copyOf(equipment), player.getInventory().getSelectedSlot(),
                player.getHealth(), player.getAbsorptionAmount(), food.buildResult(), player.experienceLevel,
                player.totalExperience, player.experienceProgress, player.getAbilities().pack(), player.getDeltaMovement(),
                player.onGround(), player.fallDistance,
                player.getActiveEffects().stream().map(net.minecraft.world.effect.MobEffectInstance::new).toList(),
                player.getVehicle() == null ? null : player.getVehicle().getUUID());
        }

        public void restore(ServerPlayer player) {
            for (int i = 0; i < Math.min(inventory.size(), player.getInventory().getContainerSize()); i++) {
                player.getInventory().setItem(i, loadItem(inventory.get(i), player.registryAccess()));
            }
            player.getInventory().setSelectedSlot(Math.clamp(selectedSlot, 0, 8));
            equipment.forEach((slot, item) -> player.setItemSlot(slot, loadItem(item, player.registryAccess())));
            effects.forEach(effect -> player.addEffect(new net.minecraft.world.effect.MobEffectInstance(effect)));
            // Equipment may change maximum health. A dead replay actor must still be playable in a new take.
            player.setHealth(Math.clamp(health, 1.0F, player.getMaxHealth()));
            player.setAbsorptionAmount(Math.max(0, absorption));
            player.getFoodData().readAdditionalSaveData(TagValueInput.create(ProblemReporter.DISCARDING, player.registryAccess(), food));
            player.experienceLevel = experienceLevel;
            player.totalExperience = totalExperience;
            player.experienceProgress = experienceProgress;
            player.getAbilities().apply(abilities);
            player.setDeltaMovement(velocity);
            player.setOnGround(onGround);
            player.fallDistance = fallDistance;
            player.getInventory().setChanged();
            player.inventoryMenu.broadcastChanges();
            player.onUpdateAbilities();
        }

        private static CompoundTag saveItem(ItemStack stack, HolderLookup.Provider registries) {
            TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, registries);
            output.store("item", ItemStack.OPTIONAL_CODEC, stack);
            return output.buildResult();
        }

        private static ItemStack loadItem(CompoundTag tag, HolderLookup.Provider registries) {
            return TagValueInput.create(ProblemReporter.DISCARDING, registries, tag)
                .read("item", ItemStack.OPTIONAL_CODEC).orElse(ItemStack.EMPTY);
        }
    }

    public static ReplayWorldSnapshot capture(Minecraft minecraft) {
        return capture(minecraft, null);
    }

    /** The caller must pause and finish any replay seek before capturing. */
    public static ReplayWorldSnapshot capture(Minecraft minecraft, @Nullable UUID sourcePlayer) {
        return capture(minecraft, sourcePlayer, null, 0, 0, false);
    }

    /**
     * With {@code start} the new character stands there instead of at the camera. With {@code moreTerrain} it also has
     * the terrain the recording only has at other times, for {@link TakeTerrain}.
     */
    public static ReplayWorldSnapshot capture(Minecraft minecraft, @Nullable UUID sourcePlayer, @Nullable Vec3 start, float startYaw, float startPitch,
                                              boolean moreTerrain) {
        ReplayServer server = Flashback.getReplayServer();
        if (minecraft.level == null || server == null) {
            throw new IllegalStateException("A replay must be open to export its world");
        }
        Entity camera = minecraft.getCameraEntity() != null ? minecraft.getCameraEntity() : minecraft.player;
        if (camera == null) {
            throw new IllegalStateException("No replay camera is available");
        }
        ResourceKey<Level> dimension = minecraft.level.dimension();
        Vec3 position = start != null ? start : camera.position();
        float yRot = start != null ? startYaw : camera.getYRot();
        float xRot = start != null ? startPitch : camera.getXRot();
        // Never read server entities or mutable chunk palettes from the client thread.
        return server.isSameThread() ? capture(server, dimension, position, yRot, xRot, sourcePlayer, moreTerrain)
            : server.submit(() -> capture(server, dimension, position, yRot, xRot, sourcePlayer, moreTerrain)).join();
    }

    private static ReplayWorldSnapshot capture(ReplayServer server, ResourceKey<Level> dimension, Vec3 position,
                                                float yRot, float xRot, @Nullable UUID sourcePlayer, boolean moreTerrain) {
        ServerLevel level = server.getLevel(dimension);
        if (level == null) {
            throw new IllegalStateException("The replay dimension is no longer loaded");
        }
        ResourceKey<Level> exportDimension = exportDimension(level);
        PlayerState playerState = null;
        if (sourcePlayer != null) {
            Entity entity = level.getEntity(sourcePlayer);
            if (!(entity instanceof Player player) || entity instanceof ReplayPlayer || entity.isRemoved()) {
                throw new IllegalArgumentException("The selected replay player is not present at this tick");
            }
            position = player.position();
            yRot = player.getYRot();
            xRot = player.getXRot();
            playerState = PlayerState.capture(player);
        }

        ChunkPos center = ChunkPos.containing(net.minecraft.core.BlockPos.containing(position));
        List<Chunk> chunks = new ArrayList<>();
        Set<Long> capturedChunks = new HashSet<>();
        for (int x = center.x() - SEARCH_RADIUS; x <= center.x() + SEARCH_RADIUS; x++) {
            for (int z = center.z() - SEARCH_RADIUS; z <= center.z() + SEARCH_RADIUS; z++) {
                // getChunkNow never generates terrain absent from the recording.
                LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null) {
                    continue;
                }
                // Loaded only by looking at it, the recording didn't have anything there yet
                if (moreTerrain && !(x == center.x() && z == center.z())
                    && !((com.moulberry.flashback.ext.ServerLevelExt) level).flashback$shouldSendChunk(ChunkPos.pack(x, z))) continue;
                LevelChunkSection[] sourceSections = chunk.getSections();
                LevelChunkSection[] sections = new LevelChunkSection[sourceSections.length];
                for (int i = 0; i < sourceSections.length; i++) {
                    sections[i] = sourceSections[i].copy();
                }
                List<CompoundTag> blockEntities = new ArrayList<>();
                for (BlockEntity blockEntity : chunk.getBlockEntities().values()) {
                    blockEntities.add(blockEntity.saveWithFullMetadata(level.registryAccess()));
                }
                chunks.add(new Chunk(x, z, chunk.getMinSectionY(), sections, List.copyOf(blockEntities)));
                capturedChunks.add(ChunkPos.pack(x, z));
            }
        }
        if (!capturedChunks.contains(center.pack())) {
            throw new IllegalStateException("The starting position's replay chunk has not loaded yet");
        }

        List<CapturedEntity> entities = captureEntities(level, entity -> capturedChunks.contains(entity.chunkPosition().pack()));
        return new ReplayWorldSnapshot(exportDimension, List.copyOf(chunks), List.copyOf(entities), position, yRot, xRot,
            level.getOverworldClockTime(), level.isRaining(), level.isThundering(), playerState,
            moreTerrain ? moreTerrain(server, level, center, capturedChunks) : null);
    }

    /** Server thread: every entity of a level but the players, each one on its own even when it rides another. */
    public static List<CapturedEntity> captureEntities(ServerLevel level, java.util.function.Predicate<Entity> wanted) {
        List<CapturedEntity> entities = new ArrayList<>();
        for (Entity entity : level.getAllEntities()) {
            if (entity instanceof Player || entity.isRemoved() || !wanted.test(entity)) {
                continue;
            }
            try (ProblemReporter.ScopedCollector problems = new ProblemReporter.ScopedCollector(entity.problemPath(), Flashback.LOGGER)) {
                TagValueOutput output = TagValueOutput.createWithContext(problems, level.registryAccess());
                // Save entities separately, including passengers. Never serialize a replay player through a vehicle.
                if (entity.saveAsPassenger(output)) {
                    CompoundTag tag = output.buildResult();
                    tag.remove("Passengers");
                    entities.add(new CapturedEntity(tag, entity.getVehicle() instanceof Player || entity.getVehicle() == null
                        ? null : entity.getVehicle().getUUID()));
                }
            }
        }
        return entities;
    }

    /**
     * Client thread: what a recorded player has on them at this moment, standing still and on foot; null when they aren't
     * there.
     */
    public static @Nullable PlayerState playerState(Minecraft minecraft, UUID recorded) {
        ReplayServer server = Flashback.getReplayServer();
        if (server == null || minecraft.level == null) return null;
        ResourceKey<Level> dimension = minecraft.level.dimension();
        return server.submit(() -> {
            ServerLevel level = server.getLevel(dimension);
            if (level == null || !(level.getEntity(recorded) instanceof Player player) || player instanceof ReplayPlayer || player.isRemoved()) return null;
            PlayerState state = PlayerState.capture(player);
            return new PlayerState(state.inventory, state.equipment, state.selectedSlot, state.health, state.absorption, state.food,
                state.experienceLevel, state.totalExperience, state.experienceProgress, state.abilities, Vec3.ZERO, true, 0, state.effects, null);
        }).join();
    }

    /** The same world, entered with these things. */
    public ReplayWorldSnapshot withPlayer(@Nullable PlayerState state) {
        return new ReplayWorldSnapshot(this.dimension, this.chunks, this.entities, this.position, this.yRot, this.xRot, this.dayTime,
            this.raining, this.thundering, state, this.moreTerrain);
    }

    private static @Nullable TakeTerrain.Source moreTerrain(ReplayServer server, ServerLevel level, ChunkPos center, Set<Long> captured) {
        try {
            long started = System.nanoTime();
            Runtime runtime = Runtime.getRuntime();
            long free = runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory();
            int limit = (int) Math.clamp(free / 4 / BYTES_PER_CHUNK, 0, MORE_CHUNKS);
            var chunks = server.recordedChunks(level.dimension(), server.getReplayTick(), center, captured::contains, limit);
            Flashback.LOGGER.info("The recording has {} more chunks for the take ({} ms)", chunks.size(), (System.nanoTime() - started) / 1_000_000);
            return new TakeTerrain.Source(chunks, net.minecraft.world.level.chunk.PalettedContainerFactory.create(server.registryAccess()),
                level.getMinSectionY(), level.getSectionsCount());
        } catch (RuntimeException exception) {
            Flashback.LOGGER.warn("Unable to collect more terrain for the take", exception);
            return null;
        }
    }

    /**
     * The dimension the copy is written as. A vanilla dimension with its vanilla type and build height stays itself;
     * any other one (a server's own world such as minecraft:superlobby, whatever it is called, or a vanilla name with a
     * custom type or build height) is written as the Overworld at the same coordinates. Sections outside the
     * Overworld's build height are left out. Takes recorded there play back in the replay's dimension.
     */
    public static ResourceKey<Level> exportDimension(ServerLevel level) {
        ResourceKey<Level> dimension = level.dimension();
        if (!dimension.equals(Level.OVERWORLD) && !dimension.equals(Level.NETHER) && !dimension.equals(Level.END)) {
            return Level.OVERWORLD;
        }
        ResourceKey<DimensionType> expectedType = dimension.equals(Level.OVERWORLD) ? BuiltinDimensionTypes.OVERWORLD
            : dimension.equals(Level.NETHER) ? BuiltinDimensionTypes.NETHER : BuiltinDimensionTypes.END;
        int expectedMinY = dimension.equals(Level.OVERWORLD) ? -64 : 0;
        int expectedHeight = dimension.equals(Level.OVERWORLD) ? 384 : 256;
        if (!level.dimensionTypeRegistration().is(expectedType)
                || level.getMinY() != expectedMinY || level.getHeight() != expectedHeight) {
            return Level.OVERWORLD;
        }
        return dimension;
    }
}
