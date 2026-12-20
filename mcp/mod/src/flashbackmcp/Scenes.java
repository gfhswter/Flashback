package flashbackmcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.scene.Cast;
import com.moulberry.flashback.scene.LiveScene;
import com.moulberry.flashback.scene.Order;
import com.moulberry.flashback.skins.SkinLibrary;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** Live scenes: the world of a moment of the replay, played in by the user together with actors who take orders. */
final class Scenes {

    private static final Random RANDOM = new Random();

    private Scenes() {}

    static void register() {
        Bridge.add("live_scene", Scenes::scene);
        Bridge.add("actors", Scenes::actors);
        Bridge.add("spawn_mobs", Scenes::mobs);
    }

    // ---- The scene ----

    private static JsonObject scene(JsonObject args) throws Exception {
        switch (Game.string(args, "action")) {
            case "status" -> {}
            case "start" -> {
                GameType mode = Game.choice(GameType.class, Game.string(args, "gamemode", Flashback.getConfig().internal.sceneGameMode.getSerializedName()));
                Vec3 place = Game.has(args, "at") ? Game.client(() -> Cameras.target(args.get("at"))) : null;
                Game.client(() -> {
                    Game.replay();
                    try {
                        LiveScene.start(new LiveScene.Options(Game.string(args, "name", null), mode,
                            Game.bool(args, "recorded_become_actors", Flashback.getConfig().internal.sceneTakesCast), place,
                            Game.has(args, "yaw") ? (Float) (float) Game.number(args, "yaw", 0) : null));
                    } catch (IllegalStateException | IllegalArgumentException e) {
                        throw new ToolError(e.getMessage());
                    }
                    return null;
                });
                wait(LiveScene.Phase.STAGE, "The scene didn't open");
            }
            case "roll" -> {
                open();
                Game.client(() -> {
                    if (Minecraft.getInstance().gui.screen() instanceof PauseScreen) {
                        Minecraft.getInstance().gui.setScreen(null);
                    }
                    LiveScene.action();
                    return null;
                });
                wait(LiveScene.Phase.ROLLING, "It doesn't record");
            }
            case "hold" -> {
                if (LiveScene.phase() != LiveScene.Phase.ROLLING) {
                    throw new ToolError("Nothing is recorded now");
                }
                Game.client(() -> {
                    LiveScene.hold();
                    return null;
                });
            }
            case "retake" -> {
                if (LiveScene.phase() != LiveScene.Phase.ROLLING && LiveScene.phase() != LiveScene.Phase.HELD) {
                    throw new ToolError("Nothing was recorded yet that could be done again");
                }
                Game.client(() -> {
                    LiveScene.retake();
                    return null;
                });
                wait(LiveScene.Phase.STAGE, "Not everybody is back in their place");
            }
            case "finish" -> {
                open();
                if (LiveScene.recordedTicks() == 0) {
                    throw new ToolError("Nothing was recorded yet. Use roll first, or cancel to leave without a scene.");
                }
                Game.client(() -> {
                    LiveScene.finish();
                    return null;
                });
                wait(LiveScene.Phase.IDLE, "The scene isn't saved yet");
            }
            case "cancel" -> {
                if (LiveScene.recordedTicks() > 0 && !Game.bool(args, "sure", false)) {
                    throw new ToolError("This throws away what was recorded. Ask the user, then repeat it with sure.");
                }
                Game.client(() -> {
                    LiveScene.cancel();
                    return null;
                });
                wait(LiveScene.Phase.IDLE, "The replay isn't back yet");
            }
            default -> throw new ToolError("'action' has to be status, start, roll, hold, retake, finish or cancel");
        }
        return status();
    }

    private static void wait(LiveScene.Phase wanted, String otherwise) throws Exception {
        boolean[] began = new boolean[1];
        Game.waitUntil(240_000, () -> {
            LiveScene.Phase phase = LiveScene.phase();
            if (phase != LiveScene.Phase.IDLE) {
                began[0] = true;
            }
            return phase == wanted || began[0] && phase == LiveScene.Phase.IDLE;
        });
        if (LiveScene.phase() != wanted) {
            throw new ToolError(otherwise + (LiveScene.lastError().isEmpty() ? ", it is at " + LiveScene.phase() : ": " + LiveScene.lastError()));
        }
        if (wanted == LiveScene.Phase.IDLE) {
            if (!LiveScene.lastError().isEmpty()) {
                throw new ToolError(LiveScene.lastError());
            }
            Game.waitUntil(30_000, () -> {
                var replay = Flashback.getReplayServer();
                return replay != null && Game.settled(replay);
            });
        }
    }

