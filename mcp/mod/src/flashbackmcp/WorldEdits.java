package flashbackmcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.worldbuild.BuildCommands;
import com.moulberry.flashback.worldexport.ReplayWorldExporter;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Blocks and commands. In a replay, changed blocks go into a build clip of the timeline, the same place the
 * editor puts blocks that were placed by hand or with WorldEdit, so they stay and can be undone.
 */
final class WorldEdits {

    private static final int MAX_BLOCKS = 1_000_000;

    private WorldEdits() {}

    static void register() {
        Bridge.add("set_blocks", WorldEdits::setBlocks);
        Bridge.add("get_blocks", WorldEdits::getBlocks);
        Bridge.add("run_command", WorldEdits::runCommand);
        Bridge.add("worldedit", WorldEdits::worldEdit);
        listen();
        Bridge.add("export_world", WorldEdits::exportWorld);
    }

    private static JsonObject exportWorld(JsonObject args) throws Exception {
        CompletableFuture<Void> started = Game.client(() -> {
            Game.replay();
            GameType mode = Game.choice(GameType.class, Game.string(args, "gamemode", "creative"));
            String name = Game.string(args, "name");
            Library.checkFree();
            EditorStateManager.saveNow();
            CompletableFuture<Void> opening = new CompletableFuture<>();
            Game.inTick(() -> {
                try {
                    ReplayWorldExporter.exportAndOpen(name, mode);
                    opening.complete(null);
                } catch (Throwable t) {
                    opening.completeExceptionally(t);
                }
            });
            return opening;
        });
        Game.await(started, 120_000);
        boolean opened = Game.waitUntil(60_000, () -> {
            Minecraft minecraft = Minecraft.getInstance();
            return !Flashback.isInReplay() && minecraft.level != null && minecraft.player != null && minecraft.gui.overlay() == null && minecraft.gui.screen() == null;
        });
        if (!opened) {
            throw new ToolError("The world was made but it didn't open within a minute. Ask status what the game shows.");
        }
        return Game.message("The replay is closed and the world of this moment is open as a normal singleplayer world");
    }

    private static IntegratedServer server() {
        IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
        if (server == null) {
            throw new ToolError("This only works in a replay or a singleplayer world");
        }
        return server;
    }

    private static <T> T onServer(IntegratedServer server, Game.Call<T> call) throws Exception {
        if (Flashback.isExporting()) {
            throw new ToolError("A video is being exported, wait until it is done");
        }
        return Game.await(server.submit(Game.supplier(call)), 60_000);
    }

    /** The world the viewer is in. */
    private static ServerLevel level(IntegratedServer server, ResourceKey<Level> dimension) {
        ServerLevel level = server.getLevel(dimension);
        if (level == null) {
            throw new ToolError("The world is not loaded");
        }
        return level;
    }

    private static ResourceKey<Level> dimension() throws Exception {
        return Game.client(() -> Game.player().level().dimension());
    }

    // ---- Setting ----

    /** A block, and how it was written: that can have data in it, like the text of a sign. */
    private record Written(BlockState state, String text, boolean data) {}

