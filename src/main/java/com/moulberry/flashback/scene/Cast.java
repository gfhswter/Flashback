package com.moulberry.flashback.scene;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.datafixers.util.Pair;
import com.moulberry.flashback.FilePlayerSkin;
import com.moulberry.flashback.Flashback;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** The actors of the live scene that is open. Everything here is for the server thread unless it says otherwise. */
public final class Cast {
    public static final int MOST = 40;

    /** What an actor looks like: somebody's game profile, a skin file, or neither for the skin everybody starts with. */
    public record Look(@Nullable GameProfile wears, @Nullable String skinFile) {
        public static final Look NONE = new Look(null, null);
    }

    /** One of the cast; stays in it when the actor dies, so the next attempt has everybody again. */
    public static final class Member {
        public final UUID id;
        public final String name;
        private final Look look;
        private @Nullable Actor actor;

        private Member(UUID id, String name, Look look) {
            this.id = id;
            this.name = name;
            this.look = look;
        }

        public Look look() {
            return this.look;
        }

        /** Null while it is dead. */
        public @Nullable Actor actor() {
            return this.actor;
        }
    }

    /** A line about an actor, for the screen. */
    public record Line(String name, Order.@Nullable Kind doing, String target, float health) {}

    private record Saved(Member member, @Nullable CompoundTag data, Vec3 position, float yaw, float pitch, List<Order> orders) {}

    /** How everybody stood at one moment. */
    public static final class Memory {
        private final List<Saved> saved = new ArrayList<>();
    }

    private static final Map<UUID, Member> members = new LinkedHashMap<>();
    private static volatile List<Actor> actors = List.of();
    private static volatile List<Line> lines = List.of();
    // Any thread; the client draws with them, and they go into the project once the scene is saved
    private static final Map<UUID, FilePlayerSkin> skins = new ConcurrentHashMap<>();

    private Cast() {}

    /** Any thread: who is on the stage and alive. */
    public static List<Actor> actors() {
        return actors;
    }

    /** Any thread: everybody, with what they are doing. */
    public static List<Line> lines() {
        return lines;
    }

    /** Any thread: the skin file this actor wears. */
    public static @Nullable FilePlayerSkin skin(UUID id) {
        return skins.get(id);
    }

    /** Any thread. */
    static Map<UUID, FilePlayerSkin> skins() {
        return Map.copyOf(skins);
    }

    public static List<Member> members() {
        return List.copyOf(members.values());
    }

    /** By name, whatever the case; null when nobody is called that. */
    public static @Nullable Member member(String name) {
        for (Member member : members.values()) if (member.name.equalsIgnoreCase(name)) return member;
        return null;
    }

    static void clear() {
        members.clear();
        actors = List.of();
        lines = List.of();
        skins.clear();
    }

    private static void changed() {
        List<Actor> now = new ArrayList<>();
        for (Member member : members.values()) if (member.actor != null && member.actor.isAlive()) now.add(member.actor);
        actors = List.copyOf(now);
    }

    /** A name a player can have that nobody here has yet: "Bot", "Bot2", "Bot3"… */
    public static String freeName(MinecraftServer server, @Nullable String wanted) {
        String base = wanted == null ? "" : wanted.strip().replaceAll("[^A-Za-z0-9_]", "_");
        if (base.isEmpty()) base = "Aktor";
        if (base.length() > 16) base = base.substring(0, 16);
        String name = base;
        for (int i = 2; taken(server, name); i++) {
            String number = Integer.toString(i);
            name = base.substring(0, Math.min(base.length(), 16 - number.length())) + number;
        }
        return name;
    }