    private static MinecraftServer open() {
        MinecraftServer server = LiveScene.server();
        if (server == null) {
            throw new ToolError("No live scene is open. Open a replay, go to the moment and use live_scene start.");
        }
        return server;
    }

    private static <T> T onStage(Game.Call<T> call) throws Exception {
        return Game.await(open().submit(Game.supplier(() -> {
            if (LiveScene.player() == null) {
                throw new ToolError("The player isn't in the world");
            }
            return call.get();
        })), 30_000);
    }

    private static JsonObject status() throws Exception {
        JsonObject json = new JsonObject();
        LiveScene.Phase phase = LiveScene.phase();
        json.addProperty("phase", phase.name().toLowerCase(Locale.ROOT));
        json.addProperty("what_now", switch (phase) {
            case IDLE -> "No live scene is open";
            case STAGE -> "The world holds still. The actors start with their orders at roll.";
            case ROLLING -> "It records, orders are followed at once";
            case HELD -> "Recording and the world stand still; new orders are followed from roll on";
            default -> "Wait a moment";
        });
        if (LiveScene.isActive()) {
            json.addProperty("name", LiveScene.name());
            json.addProperty("recorded_seconds", LiveScene.recordedTicks() / 20.0);
        }
        if (LiveScene.isOpen()) {
            json.add("cast", onStage(Scenes::cast));
        } else if (LiveScene.lastScene() != null) {
            LiveScene.Place last = LiveScene.lastScene();
            JsonObject saved = new JsonObject();
            saved.addProperty("name", last.name());
            saved.addProperty("recording", last.recording().getFileName().toString());
            saved.addProperty("project", last.replay().getParent().getFileName().toString());
            saved.addProperty("starts_at_tick", last.tick());
            json.add("last_saved", saved);
        }
        return json;
    }

    private static JsonObject cast() {
        ServerPlayer me = LiveScene.player();
        JsonObject json = new JsonObject();
        JsonObject user = new JsonObject();
        user.addProperty("name", me.getGameProfile().name());
        user.add("position", Game.array(me.position()));
        user.addProperty("yaw", Game.round(Mth.wrapDegrees(me.getYRot())));
        user.addProperty("health", me.getHealth());
        json.add("me", user);
        JsonArray actors = new JsonArray();
        for (Cast.Member member : Cast.members()) {
            JsonObject actor = new JsonObject();
            actor.addProperty("name", member.name);
            if (member.actor() == null) {
                actor.addProperty("dead", true);
            } else {
                actor.add("position", Game.array(member.actor().position()));
                actor.addProperty("health", member.actor().getHealth());
                actor.addProperty("doing", member.actor().brain.describe());
                JsonObject wears = new JsonObject();
                for (EquipmentSlot slot : List.of(EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND, EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)) {
                    var stack = member.actor().getItemBySlot(slot);
                    if (!stack.isEmpty()) {
                        wears.addProperty(slot.getName(), BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath());
                    }
                }
                actor.add("wears", wears);
            }
            actors.add(actor);
        }
        json.add("actors", actors);
        Map<String, Integer> mobs = new LinkedHashMap<>();
        for (Entity entity : me.level().getEntities(me, me.getBoundingBox().inflate(64))) {
            if (entity instanceof LivingEntity && !(entity instanceof Player)) {
                mobs.merge(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath(), 1, Integer::sum);
            }
        }
        JsonObject near = new JsonObject();
        mobs.forEach(near::addProperty);
        json.add("mobs_within_64_blocks", near);
        return json;
    }

    // ---- Actors ----

