package flashbackmcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.moulberry.flashback.FilePlayerSkin;
import com.moulberry.flashback.combo_options.GlowingOverride;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.skins.SkinDisguises;
import com.moulberry.flashback.skins.SkinLibrary;
import com.moulberry.flashback.state.EditorState;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Players and mobs of the replay: finding them, following them, and how they look. */
final class Entities {

    private Entities() {}

    static void register() {
        Bridge.add("list_entities", args -> Game.client(() -> list(args)));
        Bridge.add("track_positions", Entities::track);
        Bridge.add("entity_options", args -> Game.client(() -> options(args)));
        Bridge.add("skins", Entities::skins);
    }

    // ---- Finding ----

    static List<Entity> all() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            throw new ToolError("No world is loaded");
        }
        List<Entity> entities = new ArrayList<>();
        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (entity != minecraft.player) {
                entities.add(entity);
            }
        }
        Vec3 eye = Game.player().position();
        entities.sort(Comparator.comparingDouble(entity -> entity.distanceToSqr(eye)));
        return entities;
    }

    static String typeOf(Entity entity) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).getPath();
    }

    /** The name from the recording, also when the editor shows another one. */
    static String recordedName(Entity entity) {
        return entity instanceof Player player ? player.getGameProfile().name() : entity.getName().getString();
    }

    /** By UUID, number, name, or type: the nearest one to the camera then. */
    static Entity find(String what) {
        List<Entity> entities = all();
        for (Entity entity : entities) {
            if (entity.getUUID().toString().equalsIgnoreCase(what) || String.valueOf(entity.getId()).equals(what)) {
                return entity;
            }
        }
        List<Entity> named = entities.stream()
            .filter(entity -> entity.getName().getString().equalsIgnoreCase(what) || recordedName(entity).equalsIgnoreCase(what)).toList();
        List<Entity> players = named.stream().filter(Player.class::isInstance).toList();
        if (players.size() > 1) {
            // A take of the overdub has the name of whoever played it
            StringBuilder list = new StringBuilder();
            for (Entity player : players) {
                list.append("\n").append(player.getUUID()).append(" at ").append(Game.array(player.position()));
            }
            throw new ToolError("There are " + players.size() + " players called '" + what + "', give the UUID:" + list);
        }
        if (!named.isEmpty()) {
            return players.isEmpty() ? named.getFirst() : players.getFirst();
        }
        String type = what.toLowerCase(Locale.ROOT).replace("minecraft:", "").replace(' ', '_');
        for (Entity entity : entities) {
            if (typeOf(entity).equals(type)) {
                return entity;
            }
        }
        throw new ToolError("There is no entity '" + what + "' at this tick. Use list_entities to see who is there.");
    }

    /** A UUID is taken as it is, it may belong to somebody who isn't there at this tick. */
    static UUID uuidOf(String what) {
        try {
            return UUID.fromString(what);
        } catch (IllegalArgumentException e) {
            return find(what).getUUID();
        }
    }

    private static JsonObject list(JsonObject args) {
        String query = Game.string(args, "query", "").toLowerCase(Locale.ROOT);
        double radius = Game.number(args, "radius", Double.MAX_VALUE);
        int limit = Math.clamp(Game.integer(args, "limit", 40), 1, 500);
        Vec3 from = Game.has(args, "around") ? Cameras.target(args.get("around")) : Game.player().position();

        JsonArray entities = new JsonArray();
        int matching = 0;
        List<Entity> sorted = all();
        sorted.sort(Comparator.comparingDouble(entity -> entity.distanceToSqr(from)));
        for (Entity entity : sorted) {
            String name = recordedName(entity);
            String shown = entity.getName().getString();
            boolean matches = switch (query) {
                case "" -> true;
                case "players" -> entity instanceof Player;
                case "mobs" -> entity instanceof LivingEntity && !(entity instanceof Player);
                default -> (name + "\n" + shown).toLowerCase(Locale.ROOT).contains(query) || typeOf(entity).contains(query);
            };
            if (!matches || entity.position().distanceTo(from) > radius || matching++ >= limit) {
                continue;
            }
            JsonObject json = new JsonObject();
            json.addProperty("name", name);
            if (!shown.equals(name)) {
                json.addProperty("shown_as", shown);
            }
            json.addProperty("type", typeOf(entity));
            json.addProperty("uuid", entity.getUUID().toString());
            json.add("position", Game.array(entity.position()));
            json.addProperty("yaw", Game.round(Mth.wrapDegrees(entity.getYRot())));
            json.addProperty("pitch", Game.round(entity.getXRot()));
            json.addProperty("height", Game.round(entity.getBbHeight()));
            json.addProperty("distance", Game.round(entity.position().distanceTo(from)));
            if (entity.getVehicle() != null) {
                json.addProperty("rides", entity.getVehicle().getName().getString());
            }
            entities.add(json);
        }
        JsonObject json = new JsonObject();
        json.addProperty("matching", matching);
        json.add("entities", entities);
        return json;
    }

    /** Where entities are over time, read by playing through that part. The playhead goes back after it. */
    private static JsonObject track(JsonObject args) throws Exception {
        ReplayServer replay = Game.replay();
        Game.editor();
        int start = Math.clamp(Game.integer(args, "start", replay.getReplayTick()), 0, replay.getTotalReplayTicks());
        int end = Math.clamp(Game.integer(args, "end", replay.getTotalReplayTicks()), start, replay.getTotalReplayTicks());
        int step = Math.max(1, Game.integer(args, "step", Math.max(1, (end - start) / 20)));
        if ((end - start) / step > 400) {
            throw new ToolError("That would be more than 400 steps, use a bigger 'step'");
        }
        List<String> wanted = new ArrayList<>();
        if (!Game.has(args, "entities")) {
            throw new ToolError("'entities' is missing");
        }
        for (JsonElement element : args.getAsJsonArray("entities")) {
            wanted.add(element.getAsString());
        }

        JsonArray samples = new JsonArray();
        Game.PLAYHEAD.lock();
        try {
            int before = replay.getReplayTick();
            boolean paused = replay.replayPaused;
            UUID[] uuids = new UUID[wanted.size()];
            try {
                for (int tick = start; tick <= end; tick += step) {
                    Game.seek(replay, tick);
                    JsonObject sample = new JsonObject();
                    sample.addProperty("tick", tick);
                    Game.client(() -> {
                        for (int i = 0; i < uuids.length; i++) {
                            Entity entity = null;
                            try {
                                // Whoever was found first stays the one, also when another zombie is nearer later
                                entity = find(uuids[i] != null ? uuids[i].toString() : wanted.get(i));
                                uuids[i] = entity.getUUID();
                            } catch (ToolError ignored) {}
                            if (entity != null) {
                                JsonArray pose = Game.array(entity.position());
                                pose.add(Game.round(Mth.wrapDegrees(entity.getYRot())));
                                pose.add(Game.round(entity.getXRot()));
                                sample.add(wanted.get(i), pose);
                            }
                        }
                        return null;
                    });
                    samples.add(sample);
                }
            } finally {
                replay.goToReplayTick(before);
                Game.waitUntil(60_000, () -> Game.settled(replay));
                replay.replayPaused = paused;
            }
        } finally {
            Game.PLAYHEAD.unlock();
        }
        JsonObject json = new JsonObject();
        json.addProperty("format", "name: [x, y, z, yaw, pitch], left out when not there at that tick");
        json.add("samples", samples);
        return json;
    }

    // ---- How they look ----

    private static void toggle(Set<UUID> set, UUID uuid, JsonObject args, String name, boolean invert) {
        if (Game.has(args, name)) {
            if (Game.bool(args, name, false) != invert) {
                set.add(uuid);
            } else {
                set.remove(uuid);
            }
        }
    }

    private static <E extends Enum<E>> EnumSet<E> choices(Class<E> type, JsonElement list) {
        EnumSet<E> set = EnumSet.noneOf(type);
        for (JsonElement element : list.getAsJsonArray()) {
            set.add(Game.choice(type, element.getAsString()));
        }
        return set;
    }

    private static JsonObject options(JsonObject args) throws Exception {
        EditorState editor = Game.editor();
        UUID uuid = uuidOf(Game.string(args, "entity"));

        FilePlayerSkin skin = Game.has(args, "skin") && !args.get("skin").getAsString().isEmpty() ? skin(Game.string(args, "skin")) : null;
        EnumSet<EquipmentSlot> equipment = Game.has(args, "hide_equipment") ? choices(EquipmentSlot.class, args.get("hide_equipment")) : null;
        EnumSet<PlayerModelPart> parts = Game.has(args, "hide_skin_layers") ? choices(PlayerModelPart.class, args.get("hide_skin_layers")) : null;
        GlowingOverride glow = Game.has(args, "glow") ? switch (args.get("glow").getAsString()) {
            case "on", "true" -> GlowingOverride.FORCE_GLOW;
            case "off", "false" -> GlowingOverride.FORCE_NO_GLOW;
            case "recorded" -> GlowingOverride.DEFAULT;
            default -> throw new ToolError("'glow' has to be on, off or recorded");
        } : null;

        long stamp = editor.acquireWrite();
        try {
            if (Game.has(args, "skin")) {
                editor.skinOverride.remove(uuid);
                if (skin == null) {
                    editor.skinOverrideFromFile.remove(uuid);
                } else {
                    editor.skinOverrideFromFile.put(uuid, skin);
                }
            }
            if (Game.has(args, "name")) {
                String name = args.get("name").getAsString();
                if (name.isEmpty()) {
                    editor.nameOverride.remove(uuid);
                } else {
                    editor.nameOverride.put(uuid, name);
                }
            }
            if (glow != null) {
                if (glow == GlowingOverride.DEFAULT) {
                    editor.glowingOverride.remove(uuid);
                } else {
                    editor.glowingOverride.put(uuid, glow);
                }
            }
            toggle(editor.hideDuringExport, uuid, args, "hidden", false);
            toggle(editor.muteVoice, uuid, args, "mute_voice", false);
            toggle(editor.hideNametags, uuid, args, "show_nametag", true);
            toggle(editor.hideCape, uuid, args, "show_cape", true);
            toggle(editor.hideTeamPrefix, uuid, args, "show_team_prefix", true);
            toggle(editor.hideTeamSuffix, uuid, args, "show_team_suffix", true);
            toggle(editor.hideBelowName, uuid, args, "show_below_name", true);
            if (equipment != null) {
                editor.hiddenEquipment.put(uuid, equipment);
            }
            if (parts != null) {
                editor.hiddenModelParts.put(uuid, parts);
            }
            if (Game.has(args, "hear_from_here")) {
                editor.audioSourceEntity = Game.bool(args, "hear_from_here", false) ? uuid : null;
            }
            if (args.size() > 1) {
                editor.markDirty();
            }
        } finally {
            editor.release(stamp);
        }

        JsonObject json = new JsonObject();
        json.addProperty("uuid", uuid.toString());
        json.addProperty("name", editor.nameOverride.get(uuid));
        FilePlayerSkin now = editor.skinOverrideFromFile.get(uuid);
        json.addProperty("skin", now != null ? now.getPath() : editor.skinOverride.containsKey(uuid) ? editor.skinOverride.get(uuid).name() : null);
        json.addProperty("glow", String.valueOf(editor.glowingOverride.getOrDefault(uuid, GlowingOverride.DEFAULT)));
        json.addProperty("hidden", editor.hideDuringExport.contains(uuid));
        json.addProperty("show_nametag", !editor.hideNametags.contains(uuid));
        json.addProperty("show_cape", !editor.hideCape.contains(uuid));
        json.addProperty("mute_voice", editor.muteVoice.contains(uuid));
        json.addProperty("hidden_equipment", String.valueOf(editor.hiddenEquipment.get(uuid)));
        json.addProperty("hidden_skin_layers", String.valueOf(editor.hiddenModelParts.get(uuid)));
        json.addProperty("heard_from_here", uuid.equals(editor.audioSourceEntity));
        Entity entity = Minecraft.getInstance().level == null ? null : Minecraft.getInstance().level.getEntities().get(uuid);
        if (entity != null && !(entity instanceof Player) && skin != null && !SkinDisguises.canDisguise(entity)) {
            json.addProperty("note", "A " + typeOf(entity) + " can't wear a player skin, it will look as before");
        }
        return json;
    }

    private static FilePlayerSkin skin(String what) {
        for (SkinLibrary.Entry entry : SkinLibrary.getEntries()) {
            if (entry.name.equalsIgnoreCase(what)) {
                return new FilePlayerSkin(entry.path.toString());
            }
        }
        Path file;
        try {
            file = Path.of(what);
        } catch (RuntimeException e) {
            throw new ToolError("There is no skin '" + what + "'");
        }
        if (file.isAbsolute() && Files.isRegularFile(file) && what.toLowerCase(Locale.ROOT).endsWith(".png")) {
            return new FilePlayerSkin(file.toString());
        }
        throw new ToolError("There is no skin '" + what + "' in the library. Use the skins tool to search, or give the full path of a .png file.");
    }

    private static JsonObject skins(JsonObject args) throws Exception {
        String added = null;
        if (Game.has(args, "add_from_player")) {
            // Outside of the client thread: it asks Mojang's servers
            added = String.valueOf(SkinLibrary.addFromPlayerName(Game.string(args, "add_from_player")).get(30, TimeUnit.SECONDS));
        } else if (Game.has(args, "add_from_file")) {
            added = String.valueOf(SkinLibrary.addFromFile(Path.of(Game.string(args, "add_from_file"))));
        }
        String addedFile = added;
        return Game.client(() -> {
            if (addedFile != null) {
                SkinLibrary.reload();
            }
            String query = Game.string(args, "query", "").toLowerCase(Locale.ROOT);
            int limit = Math.clamp(Game.integer(args, "limit", 50), 1, 1000);
            JsonArray skins = new JsonArray();
            int matching = 0;
            for (SkinLibrary.Entry entry : SkinLibrary.getEntries()) {
                if ((entry.name.toLowerCase(Locale.ROOT).contains(query) || entry.category.toLowerCase(Locale.ROOT).contains(query)) && matching++ < limit) {
                    skins.add(entry.category + "/" + entry.name);
                }
            }
            JsonObject json = new JsonObject();
            json.addProperty("added", addedFile);
            json.add("categories", Game.strings(SkinLibrary.getCategories()));
            json.addProperty("matching", matching);
            json.add("skins", skins);
            return json;
        });
    }
}