    private static boolean taken(MinecraftServer server, String name) {
        if (member(name) != null) return true;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) if (player.getGameProfile().name().equalsIgnoreCase(name)) return true;
        return false;
    }

    /** @param id who it is in the recording; null for somebody new */
    public static Member add(ServerLevel level, @Nullable UUID id, String name, Look look, Vec3 position, float yaw) {
        if (members.size() >= MOST) throw new IllegalStateException("There are already " + MOST + " actors");
        String free = freeName(level.getServer(), name);
        // The same name is the same actor in every attempt, and somebody else in another scene
        UUID uuid = id != null ? id : UUID.nameUUIDFromBytes(("flashback-actor:" + LiveScene.castKey() + ":" + free).getBytes(StandardCharsets.UTF_8));
        if (members.containsKey(uuid) || level.getServer().getPlayerList().getPlayer(uuid) != null) uuid = UUID.randomUUID();
        Member member = new Member(uuid, free, look);
        members.put(uuid, member);
        if (look.skinFile() != null) skins.put(uuid, new FilePlayerSkin(look.skinFile()));
        try {
            enter(member, level, position, yaw, 0);
        } catch (RuntimeException e) {
            members.remove(uuid);
            skins.remove(uuid);
            throw e;
        }
        changed();
        return member;
    }

    private static void enter(Member member, ServerLevel level, Vec3 position, float yaw, float pitch) {
        GameProfile wears = member.look.wears();
        GameProfile profile = wears == null ? new GameProfile(member.id, member.name) : new GameProfile(member.id, member.name, wears.properties());
        member.actor = Actor.join(level, profile, position, yaw, pitch);
    }

    /** Another look for somebody who is here already; everything else stays. */
    public static Member relook(Member member, Look look) {
        Member changed = new Member(member.id, member.name, look);
        Actor actor = member.actor;
        if (actor != null) {
            CompoundTag data = save(actor);
            List<Order> orders = actor.brain.remaining();
            ServerLevel level = actor.level();
            Vec3 position = actor.position();
            float yaw = actor.getYRot(), pitch = actor.getXRot();
            // Only the profile is part of joining; a skin file can be changed on the spot
            if (look.wears() != member.look.wears()) {
                actor.leave();
                enter(changed, level, position, yaw, pitch);
                load(changed.actor, data);
                changed.actor.put(position, yaw, pitch);
                changed.actor.brain.orders(orders);
                showEquipment(changed.actor);
            } else {
                changed.actor = actor;
            }
        }
        if (look.skinFile() != null) skins.put(member.id, new FilePlayerSkin(look.skinFile()));
        else skins.remove(member.id);
        members.replace(member.id, changed);
        changed();
        return changed;
    }

    public static void remove(Member member) {
        members.remove(member.id);
        skins.remove(member.id);
        if (member.actor != null) member.actor.leave();
        member.actor = null;
        changed();
    }

    /** The nearest floor somebody can stand on at this place, or the place itself. */
    public static Vec3 floor(ServerLevel level, Vec3 place) {
        Vec3 floor = new WalkGrid(level).ground(place.x, place.y, place.z, 12, 3);
        return floor == null ? place : floor;
    }

    public static void put(Member member, Vec3 position, float yaw) {
        if (member.actor != null) member.actor.put(position, yaw, 0);
    }

    // ---- Clothes ----

    /** An item written like in the give command: {@code diamond_sword} or {@code diamond_sword[enchantments={sharpness:5}]}. */
    public static ItemStack item(HolderLookup.Provider registries, String text, int count) {
        if (text.isBlank() || text.equals("air") || text.equals("none")) return ItemStack.EMPTY;
        try {
            ItemStack stack = new ItemParser(registries).parse(new StringReader(text.strip())).createItemStack(1);
            stack.setCount(Math.clamp(count, 1, stack.getMaxStackSize()));
            return stack;
        } catch (CommandSyntaxException e) {
            throw new IllegalArgumentException("No such item: " + text + " (" + e.getMessage() + ")");
        }
    }

    public static void equip(LivingEntity entity, EquipmentSlot slot, ItemStack stack) {
        entity.setItemSlot(slot, stack);
        // Worn on purpose: a mob doesn't lose it when it dies
        if (entity instanceof Mob mob) mob.setDropChance(slot, 0);
    }

    /** Shows what it wears right away: while the world holds still the game doesn't. */
    public static void showEquipment(LivingEntity entity) {
        List<Pair<EquipmentSlot, ItemStack>> worn = new ArrayList<>();
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            if (slot == EquipmentSlot.BODY || slot == EquipmentSlot.SADDLE) continue;
            worn.add(Pair.of(slot, entity.getItemBySlot(slot).copy()));
        }
        if (entity.level() instanceof ServerLevel level) {
            level.getChunkSource().sendToTrackingPlayers(entity, new ClientboundSetEquipmentPacket(entity.getId(), worn));
        }
    }

    // ---- Mobs ----

    public static Entity mob(ServerLevel level, EntityType<?> type, Vec3 position, float yaw, boolean baby, @Nullable String name) {
        Entity entity = type.create(level, EntitySpawnReason.COMMAND);
        if (entity == null) throw new IllegalArgumentException("It can't be spawned");
        entity.snapTo(position.x, position.y, position.z, yaw, 0);
        if (entity instanceof Mob mob) {
            mob.finalizeSpawn(level, level.getCurrentDifficultyAt(entity.blockPosition()), EntitySpawnReason.COMMAND, null);
            mob.setBaby(baby);
            mob.setPersistenceRequired();
            mob.setYHeadRot(yaw);
            mob.setYBodyRot(yaw);
        }
        if (name != null && !name.isBlank()) entity.setCustomName(Component.literal(name));
        if (!level.addFreshEntity(entity)) throw new IllegalStateException("It couldn't be put there");
        return entity;
    }

    // ---- Attempts ----

    private static CompoundTag save(Actor actor) {
        TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, actor.registryAccess());
        actor.saveWithoutId(output);
        CompoundTag data = output.buildResult();
        data.putInt("SelectedItemSlot", actor.getInventory().getSelectedSlot());
        return data;
    }

    private static void load(Actor actor, CompoundTag data) {
        try {
            actor.load(TagValueInput.create(ProblemReporter.DISCARDING, actor.registryAccess(), data.copy()));
        } catch (RuntimeException e) {
            Flashback.LOGGER.warn("Unable to bring back how {} was", actor.getGameProfile().name(), e);
        }
        actor.getInventory().setSelectedSlot(Math.clamp(data.getIntOr("SelectedItemSlot", 0), 0, 8));
        actor.deathTime = 0;
        if (actor.getHealth() <= 0) actor.setHealth(actor.getMaxHealth());
    }

    static Memory remember() {
        Memory memory = new Memory();
        for (Member member : members.values()) {
            Actor actor = member.actor;
            // Somebody who is dead before it starts isn't part of it
            if (actor == null || !actor.isAlive()) continue;
            memory.saved.add(new Saved(member, save(actor), actor.position(), actor.getYRot(), actor.getXRot(), actor.brain.remaining()));
        }
        return memory;
    }

    static void restore(ServerLevel level, Memory memory) {
        Map<UUID, Saved> wanted = new HashMap<>();
        for (Saved saved : memory.saved) wanted.put(saved.member().id, saved);
        for (Member member : members()) if (!wanted.containsKey(member.id)) remove(member);
        for (Saved saved : memory.saved) {
            Member member = members.getOrDefault(saved.member().id, saved.member());
            members.putIfAbsent(member.id, member);
            if (member.look.skinFile() != null) skins.putIfAbsent(member.id, new FilePlayerSkin(member.look.skinFile()));
            Actor actor = member.actor;
            if (actor == null || !actor.isAlive() || actor.isRemoved()) {
                if (actor != null) actor.leave();
                enter(member, level, saved.position(), saved.yaw(), saved.pitch());
                actor = member.actor;
            }
            if (saved.data() != null) load(actor, saved.data());
            actor.put(saved.position(), saved.yaw(), saved.pitch());
            actor.brain.orders(saved.orders());
            showEquipment(actor);
        }
        changed();
    }

    /** After every tick of the world. */
    static void tick() {
        boolean died = false;
        for (Member member : members.values()) {
            Actor actor = member.actor;
            if (actor != null && actor.isRemoved() && !actor.isAlive()) {
                // Nobody presses "respawn" for it
                actor.leave();
                member.actor = null;
                died = true;
            }
        }
        if (died || actors.stream().anyMatch(actor -> !actor.isAlive())) changed();
        List<Line> now = new ArrayList<>();
        for (Member member : members.values()) {
            Actor actor = member.actor;
            List<Order> orders = actor == null ? List.of() : actor.brain.remaining();
            Order order = orders.isEmpty() ? null : orders.getFirst();
            now.add(new Line(member.name, order == null ? null : order.kind, order == null || order.target == null ? "" : order.target.label(),
                actor == null ? 0 : actor.getHealth()));
        }
        lines = List.copyOf(now);
    }

    static String describe(@Nullable Order order) {
        return order == null ? "stay" : order.toString().toLowerCase(Locale.ROOT);
    }
}
