package com.moulberry.flashback.worldbuild;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.moulberry.flashback.playback.ReplayServer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.TagValueInput;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Building in a replay for programs: {@code /fbbuild selection} tells the WorldEdit selection, {@code /fbbuild place}
 * puts blocks there. The methods are for other mods and have to be called on the replay server's thread.
 */
public final class BuildCommands {
    private BuildCommands() {}

    private static final int MAX_BLOCKS = 2_000_000;

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> dispatcher.register(Commands.literal("fbbuild")
            .then(Commands.literal("selection").executes(context -> answer(context.getSource(), () -> {
                int[] box = selection(context.getSource().getPlayerOrException());
                if (box == null) throw new IllegalStateException("Nothing is selected. Use the WorldEdit wand or //pos1 and //pos2");
                return describe(box);
            })))
            .then(Commands.literal("place").then(Commands.argument("json", StringArgumentType.greedyString()).executes(context -> answer(context.getSource(), () -> {
                String text = StringArgumentType.getString(context, "json").trim();
                if (!text.startsWith("{")) text = Files.readString(Path.of(text));
                JsonObject build = JsonParser.parseString(text).getAsJsonObject();
                int[] box = null;
                if (!build.has("origin")) {
                    box = selection(context.getSource().getPlayerOrException());
                    if (box == null) throw new IllegalStateException("Nothing is selected and the build has no \"origin\": [x, y, z]");
                }
                JsonObject result = new JsonObject();
                result.addProperty("placed", place(context.getSource().getLevel(), box == null ? null : new BlockPos(box[0], box[1], box[2]), build));
                return result;
            }))))));
    }

    private interface Action {
        JsonObject run() throws Exception;
    }

    private static int answer(CommandSourceStack source, Action action) {
        try {
            if (!(source.getServer() instanceof ReplayServer)) throw new IllegalStateException("This command only works in a replay");
            String text = action.run().toString();
            source.sendSuccess((Supplier<Component>) () -> Component.literal(text), false);
            return 1;
        } catch (Exception exception) {
            source.sendFailure(Component.literal(exception.getMessage() == null ? exception.toString() : exception.getMessage()));
            return 0;
        }
    }

    private static JsonObject describe(int[] box) {
        JsonObject json = new JsonObject();
        JsonArray min = new JsonArray(), max = new JsonArray(), size = new JsonArray();
        for (int i = 0; i < 3; i++) {
            min.add(box[i]);
            max.add(box[i + 3]);
            size.add(box[i + 3] - box[i] + 1);
        }
        json.add("min", min);
        json.add("max", max);
        json.add("size", size);
        return json;
    }

    /**
     * The box the player selected with WorldEdit: min x, y, z, max x, y, z; null without WorldEdit or a finished selection.
     * By reflection, so the mod needs no WorldEdit to be built or to run.
     */
    public static int @Nullable [] selection(ServerPlayer player) {
        if (!FabricLoader.getInstance().isModLoaded("worldedit")) return null;
        try {
            Object worldEdit = Class.forName("com.sk89q.worldedit.WorldEdit").getMethod("getInstance").invoke(null);
            Object sessions = worldEdit.getClass().getMethod("getSessionManager").invoke(worldEdit);
            Class<?> adapters = Class.forName("com.sk89q.worldedit.fabric.FabricAdapter");
            Object actor = adapters.getMethod("fromNativePlayer", ServerPlayer.class).invoke(adapters.getMethod("get").invoke(null), player);
            Class<?> owner = Class.forName("com.sk89q.worldedit.session.SessionOwner"), world = Class.forName("com.sk89q.worldedit.world.World");
            Object session = sessions.getClass().getMethod("get", owner).invoke(sessions, actor);
            Object selectionWorld = session.getClass().getMethod("getSelectionWorld").invoke(session);
            if (selectionWorld == null || !(boolean) session.getClass().getMethod("isSelectionDefined", world).invoke(session, selectionWorld)) return null;
            Object region = session.getClass().getMethod("getSelection", world).invoke(session, selectionWorld);
            Class<?> regions = Class.forName("com.sk89q.worldedit.regions.Region"), vector = Class.forName("com.sk89q.worldedit.math.BlockVector3");
            int[] box = new int[6];
            for (int i = 0; i < 2; i++) {
                Object corner = regions.getMethod(i == 0 ? "getMinimumPoint" : "getMaximumPoint").invoke(region);
                box[i * 3] = (int) vector.getMethod("x").invoke(corner);
                box[i * 3 + 1] = (int) vector.getMethod("y").invoke(corner);
                box[i * 3 + 2] = (int) vector.getMethod("z").invoke(corner);
            }
            return box;
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("This version of WorldEdit can't be asked for its selection: " + exception, exception);
        }
    }

    /**
     * Places a build as one undo step of the timeline.
     * @param origin where 0, 0, 0 of the build is; "origin" of the build counts first
     * @param build {@code {"fill": [[x1, y1, z1, x2, y2, z2, "block"], ...], "blocks": [[x, y, z, "block"], ...]}}, the
     *              fills first; a block is written as in /setblock: {@code minecraft:chest[facing=north]{...}}
     * @return how many blocks were set
     */
    public static int place(ServerLevel level, @Nullable BlockPos origin, JsonObject build) throws CommandSyntaxException {
        if (!(level.getServer() instanceof ReplayServer replay)) throw new IllegalStateException("Not a replay");
        if (build.has("origin")) {
            JsonArray at = build.getAsJsonArray("origin");
            origin = new BlockPos(at.get(0).getAsInt(), at.get(1).getAsInt(), at.get(2).getAsInt());
        }
        if (origin == null) throw new IllegalArgumentException("The build has no origin");
        // Everything is read first: a mistake in the last line leaves the world as it was
        Map<BlockPos, BlockStateParser.BlockResult> blocks = new java.util.LinkedHashMap<>();
        Map<String, BlockStateParser.BlockResult> parsed = new HashMap<>();
        if (build.has("fill")) {
            for (JsonElement element : build.getAsJsonArray("fill")) {
                JsonArray fill = element.getAsJsonArray();
                int[] v = new int[6];
                for (int i = 0; i < 6; i++) v[i] = fill.get(i).getAsInt();
                var block = block(level, parsed, fill.get(6).getAsString());
                long count = (Math.abs((long) v[3] - v[0]) + 1) * (Math.abs((long) v[4] - v[1]) + 1) * (Math.abs((long) v[5] - v[2]) + 1);
                if (count + blocks.size() > MAX_BLOCKS) throw new IllegalArgumentException("More than " + MAX_BLOCKS + " blocks");
                for (BlockPos pos : BlockPos.betweenClosed(v[0], v[1], v[2], v[3], v[4], v[5])) blocks.put(origin.offset(pos), block);
            }
        }
        if (build.has("blocks")) {
            for (JsonElement element : build.getAsJsonArray("blocks")) {
                JsonArray at = element.getAsJsonArray();
                blocks.put(origin.offset(at.get(0).getAsInt(), at.get(1).getAsInt(), at.get(2).getAsInt()), block(level, parsed, at.get(3).getAsString()));
                if (blocks.size() > MAX_BLOCKS) throw new IllegalArgumentException("More than " + MAX_BLOCKS + " blocks");
            }
        }
        int placed = 0;
        replay.buildEdits().beginAction();
        try {
            for (var entry : blocks.entrySet()) {
                BlockPos pos = entry.getKey();
                if (!level.isInWorldBounds(pos)) continue;
                var block = entry.getValue();
                // As they are written: neighbours don't change each other's shape and nothing drops
                level.setBlock(pos, block.blockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS);
                if (block.nbt() != null) {
                    BlockEntity entity = level.getBlockEntity(pos);
                    if (entity != null) entity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), block.nbt()));
                }
                placed++;
            }
        } finally {
            replay.buildEdits().endAction();
        }
        return placed;
    }

    private static BlockStateParser.BlockResult block(ServerLevel level, Map<String, BlockStateParser.BlockResult> parsed, String text) throws CommandSyntaxException {
        var known = parsed.get(text);
        if (known == null) {
            known = BlockStateParser.parseForBlock(level.registryAccess().lookupOrThrow(Registries.BLOCK), text, true);
            parsed.put(text, known);
        }
        return known;
    }
}