    private static JsonObject actors(JsonObject args) throws Exception {
        open();
        JsonObject spawn = Game.has(args, "spawn") ? args.getAsJsonObject("spawn") : null;
        // Where the user points is only known to their own game
        Vec3 crosshair = Game.client(Scenes::crosshair);
        List<Cast.Look> looks = new ArrayList<>();
        int count = spawn == null ? 0 : spawned(spawn);
        for (int i = 0; i < count; i++) {
            String skin = null;
            if (spawn.has("skins") && !spawn.getAsJsonArray("skins").isEmpty()) {
                JsonArray skins = spawn.getAsJsonArray("skins");
                skin = skins.get(i % skins.size()).getAsString();
            }
            looks.add(look(skin, looks));
        }
        Cast.Look newLook = Game.has(args, "skin") ? look(Game.string(args, "skin"), looks) : null;

        return onStage(() -> {
            ServerLevel level = LiveScene.player().level();
            Set<String> chosen = new HashSet<>();
            List<Cast.Member> who = new ArrayList<>();
            if (spawn != null) {
                who.addAll(spawn(level, spawn, count, looks, crosshair));
            }
            if (args.has("who") || spawn == null) {
                for (Cast.Member member : chosen(args)) {
                    if (chosen.add(member.name)) {
                        who.add(member);
                    }
                }
            }
            if (Game.bool(args, "remove", false)) {
                if (!args.has("who")) {
                    throw new ToolError("'who' has to say who leaves; \"all\" for everybody");
                }
                who.forEach(Cast::remove);
                return cast();
            }
            if (newLook != null) {
                who.replaceAll(member -> Cast.relook(member, newLook));
            }
            if (Game.has(args, "wear")) {
                for (Cast.Member member : who) {
                    if (member.actor() != null) {
                        wear(member.actor(), args.getAsJsonObject("wear"));
                        Cast.showEquipment(member.actor());
                    }
                }
            }
            if (Game.has(args, "move_to")) {
                Vec3 base = place(args.get("move_to"), crosshair);
                List<Vec3> places = formation(level, base, who.size(), Game.string(args, "formation", "group"));
                for (int i = 0; i < who.size(); i++) {
                    Cast.put(who.get(i), places.get(i), facing(args, places.get(i), crosshair));
                }
            }
            if (Game.has(args, "orders")) {
                order(args, who, crosshair);
            }
            return cast();
        });
    }

    private static int spawned(JsonObject spawn) {
        int names = spawn.has("names") ? spawn.getAsJsonArray("names").size() : 0;
        return Math.clamp(Game.integer(spawn, "count", Math.max(1, names)), 1, Cast.MOST);
    }

    private static List<Cast.Member> chosen(JsonObject args) {
        if (!args.has("who") || args.get("who").isJsonPrimitive() && args.get("who").getAsString().equalsIgnoreCase("all")) {
            return Cast.members();
        }
        List<String> names = new ArrayList<>();
        if (args.get("who").isJsonArray()) {
            args.getAsJsonArray("who").forEach(name -> names.add(name.getAsString()));
        } else {
            names.add(args.get("who").getAsString());
        }
        List<Cast.Member> members = new ArrayList<>();
        for (String name : names) {
            Cast.Member member = Cast.member(name);
            if (member == null) {
                throw new ToolError("There is no actor '" + name + "'. There are: " + String.join(", ", Cast.members().stream().map(other -> other.name).toList()));
            }
            members.add(member);
        }
        return members;
    }

    private static Vec3 crosshair() {
        Player player = Game.player();
        HitResult hit = player.pick(96, 1, false);
        if (!(hit instanceof BlockHitResult block) || hit.getType() == HitResult.Type.MISS) {
            Vec3 ahead = Vec3.directionFromRotation(0, player.getYRot());
            return player.position().add(ahead.scale(5));
        }
        // On top of what is pointed at, or right in front of a wall
        Vec3 out = block.getDirection().getUnitVec3();
        return block.getDirection().getAxis().isVertical() ? hit.getLocation() : hit.getLocation().add(out.scale(0.5));
    }

