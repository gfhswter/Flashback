package com.moulberry.flashback.worldexport;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorPresets;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Dimensions of a world exported from a replay. None of them generate terrain, so outside of the area
 * copied from the replay there is only void, whichever dimension the replay was in.
 */
public class VoidDimensions {

    public static WorldDimensions create(HolderLookup.Provider registries) {
        FlatLevelGeneratorSettings voidPreset = registries.lookupOrThrow(Registries.FLAT_LEVEL_GENERATOR_PRESET)
            .getOrThrow(FlatLevelGeneratorPresets.THE_VOID).value().settings();

        // The overworld uses the void preset unchanged, including its small stone platform near 0,0
        WorldDimensions normal = WorldPresets.createNormalWorldDimensions(registries)
            .replaceOverworldGenerator(registries, new FlatLevelSource(voidPreset));

        Map<ResourceKey<LevelStem>, LevelStem> dimensions = new HashMap<>(normal.dimensions());
        for (ResourceKey<LevelStem> key : List.of(LevelStem.NETHER, LevelStem.END)) {
            LevelStem stem = dimensions.get(key);
            if (stem != null) {
                dimensions.put(key, new LevelStem(stem.type(), new FlatLevelSource(createEmptySettings(voidPreset))));
            }
        }
        return new WorldDimensions(dimensions);
    }

    /**
     * Like the void preset (no structures, void biome) but without features, so nothing at all is generated
     */
    private static FlatLevelGeneratorSettings createEmptySettings(FlatLevelGeneratorSettings voidPreset) {
        FlatLevelGeneratorSettings settings = new FlatLevelGeneratorSettings(voidPreset.structureOverrides(), voidPreset.getBiome(), List.of());
        settings.updateLayers();
        return settings;
    }

    /**
     * Whether this is the empty nether or end of an exported world.
     * <p>
     * Minecraft only treats the vanilla generators of these dimensions as stable. Anything else marks the world
     * as experimental and it asks to make a backup every time the world is opened.
     */
    public static boolean isEmptyDimension(ResourceKey<LevelStem> key, LevelStem stem) {
        ResourceKey<DimensionType> expectedType;
        if (key == LevelStem.NETHER) {
            expectedType = BuiltinDimensionTypes.NETHER;
        } else if (key == LevelStem.END) {
            expectedType = BuiltinDimensionTypes.END;
        } else {
            return false;
        }

        if (!stem.type().is(expectedType) || !(stem.generator() instanceof FlatLevelSource flat)) {
            return false;
        }

        FlatLevelGeneratorSettings settings = flat.settings();
        boolean onlyAir = settings.getLayers().stream().allMatch(BlockState::isAir);
        boolean noStructures = settings.structureOverrides().map(structures -> structures.size() == 0).orElse(false);
        return onlyAir && noStructures;
    }

    /**
     * Without this the end would build the exit portal at 0,0 and spawn the dragon as soon as someone enters it.
     * The fight is saved as already won, so the dragon doesn't come back when the world is opened again.
     */
    @SuppressWarnings("deprecation")
    public static void disableDragonFights(MinecraftServer server) {
        for (ServerLevel level : server.getAllLevels()) {
            if (!level.dimensionType().hasEnderDragonFight()) {
                continue;
            }

            EnderDragonFight finished = new EnderDragonFight(false, true, true, Optional.empty(), 0,
                Optional.empty(), Optional.empty(), List.of(), List.of());
            finished.init(level, level.getSeed(), BlockPos.ZERO);
            level.getDataStorage().set(EnderDragonFight.TYPE, finished);
            level.setDragonFight(finished);
        }
    }

}
