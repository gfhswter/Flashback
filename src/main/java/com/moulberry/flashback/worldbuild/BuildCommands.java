package com.moulberry.flashback.worldbuild;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.moulberry.flashback.playback.ReplayServer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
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
            .then(Commands.literal("preview").executes(context -> answer(context.getSource(), () -> {
                if (!BuildTools.hasWorldEdit()) throw new IllegalStateException("WorldEdit is needed for this");
                BuildShape shape = WorldEditBridge.clipboard(context.getSource().getPlayerOrException());
                if (shape == null) throw new IllegalStateException("Nothing is copied. Use //copy or //schem load first");
                Minecraft.getInstance().execute(() -> PastePreview.start(shape, false));
                JsonObject result = new JsonObject();
                result.addProperty("blocks", shape.count());
                return result;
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
     */
    public static int @Nullable [] selection(ServerPlayer player) {
        WorldEditBridge.Selection selection = BuildTools.hasWorldEdit() ? WorldEditBridge.selection(player) : null;
        return selection == null ? null : selection.box();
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
                set(level, pos, entry.getValue().blockState(), entry.getValue().nbt());
                placed++;
            }
        } finally {
            replay.buildEdits().endAction();
        }
        return placed;
    }

    /** Places a shape as one undo step of the timeline, its smallest corner at {@code corner}. @return how many blocks were set */
    public static int place(ServerLevel level, BlockPos corner, BuildShape shape) {
        if (!(level.getServer() instanceof ReplayServer replay)) throw new IllegalStateException("Not a replay");
        int[] placed = {0};
        replay.buildEdits().beginAction();
        try {
            shape.forEach((x, y, z, state, data) -> {
                BlockPos pos = corner.offset(x, y, z);
                if (!level.isInWorldBounds(pos)) return;
                set(level, pos, state, data);
                placed[0]++;
            });
        } finally {
            replay.buildEdits().endAction();
        }
        return placed[0];
    }

    private static void set(ServerLevel level, BlockPos pos, BlockState state, @Nullable CompoundTag data) {
        // As they are written: neighbours don't change each other's shape and nothing drops
        level.setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS);
        if (data == null) return;
        BlockEntity entity = level.getBlockEntity(pos);
        if (entity != null) entity.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), data));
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