    private static Written parse(String text) {
        try {
            BlockStateParser.BlockResult result = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, text, true);
            return new Written(result.blockState(), text, result.nbt() != null);
        } catch (CommandSyntaxException e) {
            throw new ToolError("'" + text + "' is not a block: " + e.getMessage());
        }
    }

    private static BlockPos pos(JsonObject operation, String name) {
        Vec3 vec = Game.vec(operation.get(name), name);
        return BlockPos.containing(vec);
    }

    private static final class Plan {
        final ServerLevel level;
        final Map<BlockPos, Written> blocks = new LinkedHashMap<>();

        Plan(ServerLevel level) {
            this.level = level;
        }

        BlockState at(BlockPos pos) {
            Written planned = this.blocks.get(pos);
            return planned != null ? planned.state : this.level.getBlockState(pos);
        }

        void set(int x, int y, int z, Written state) {
            if (y < this.level.getMinY() || y > this.level.getMaxY()) {
                return;
            }
            this.blocks.put(new BlockPos(x, y, z), state);
            if (this.blocks.size() > MAX_BLOCKS) {
                throw new ToolError("More than " + MAX_BLOCKS + " blocks at once, split it up");
            }
        }
    }

    private static void plan(Plan plan, JsonObject operation) {
        String op = Game.string(operation, "op", "set");
        Written state = parse(Game.string(operation, "block"));
        switch (op) {
            case "set" -> {
                if (Game.has(operation, "positions")) {
                    for (JsonElement element : operation.getAsJsonArray("positions")) {
                        BlockPos pos = BlockPos.containing(Game.vec(element, "positions"));
                        plan.set(pos.getX(), pos.getY(), pos.getZ(), state);
                    }
                } else {
                    BlockPos pos = pos(operation, "pos");
                    plan.set(pos.getX(), pos.getY(), pos.getZ(), state);
                }
            }
            case "fill", "hollow", "walls", "replace" -> {
                BlockPos a = pos(operation, "from");
                BlockPos b = pos(operation, "to");
                BlockPos min = BlockPos.min(a, b);
                BlockPos max = BlockPos.max(a, b);
                checkSize(min, max);
                String match = op.equals("replace") ? Game.string(operation, "match", null) : null;
                BlockState wanted = match == null ? null : parse(match).state;
                boolean exact = match != null && match.contains("[");
                for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
                    boolean side = pos.getX() == min.getX() || pos.getX() == max.getX() || pos.getZ() == min.getZ() || pos.getZ() == max.getZ();
                    boolean floor = pos.getY() == min.getY() || pos.getY() == max.getY();
                    boolean set = switch (op) {
                        case "hollow" -> side || floor;
                        case "walls" -> side;
                        case "replace" -> {
                            BlockState old = plan.at(pos);
                            yield wanted == null ? !old.isAir() : exact ? old == wanted : old.is(wanted.getBlock());
                        }
                        default -> true;
                    };
                    if (set) {
                        plan.set(pos.getX(), pos.getY(), pos.getZ(), state);
                    }
                }
            }
            case "sphere", "cylinder" -> {
                BlockPos center = pos(operation, "center");
                double radius = Game.number(operation, "radius", 0);
                if (!(radius > 0 && radius <= 128)) {
                    throw new ToolError("'radius' has to be between 0 and 128");
                }
                boolean hollow = Game.bool(operation, "hollow", false);
                int r = (int) Math.ceil(radius);
                boolean sphere = op.equals("sphere");
                int height = Math.max(1, Game.integer(operation, "height", 1));
                if (!sphere && height > 512) {
                    throw new ToolError("'height' can be 512 at most");
                }
                for (int y = sphere ? -r : 0; y <= (sphere ? r : height - 1); y++) {
                    for (int x = -r; x <= r; x++) {
                        for (int z = -r; z <= r; z++) {
                            double distance = Math.sqrt(x * x + z * z + (sphere ? y * y : 0));
                            if (distance <= radius + 0.25 && (!hollow || distance > radius - 0.75)) {
                                plan.set(center.getX() + x, center.getY() + y, center.getZ() + z, state);
                            }
                        }
                    }
                }
            }
            case "line" -> {
                Vec3 a = Vec3.atCenterOf(pos(operation, "from"));
                Vec3 b = Vec3.atCenterOf(pos(operation, "to"));
                int steps = (int) Math.ceil(a.distanceTo(b) * 2) + 1;
                if (steps > 20_000) {
                    throw new ToolError("The line is too long");
                }
                for (int i = 0; i <= steps; i++) {
                    BlockPos pos = BlockPos.containing(a.lerp(b, i / (double) steps));
                    plan.set(pos.getX(), pos.getY(), pos.getZ(), state);
                }
            }
            default -> throw new ToolError("Unknown op '" + op + "'");
        }
    }

    private static void checkSize(BlockPos min, BlockPos max) {
        long size = (max.getX() - min.getX() + 1L) * (max.getY() - min.getY() + 1L) * (max.getZ() - min.getZ() + 1L);
        if (size > MAX_BLOCKS) {
            throw new ToolError("That box has " + size + " blocks, " + MAX_BLOCKS + " is the most at once");
        }
    }

    private static JsonObject setBlocks(JsonObject args) throws Exception {
        if (!Game.has(args, "operations") || !args.get("operations").isJsonArray()) {
            throw new ToolError("'operations' has to be a list");
        }
        IntegratedServer server = server();
        ReplayServer replay = server instanceof ReplayServer r ? r : null;
        ResourceKey<Level> dimension = dimension();

        Game.PLAYHEAD.lock();
        try {
            int tick = 0;
            if (replay != null) {
                Game.editor();
                replay.replayPaused = true;
                tick = Game.has(args, "tick") ? Math.clamp(Game.integer(args, "tick"), 0, replay.getTotalReplayTicks()) : replay.getReplayTick();
                if (replay.getReplayTick() != tick || !Game.settled(replay)) {
                    Game.seek(replay, tick);
                }
            }

            int changed = onServer(server, () -> {
                Plan plan = new Plan(level(server, dimension));
                for (JsonElement element : args.getAsJsonArray("operations")) {
                    plan(plan, element.getAsJsonObject());
                }
                plan.blocks.entrySet().removeIf(entry -> !entry.getValue().data && plan.level.getBlockState(entry.getKey()) == entry.getValue().state);
                if (replay != null) {
                    JsonArray list = new JsonArray();
                    plan.blocks.forEach((pos, block) -> {
                        JsonArray at = Game.array(pos.getX(), pos.getY(), pos.getZ());
                        at.add(block.text);
                        list.add(at);
                    });
                    JsonObject build = new JsonObject();
                    build.add("blocks", list);
                    // Puts them into a build clip of the timeline
                    return list.isEmpty() ? 0 : BuildCommands.place(plan.level, BlockPos.ZERO, build);
                }
                for (Map.Entry<BlockPos, Written> entry : plan.blocks.entrySet()) {
                    // Neighbours stay as they are, as with /fill strict
                    plan.level.setBlock(entry.getKey(), entry.getValue().state, 2 | 16);
                }
                return plan.blocks.size();
            });
            if (changed == 0) {
                return Game.message("All of these blocks are like that already");
            }
            Game.frames(2);

            JsonObject json = new JsonObject();
            json.addProperty("ok", true);
            json.addProperty("changed_blocks", changed);
            if (replay != null) {
                json.addProperty("tick", tick);
                json.addProperty("note", "The blocks are in a build clip of the timeline that starts at or before this tick. history undo takes them back.");
            } else {
                json.addProperty("note", "In a singleplayer world this can't be undone with the history tool.");
            }
            return json;
        } finally {
            Game.PLAYHEAD.unlock();
        }
    }

    /** Builds the world of the current tick again from the recording, so blocks that were taken back are gone. */
    static void rebuildWorld(ReplayServer replay) throws Exception {
        int tick = replay.getReplayTick();
        boolean paused = replay.replayPaused;
        if (tick > 0) {
            Game.seek(replay, tick - 1);
        }
        Game.seek(replay, tick);
        replay.replayPaused = paused;
    }

    // ---- Reading ----

    private static JsonObject getBlocks(JsonObject args) throws Exception {
        IntegratedServer server = server();
        ResourceKey<Level> dimension = dimension();
        BlockPos from = pos(args, "from");
        BlockPos to = Game.has(args, "to") ? pos(args, "to") : from;
        BlockPos min = BlockPos.min(from, to);
        BlockPos max = BlockPos.max(from, to);
        boolean surface = Game.string(args, "mode", "blocks").equals("surface");
        long columns = (max.getX() - min.getX() + 1L) * (max.getZ() - min.getZ() + 1L);
        if (surface ? columns > 16_384 : columns * (max.getY() - min.getY() + 1L) > 32_768) {
            throw new ToolError("Too many at once: 32768 blocks, or 16384 columns for the surface, are the most");
        }

        return onServer(server, () -> {
            ServerLevel level = level(server, dimension);
            Map<BlockState, Integer> palette = new LinkedHashMap<>();
            JsonObject json = new JsonObject();
            json.add("min", Game.array(min.getX(), min.getY(), min.getZ()));
            json.add("max", Game.array(max.getX(), max.getY(), max.getZ()));
            if (surface) {
                JsonArray heights = new JsonArray();
                JsonArray tops = new JsonArray();
                for (int z = min.getZ(); z <= max.getZ(); z++) {
                    StringBuilder heightRow = new StringBuilder();
                    StringBuilder topRow = new StringBuilder();
                    for (int x = min.getX(); x <= max.getX(); x++) {
                        int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                        heightRow.append(heightRow.isEmpty() ? "" : " ").append(y);
                        topRow.append(topRow.isEmpty() ? "" : " ").append(index(palette, level.getBlockState(new BlockPos(x, y, z))));
                    }
                    heights.add(heightRow.toString());
                    tops.add(topRow.toString());
                }
                json.addProperty("format", "One row for each z from min to max, in it one number for each x");
                json.add("top_y", heights);
                json.add("top_block", tops);
            } else {
                JsonArray layers = new JsonArray();
                for (int y = min.getY(); y <= max.getY(); y++) {
                    JsonArray rows = new JsonArray();
                    for (int z = min.getZ(); z <= max.getZ(); z++) {
                        StringBuilder row = new StringBuilder();
                        for (int x = min.getX(); x <= max.getX(); x++) {
                            row.append(row.isEmpty() ? "" : " ").append(index(palette, level.getBlockState(new BlockPos(x, y, z))));
                        }
                        rows.add(row.toString());
                    }
                    JsonObject layer = new JsonObject();
                    layer.addProperty("y", y);
                    layer.add("rows", rows);
                    layers.add(layer);
                }
                json.addProperty("format", "Layers from the bottom up, one row for each z from min to max, in it one number for each x");
                json.add("layers", layers);
            }
            JsonArray names = new JsonArray();
            for (BlockState state : palette.keySet()) {
                names.add(BlockStateParser.serialize(state));
            }
            json.add("palette", names);
            return json;
        });
    }

    private static int index(Map<BlockState, Integer> palette, BlockState state) {
        return palette.computeIfAbsent(state, s -> palette.size());
    }

    // ---- Commands ----

    /** What the game writes in the chat: WorldEdit answers there and not where the command came from. */
    private static final List<String> CHAT = new ArrayList<>();

    private static List<String> chatSince(int from) {
        synchronized (CHAT) {
            return new ArrayList<>(CHAT.subList(Math.min(from, CHAT.size()), CHAT.size()));
        }
    }

    private static void listen() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) {
                synchronized (CHAT) {
                    CHAT.add(message.getString());
                }
            }
        });
    }

    private static JsonObject runCommand(JsonObject args) throws Exception {
        return command(Game.string(args, "command"), null, 0);
    }

    /** @param at the player stands there while the command runs, null for where it is */
    private static JsonObject command(String command, BlockPos at, long waitForAnswer) throws Exception {
        IntegratedServer server = server();
        int chat;
        synchronized (CHAT) {
            if (CHAT.size() > 5_000) {
                CHAT.clear();
            }
            chat = CHAT.size();
        }

        record Viewer(java.util.UUID uuid, Vec3 position, float yaw, float pitch) {}
        Viewer viewer = Game.client(() -> {
            LocalPlayer player = Game.player();
            return new Viewer(player.getUUID(), at == null ? player.position() : Vec3.atBottomCenterOf(at), player.getYRot(), player.getXRot());
        });

        List<String> output = new ArrayList<>();
        AtomicInteger succeeded = new AtomicInteger(-1);
        onServer(server, () -> {
            ServerPlayer player = server.getPlayerList().getPlayer(viewer.uuid);
            CommandSourceStack source = server.createCommandSourceStack().withSource(new CommandSource() {
                @Override
                public void sendSystemMessage(Component message) {
                    output.add(message.getString());
                }

                @Override
                public boolean acceptsSuccess() {
                    return true;
                }

                @Override
                public boolean acceptsFailure() {
                    return true;
                }

                @Override
                public boolean shouldInformAdmins() {
                    return false;
                }
            }).withPosition(viewer.position).withRotation(new Vec2(viewer.pitch, viewer.yaw))
                .withCallback((success, result) -> succeeded.set(success ? result : 0));
            if (player == null) {
                server.getCommands().performPrefixedCommand(source, command);
                return null;
            }
            Vec3 before = player.position();
            if (at != null) {
                player.setPos(viewer.position);
            }
            try {
                server.getCommands().performPrefixedCommand(source.withEntity(player).withLevel(player.level()), command);
            } finally {
                if (at != null) {
                    player.setPos(before);
                }
            }
            return null;
        });
        Game.frames(3);
        long end = System.currentTimeMillis() + waitForAnswer;
        // "(Please wait...)" comes in brackets
        while (System.currentTimeMillis() < end && output.isEmpty() && chatSince(chat).stream().allMatch(line -> line.startsWith("("))) {
            Thread.sleep(50);
        }
        for (String line : chatSince(chat)) {
            if (!output.contains(line)) {
                output.add(line);
            }
        }
        JsonObject json = new JsonObject();
        json.add("output", Game.strings(output));
        json.addProperty("result", succeeded.get());
        return json;
    }

    // ---- WorldEdit ----

    private static final long PATIENCE = 20_000;

    private static Path schematics() {
        return FabricLoader.getInstance().getGameDir().resolve("config/worldedit/schematics");
    }

    private static String schematic(JsonObject args) {
        String name = Game.string(args, "name");
        if (!name.matches("[\\w][\\w .-]*") || name.contains("..")) {
            throw new ToolError("The name of a schematic has only letters, digits, spaces, dots, - and _");
        }
        return name.replaceAll("\\.(schem|schematic)$", "");
    }

    private static Path findSchematic(String name) {
        for (String ending : new String[]{".schem", ".schematic"}) {
            Path file = schematics().resolve(name + ending);
            if (Files.isRegularFile(file)) {
                return file;
            }
        }
        return null;
    }

    private static JsonObject selection() throws Exception {
        IntegratedServer server = server();
        java.util.UUID viewer = Game.client(() -> Game.player().getUUID());
        int[] box = onServer(server, () -> {
            ServerPlayer player = server.getPlayerList().getPlayer(viewer);
            return player == null ? null : BuildCommands.selection(player);
        });
        JsonObject json = new JsonObject();
        if (box == null) {
            json.addProperty("selected", false);
            return json;
        }
        json.addProperty("selected", true);
        json.add("min", Game.array(box[0], box[1], box[2]));
        json.add("max", Game.array(box[3], box[4], box[5]));
        json.add("size", Game.array(box[3] - box[0] + 1, box[4] - box[1] + 1, box[5] - box[2] + 1));
        return json;
    }

    private static String text(BlockPos pos) {
        return pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    private static void select(BlockPos from, BlockPos to) throws Exception {
        command("//sel cuboid", null, 0);
        command("//pos1 " + text(from), null, 0);
        command("//pos2 " + text(to), null, 0);
    }

    private static JsonObject worldEdit(JsonObject args) throws Exception {
        if (!FabricLoader.getInstance().isModLoaded("worldedit")) {
            throw new ToolError("WorldEdit is not installed in this instance. set_blocks works without it.");
        }
        String action = Game.string(args, "action", "selection");
        if (!action.equals("schematics") && Game.has(args, "tick") && server() instanceof ReplayServer replay) {
            Game.PLAYHEAD.lock();
            try {
                replay.replayPaused = true;
                Game.seek(replay, Game.integer(args, "tick"));
            } finally {
                Game.PLAYHEAD.unlock();
            }
        }
        switch (action) {
            case "selection" -> {
                return selection();
            }
            case "select" -> {
                select(pos(args, "from"), pos(args, "to"));
                return selection();
            }
            case "command" -> {
                String text = Game.string(args, "command").replaceFirst("^/+", "");
                return command("//" + text, Game.has(args, "at") ? pos(args, "at") : null, 3_000);
            }
            case "schematics" -> {
                JsonArray names = new JsonArray();
                if (Files.isDirectory(schematics())) {
                    try (Stream<Path> files = Files.walk(schematics())) {
                        files.filter(file -> file.toString().matches(".*\\.(schem|schematic)$")).sorted()
                            .forEach(file -> names.add(schematics().relativize(file).toString().replace('\\', '/')));
                    }
                }
                JsonObject json = new JsonObject();
                json.addProperty("folder", schematics().toString());
                json.add("schematics", names);
                return json;
            }
            case "save" -> {
                String name = schematic(args);
                boolean overwrite = Game.bool(args, "overwrite", false);
                if (findSchematic(name) != null && !overwrite) {
                    throw new ToolError("There is a schematic called " + name + " already. Take another name, or overwrite when the user wants that.");
                }
                if (Game.has(args, "from")) {
                    select(pos(args, "from"), pos(args, "to"));
                }
                JsonObject box = selection();
                if (!box.get("selected").getAsBoolean()) {
                    throw new ToolError("Nothing is selected. Give from and to, or the user selects it with the wooden axe.");
                }
                // From its lowest corner, so paste puts that corner at 'at'
                long start = System.currentTimeMillis();
                JsonObject copied = command("//copy", BlockPos.containing(Game.vec(box.get("min"), "min")), PATIENCE);
                JsonObject saved = command("//schem save " + (overwrite ? "-f " : "") + name, null, PATIENCE);
                Path file = findSchematic(name);
                for (int i = 0; i < 40 && file == null; i++) {
                    Thread.sleep(50);
                    file = findSchematic(name);
                }
                if (file == null || Files.getLastModifiedTime(file).toMillis() < start - 2_000) {
                    throw new ToolError("It was not saved: " + copied.get("output") + " " + saved.get("output"));
                }
                box.addProperty("file", file.toString());
                return box;
            }
            case "paste" -> {
                String name = schematic(args);
                Path file = findSchematic(name);
                if (file == null) {
                    throw new ToolError("There is no schematic '" + name + "' in " + schematics());
                }
                BlockPos at = pos(args, "at");
                JsonObject loaded = command("//schem load \"" + file.getFileName() + "\"", null, PATIENCE);
                int turn = Game.integer(args, "rotate", 0);
                if (turn % 90 != 0) {
                    throw new ToolError("'rotate' has to be 90, 180 or 270");
                }
                if (turn != 0) {
                    command("//rotate " + turn, null, PATIENCE);
                }
                JsonObject pasted = command("//paste" + (Game.bool(args, "skip_air", true) ? " -a" : "") + " -s", at, PATIENCE);
                JsonObject json = new JsonObject();
                json.add("loaded", loaded.get("output"));
                json.add("pasted", pasted.get("output"));
                json.add("selection", selection());
                return json;
            }
            default -> throw new ToolError("'action' has to be selection, select, command, schematics, save or paste");
        }
    }
}