    private static Vec3 place(JsonElement where, Vec3 crosshair) {
        ServerPlayer me = LiveScene.player();
        if (where == null || where.isJsonNull()) {
            return crosshair;
        }
        if (where.isJsonArray()) {
            return Game.vec(where, "place");
        }
        String name = where.getAsString();
        Vec3 ahead = Vec3.directionFromRotation(0, me.getYRot());
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "crosshair", "here" -> crosshair;
            case "me" -> me.position();
            case "front" -> me.position().add(ahead.scale(4));
            case "behind" -> me.position().add(ahead.scale(-5));
            default -> entity(name).position();
        };
    }

    private static LivingEntity entity(String name) {
        ServerPlayer me = LiveScene.player();
        if (name.equalsIgnoreCase("me") || name.equalsIgnoreCase(me.getGameProfile().name())) {
            return me;
        }
        Cast.Member member = Cast.member(name);
        if (member != null) {
            if (member.actor() == null) {
                throw new ToolError(member.name + " is dead");
            }
            return member.actor();
        }
        LivingEntity nearest = null;
        for (Entity entity : me.level().getAllEntities()) {
            if (entity instanceof LivingEntity living && living.isAlive()
                && (entity.getUUID().toString().equalsIgnoreCase(name) || entity.getName().getString().equalsIgnoreCase(name))
                && (nearest == null || living.distanceToSqr(me) < nearest.distanceToSqr(me))) {
                nearest = living;
            }
        }
        if (nearest == null) {
            throw new ToolError("Nobody here is called '" + name + "'");
        }
        return nearest;
    }

    /** Free places to stand around a place, as far apart as people stand. */
    private static List<Vec3> formation(ServerLevel level, Vec3 base, int count, String formation) {
        ServerPlayer me = LiveScene.player();
        Vec3 view = base.subtract(me.position()).multiply(1, 0, 1);
        if (view.length() < 0.5) {
            view = Vec3.directionFromRotation(0, me.getYRot());
        }
        view = view.normalize();
        Vec3 aside = new Vec3(-view.z, 0, view.x);
        List<Vec3> places = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Vec3 wanted = switch (formation.toLowerCase(Locale.ROOT)) {
                case "line" -> base.add(aside.scale((i - (count - 1) / 2.0) * 1.7));
                case "column" -> base.add(view.scale(i * 1.7));
                case "circle" -> {
                    double radius = Math.max(2.5, count * 1.5 / (2 * Math.PI)), angle = 2 * Math.PI * i / count;
                    yield base.add(Math.cos(angle) * radius, 0, Math.sin(angle) * radius);
                }
                case "group" -> {
                    // A sunflower: everybody has room, and nobody sees a pattern
                    double radius = count == 1 ? 0 : 1.25 * Math.sqrt(i + 0.5), angle = i * 2.39996 + 0.7;
                    double nudge = count == 1 ? 0 : 0.25;
                    yield base.add(Math.cos(angle) * radius + (RANDOM.nextDouble() - 0.5) * nudge, 0, Math.sin(angle) * radius + (RANDOM.nextDouble() - 0.5) * nudge);
                }
                default -> throw new ToolError("'formation' has to be group, line, column or circle");
            };
            places.add(Cast.floor(level, wanted));
        }
        return places;
    }

    private static float facing(JsonObject args, Vec3 from, Vec3 crosshair) {
        if (Game.has(args, "yaw")) {
            return (float) Game.number(args, "yaw", 0);
        }
        Vec3 to = Game.has(args, "facing") ? place(args.get("facing"), crosshair) : LiveScene.player().position();
        if (to.subtract(from).horizontalDistance() < 0.1) {
            return LiveScene.player().getYRot();
        }
        return (float) Math.toDegrees(Math.atan2(-(to.x - from.x), to.z - from.z));
    }

    private static List<Cast.Member> spawn(ServerLevel level, JsonObject spawn, int count, List<Cast.Look> looks, Vec3 crosshair) {
        List<Vec3> places = formation(level, place(spawn.get("at"), crosshair), count, Game.string(spawn, "formation", "group"));
        JsonArray names = spawn.has("names") ? spawn.getAsJsonArray("names") : new JsonArray();
        List<Cast.Member> members = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String name = i < names.size() ? names.get(i).getAsString() : names.isEmpty() ? NAMES[(Cast.members().size()) % NAMES.length] : names.get(0).getAsString();
            members.add(Cast.add(level, null, name, looks.get(i), places.get(i), facing(spawn, places.get(i), crosshair)));
        }
        return members;
    }

    private static final String[] NAMES = {"Kuba", "Maja", "Olek", "Zosia", "Igor", "Lena", "Filip", "Nela", "Tymon", "Hania", "Borys", "Iga"};

    /** Client thread. A skin of the library, what somebody here looks like, or one that nobody wears yet. */
    private static Cast.Look look(String wanted, List<Cast.Look> taken) throws Exception {
        if (wanted != null && !wanted.isBlank()) {
            String name = wanted.strip();
            Cast.Look worn = onStage(() -> {
                if (name.equalsIgnoreCase("me") || name.equalsIgnoreCase(LiveScene.player().getGameProfile().name())) {
                    return new Cast.Look(LiveScene.player().getGameProfile(), null);
                }
                Cast.Member member = Cast.member(name);
                return member == null ? null : member.look();
            });
            if (worn != null) {
                return worn;
            }
        }
        return Game.client(() -> {
            List<SkinLibrary.Entry> entries = SkinLibrary.getEntries();
            if (wanted != null && !wanted.isBlank()) {
                SkinLibrary.Entry found = null;
                for (SkinLibrary.Entry entry : entries) {
                    if (entry.name.equalsIgnoreCase(wanted.strip())) {
                        found = entry;
                        break;
                    }
                    if (found == null && entry.name.toLowerCase(Locale.ROOT).contains(wanted.strip().toLowerCase(Locale.ROOT))) {
                        found = entry;
                    }
                }
                if (found == null) {
                    throw new ToolError("There is no skin '" + wanted + "' in the library, and nobody here is called that. The skins tool lists them.");
                }
                return new Cast.Look(null, found.path.toString());
            }
            Set<String> used = new HashSet<>();
            taken.forEach(look -> used.add(look.skinFile()));
            Cast.members().forEach(member -> used.add(member.look().skinFile()));
            List<String> free = entries.stream().map(entry -> entry.path.toString()).filter(path -> !used.contains(path)).toList();
            return free.isEmpty() ? Cast.Look.NONE : new Cast.Look(null, free.get(RANDOM.nextInt(free.size())));
        });
    }

    private static void wear(LivingEntity entity, JsonObject wear) {
        if (Game.has(wear, "set")) {
            String set = Game.string(wear, "set").toLowerCase(Locale.ROOT).replace("minecraft:", "");
            if (set.equals("gold")) {
                set = "golden";
            }
            boolean none = set.equals("none");
            Map<EquipmentSlot, String> pieces = Map.of(EquipmentSlot.HEAD, "_helmet", EquipmentSlot.CHEST, "_chestplate", EquipmentSlot.LEGS, "_leggings", EquipmentSlot.FEET, "_boots");
            for (var piece : pieces.entrySet()) {
                Cast.equip(entity, piece.getKey(), none ? net.minecraft.world.item.ItemStack.EMPTY : item(entity, set + piece.getValue(), 1));
            }
        }
        Map<String, EquipmentSlot> slots = Map.of("head", EquipmentSlot.HEAD, "chest", EquipmentSlot.CHEST, "legs", EquipmentSlot.LEGS, "feet", EquipmentSlot.FEET,
            "off_hand", EquipmentSlot.OFFHAND);
        slots.forEach((name, slot) -> {
            if (Game.has(wear, name)) {
                Cast.equip(entity, slot, item(entity, Game.string(wear, name, ""), 64));
            }
        });
        if (Game.has(wear, "hotbar")) {
            if (!(entity instanceof ServerPlayer player)) {
                throw new ToolError("Only actors have a hotbar");
            }
            JsonArray hotbar = wear.getAsJsonArray("hotbar");
            for (int i = 0; i < Math.min(9, hotbar.size()); i++) {
                if (!hotbar.get(i).isJsonNull()) {
                    player.getInventory().setItem(i, item(entity, hotbar.get(i).getAsString(), 64));
                }
            }
        }
        if (Game.has(wear, "hand")) {
            Cast.equip(entity, EquipmentSlot.MAINHAND, item(entity, Game.string(wear, "hand", ""), 64));
        }
    }

    private static net.minecraft.world.item.ItemStack item(LivingEntity entity, String text, int count) {
        try {
            return Cast.item(entity.registryAccess(), text, count);
        } catch (IllegalArgumentException e) {
            throw new ToolError(e.getMessage());
        }
    }

    // ---- Orders ----

    private static void order(JsonObject args, List<Cast.Member> who, Vec3 crosshair) {
        JsonArray list = args.getAsJsonArray("orders");
        // Everything is understood before anybody does anything
        List<List<Order>> perActor = new ArrayList<>();
        for (int i = 0; i < who.size(); i++) {
            List<Order> orders = new ArrayList<>();
            for (JsonElement element : list) {
                orders.add(order(element.getAsJsonObject(), crosshair, i, who.size()));
            }
            perActor.add(orders);
        }
        boolean then = Game.bool(args, "then", false);
        for (int i = 0; i < who.size(); i++) {
            if (who.get(i).actor() == null) {
                continue;
            }
            List<Order> orders = perActor.get(i);
            var brain = who.get(i).actor().brain;
            if (then) {
                brain.then(orders);
            } else if (!orders.isEmpty() && orders.stream().allMatch(Order::isGesture)) {
                orders.forEach(brain::gesture);
            } else {
                brain.orders(orders);
            }
        }
    }

    private static Order order(JsonObject json, Vec3 crosshair, int index, int count) {
        String name = Game.string(json, "do").toLowerCase(Locale.ROOT).replace(' ', '_');
        Order.Kind kind = Game.choice(Order.Kind.class, name);
        Order order = new Order(kind);
        ServerPlayer me = LiveScene.player();
        if (Game.has(json, "target")) {
            order.target = target(Game.string(json, "target"));
        } else if (switch (kind) { case FOLLOW, CHASE, ATTACK, FLEE, SHOOT -> true; default -> false; }) {
            order.target = new Order.Target(me.getUUID(), null, null, me.getGameProfile().name());
        }
        if (Game.has(json, "at") && switch (kind) { case BREAK, PLACE, USE_BLOCK -> false; default -> true; }) {
            Vec3 base = place(json.get("at"), crosshair);
            // Several who go to one place don't stand in each other
            order.place = kind == Order.Kind.GO ? formation(me.level(), base, count, Game.string(json, "formation", "group")).get(index) : base;
        }
        switch (kind) {
            case GO -> {
                if (order.place == null) {
                    throw new ToolError("'at' has to say where to go");
                }
            }
            case BREAK, PLACE, USE_BLOCK -> {
                Vec3 at = Game.has(json, "at") ? place(json.get("at"), crosshair) : crosshair;
                BlockPos pos = BlockPos.containing(at);
                // The place in front of a block was pointed at, not the block
                if (kind != Order.Kind.PLACE && me.level().getBlockState(pos).isAir()) {
                    BlockPos near = null;
                    for (BlockPos other : BlockPos.betweenClosed(pos.offset(-1, -1, -1), pos.offset(1, 1, 1))) {
                        if (!me.level().getBlockState(other).isAir() && (near == null || Vec3.atCenterOf(other).distanceToSqr(at) < Vec3.atCenterOf(near).distanceToSqr(at))) {
                            near = other.immutable();
                        }
                    }
                    pos = near == null ? pos : near;
                }
                order.block = pos;
                if (kind == Order.Kind.PLACE) {
                    try {
                        order.state = BlockStateParser.parseForBlock(me.level().registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK),
                            Game.string(json, "block"), false).blockState();
                    } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                        throw new ToolError("There is no block '" + Game.string(json, "block") + "'");
                    }
                }
            }
            case SAY -> order.text = Game.string(json, "text");
            default -> {}
        }
        if (Game.has(json, "yaw")) {
            order.yaw = (float) Game.number(json, "yaw", 0);
        }
        if (Game.has(json, "pace")) {
            order.gait = switch (Game.string(json, "pace").toLowerCase(Locale.ROOT)) {
                case "sneak" -> Order.Gait.SNEAK;
                case "walk" -> Order.Gait.WALK;
                case "run" -> Order.Gait.SPRINT;
                default -> throw new ToolError("'pace' has to be sneak, walk or run");
            };
        }
        order.distance = Math.max(0, Game.number(json, "distance", 0));
        boolean forever = Game.has(json, "times") && Game.integer(json, "times", 1) == 0;
        order.count = kind == Order.Kind.SELECT ? Math.clamp(Game.integer(json, "slot", 1), 1, 9) - 1
            : kind == Order.Kind.SHOOT ? Game.integer(json, "times", 0)
            : forever ? 0 : Math.max(1, Game.integer(json, "times", kind == Order.Kind.DANCE ? 5 : 1));
        order.ticks = (int) Math.max(0, Math.round(Game.number(json, "seconds", 0) * 20));
        if (order.ticks > 0 && kind.ordinal() >= Order.Kind.JUMP.ordinal() && !Game.has(json, "times") && kind != Order.Kind.USE && kind != Order.Kind.LOOK) {
            order.count = 0;
        }
        order.hit = Game.bool(json, "hit", false);
        order.safe = Game.bool(json, "harmless", false);
        return order;
    }

    private static Order.Target target(String name) {
        Order.Target.Group group = switch (name.toLowerCase(Locale.ROOT)) {
            case "animals" -> Order.Target.Group.ANIMALS;
            case "monsters" -> Order.Target.Group.MONSTERS;
            case "mobs" -> Order.Target.Group.MOBS;
            case "actors" -> Order.Target.Group.ACTORS;
            default -> null;
        };
        if (group != null) {
            return new Order.Target(null, null, group, name.toLowerCase(Locale.ROOT));
        }
        EntityType<?> type = type(name);
        if (type != null && Cast.member(name) == null) {
            return new Order.Target(null, type, null, BuiltInRegistries.ENTITY_TYPE.getKey(type).getPath());
        }
        LivingEntity entity = entity(name);
        return new Order.Target(entity.getUUID(), null, null, entity.getName().getString());
    }

    private static EntityType<?> type(String name) {
        Identifier id = Identifier.tryParse(name.toLowerCase(Locale.ROOT).strip().replace(' ', '_'));
        if (id == null) {
            return null;
        }
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
        if (type == null && id.getPath().endsWith("s")) {
            // "pigs"
            type = BuiltInRegistries.ENTITY_TYPE.getOptional(id.withPath(id.getPath().substring(0, id.getPath().length() - 1))).orElse(null);
        }
        return type;
    }

    // ---- Mobs ----

    private static JsonObject mobs(JsonObject args) throws Exception {
        open();
        Vec3 crosshair = Game.client(Scenes::crosshair);
        return onStage(() -> {
            ServerLevel level = LiveScene.player().level();
            EntityType<?> type = type(Game.string(args, "type"));
            if (type == null) {
                throw new ToolError("There is no mob '" + Game.string(args, "type") + "'");
            }
            if (type == net.minecraft.world.entity.EntityTypes.PLAYER) {
                throw new ToolError("Players are actors, use the actors tool");
            }
            if (Game.bool(args, "remove", false)) {
                List<Entity> gone = new ArrayList<>();
                for (Entity entity : level.getAllEntities()) {
                    if (entity.getType() == type) {
                        gone.add(entity);
                    }
                }
                gone.forEach(Entity::discard);
                return cast();
            }
            int count = Math.clamp(Game.integer(args, "count", 1), 1, 50);
            List<Vec3> places = formation(level, place(args.get("at"), crosshair), count, Game.string(args, "formation", "group"));
            for (Vec3 place : places) {
                float yaw = Game.has(args, "facing") || Game.has(args, "yaw") ? facing(args, place, crosshair) : RANDOM.nextFloat() * 360;
                Entity entity;
                try {
                    entity = Cast.mob(level, type, place, yaw, Game.bool(args, "baby", false), Game.string(args, "name", null));
                } catch (IllegalStateException | IllegalArgumentException e) {
                    throw new ToolError(e.getMessage());
                }
                if (Game.has(args, "wear") && entity instanceof LivingEntity living) {
                    wear(living, args.getAsJsonObject("wear"));
                    Cast.showEquipment(living);
                }
            }
            return cast();
        });
    }
}
