package com.moulberry.flashback.overdub;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.PropertyMap;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.FlashbackGson;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Versioned, compressed sidecars kept outside replay archives and committed with an atomic rename. A take of any length
 * is written while it is recorded and read in parts while it plays ({@link OverdubFrames}).
 */
public final class OverdubStore {
    // Takes of older versions are one compressed tag: 1, and 2 with entity and actor data saved against the frame before.
    // 3 is a file of pages (OverdubFrames), each with its data saved like that
    private static final int VERSION = 3;
    private static final long MAX_COMPRESSED_BYTES = 128L * 1024 * 1024;
    private static final long MAX_UNCOMPRESSED_BYTES = 512L * 1024 * 1024;
    private static final int MAX_ENTITIES_PER_FRAME = 16384;
    private static final int MAX_BLOCKS_PER_FRAME = 2_000_000;
    private static final String SUFFIX = ".nbt.gz";
    // A take being recorded, next to where it is saved when it is done
    private static final String PART_SUFFIX = ".part";
    // Another game could still be recording into it
    private static final long LEFTOVER_AGE_MILLIS = 30_000;

    private OverdubStore() {}

    public static Path path(UUID replayUuid, UUID id) {
        return directory(replayUuid).resolve(id + SUFFIX);
    }

    /** Where a take is while it is recorded. The folder is made if it isn't there. */
    private static Path partPath(UUID replayUuid, UUID id) throws IOException {
        Path directory = directory(replayUuid);
        Files.createDirectories(directory.getParent());
        rejectSymbolicLink(directory.getParent());
        Files.createDirectories(directory);
        rejectSymbolicLink(directory);
        Path part = directory.resolve(id + PART_SUFFIX);
        rejectSymbolicLink(part);
        return part;
    }

    /** The frames of a take that begins now; {@link #save} of the take with them makes it a saved one. */
    static OverdubFrames record(UUID replayUuid, UUID id, GameProfile profile, String name, int startTick, long createdAtMillis,
                                String dimension, @org.jetbrains.annotations.Nullable UUID replacedPlayer) throws IOException {
        return OverdubFrames.create(partPath(replayUuid, id), header(replayUuid, id, profile, name, startTick, createdAtMillis, dimension, replacedPlayer));
    }

    /** Throws away a take that was recorded but won't be saved. */
    static void discard(OverdubTake take) {
        if (take.frames() instanceof OverdubFrames frames) frames.discard();
    }

    // DevBridge only: how many of the next saves fail on purpose, so tests can reach the failed-save state
    private static final java.util.concurrent.atomic.AtomicInteger devFailingSaves = new java.util.concurrent.atomic.AtomicInteger();

    public static void devFailNextSaves(int count) {
        devFailingSaves.set(Math.max(0, count));
    }

    public static void save(OverdubTake take) throws IOException {
        if (devFailingSaves.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw new IOException("Simulated save failure (DevBridge)");
        }
        Path destination = path(take.replayUuid(), take.id());
        rejectSymbolicLink(destination);
        if (take.frames() instanceof OverdubFrames recorded) {
            // Most of it is in the file already, written while it was recorded
            recorded.finish(destination);
            return;
        }
        OverdubFrames frames = OverdubFrames.create(partPath(take.replayUuid(), take.id()), header(take.replayUuid(), take.id(),
            take.profile(), take.name(), take.startTick(), take.createdAtMillis(), take.dimension(), take.replacedPlayer()));
        try {
            take.frames().forEach(frames::append);
            frames.finish(destination);
        } finally {
            frames.discard();
        }
    }

    public static OverdubTake load(UUID replayUuid, UUID id) throws IOException {
        Path file = path(replayUuid, id);
        rejectSymbolicLink(file.getParent().getParent());
        rejectSymbolicLink(file.getParent());
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing overdub sidecar: " + id);
        try {
            OverdubTake take = read(file);
            if (!take.replayUuid().equals(replayUuid) || !take.id().equals(id)) {
                throw new IOException("Overdub sidecar identity does not match its location");
            }
            return take;
        } catch (RuntimeException exception) {
            throw new IOException("Invalid overdub sidecar: " + id, exception);
        }
    }

    private static OverdubTake read(Path file) throws IOException {
        if (OverdubFrames.isPaged(file)) {
            OverdubFrames.Opened opened = OverdubFrames.open(file);
            if (opened.header().getIntOr("version", -1) != VERSION) throw new IOException("Unsupported overdub sidecar version");
            return decodeHeader(opened.header(), opened.frames());
        }
        if (Files.size(file) > MAX_COMPRESSED_BYTES) throw new IOException("Oversized overdub sidecar: " + file);
        return decode(NbtIo.readCompressed(file, NbtAccounter.create(MAX_UNCOMPRESSED_BYTES)));
    }

    /**
     * Copies a saved take into the project of a copied recording. A take names the recording it belongs to (and
     * {@link #load} refuses one that names another), so the copy names {@code replayUuid}. The rest is kept as it is.
     */
    public static void copyForReplay(Path from, Path to, UUID replayUuid) throws IOException {
        rejectSymbolicLink(from);
        if (!Files.isRegularFile(from, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing overdub sidecar: " + from);
        boolean paged = OverdubFrames.isPaged(from);
        if (!paged && Files.size(from) > MAX_COMPRESSED_BYTES) throw new IOException("Oversized overdub sidecar: " + from);
        CompoundTag root = null;
        try {
            if (!paged) root = NbtIo.readCompressed(from, NbtAccounter.create(MAX_UNCOMPRESSED_BYTES));
        } catch (RuntimeException exception) {
            throw new IOException("Invalid overdub sidecar: " + from, exception);
        }
        Path directory = to.getParent();
        Files.createDirectories(directory);
        rejectSymbolicLink(directory);
        Path temporary = Files.createTempFile(directory, "copy-", ".tmp");
        try {
            if (paged) {
                OverdubFrames.copy(from, temporary, header -> header.putString("replay", replayUuid.toString()));
            } else {
                root.putString("replay", replayUuid.toString());
                NbtIo.writeCompressed(root, temporary);
            }
            Files.move(temporary, to, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Recover successfully saved takes even if the editor closed before its scene was saved. */
    public static List<OverdubTake.Reference> list(UUID replayUuid) throws IOException {
        return list(replayUuid, Set.of());
    }

    /**
     * @param skip takes that are already known, their files aren't read
     */
    public static List<OverdubTake.Reference> list(UUID replayUuid, Set<UUID> skip) throws IOException {
        Path directory = directory(replayUuid);
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        rejectSymbolicLink(directory);
        recoverUnfinished(directory);
        List<OverdubTake> takes = new ArrayList<>();
        try (var files = Files.list(directory)) {
            for (Path file : files.filter(path -> path.getFileName().toString().endsWith(SUFFIX)).toList()) {
                String name = file.getFileName().toString();
                try {
                    UUID id = UUID.fromString(name.substring(0, name.length() - SUFFIX.length()));
                    if (skip.contains(id)) {
                        continue;
                    }
                    takes.add(load(replayUuid, id));
                } catch (IOException | IllegalArgumentException exception) {
                    Flashback.LOGGER.warn("Ignoring unreadable overdub sidecar {}", file, exception);
                }
            }
        }
        takes.sort(Comparator.comparingLong(OverdubTake::createdAtMillis));
        return takes.stream().map(OverdubTake.Reference::new).toList();
    }

    private static final Set<UUID> UNFINISHED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** True for a take that this game found half recorded, after a crash. */
    public static boolean wasUnfinished(UUID id) {
        return UNFINISHED.contains(id);
    }

    /** Takes that were being recorded when the game crashed or was closed become saved ones. */
    private static void recoverUnfinished(Path directory) throws IOException {
        List<Path> parts;
        try (var files = Files.list(directory)) {
            parts = files.filter(path -> path.getFileName().toString().endsWith(PART_SUFFIX)).toList();
        }
        for (Path part : parts) {
            try {
                if (OverdubFrames.isActive(part) || Files.isSymbolicLink(part)
                    || System.currentTimeMillis() - Files.getLastModifiedTime(part).toMillis() < LEFTOVER_AGE_MILLIS) continue;
                String name = part.getFileName().toString();
                UUID id = UUID.fromString(name.substring(0, name.length() - PART_SUFFIX.length()));
                if (OverdubFrames.recover(part, directory.resolve(id + SUFFIX))) {
                    UNFINISHED.add(id);
                    Flashback.LOGGER.info("Recovered the unfinished overdub take {}", id);
                } else {
                    Files.delete(part);
                }
            } catch (IOException | RuntimeException exception) {
                Flashback.LOGGER.warn("Unable to recover the unfinished overdub take {}", part, exception);
            }
        }
    }

    /** The takes of a recording or a project ({@code replayUuid} is the project's then), next to its replays and editor states. */
    static Path directory(UUID replayUuid) {
        return Flashback.getDataDirectory().resolve("overdubs").resolve(replayUuid.toString());
    }

    private static void rejectSymbolicLink(Path path) throws IOException {
        if (Files.isSymbolicLink(path)) {
            throw new IOException("Overdub storage may not use symbolic links: " + path);
        }
    }

    private static CompoundTag header(UUID replayUuid, UUID id, @org.jetbrains.annotations.Nullable GameProfile profile, String name, int startTick,
                                      long createdAtMillis, String dimension, @org.jetbrains.annotations.Nullable UUID replacedPlayer) {
        CompoundTag root = new CompoundTag();
        root.putInt("version", VERSION);
        root.putString("replay", replayUuid.toString());
        root.putString("id", id.toString());
        if (profile != null) {
            root.putString("actor", profile.id().toString());
            root.putString("profileName", profile.name());
            root.putString("properties", FlashbackGson.COMPRESSED.toJson(profile.properties(), PropertyMap.class));
        }
        root.putString("name", name);
        root.putInt("start", startTick);
        root.putLong("created", createdAtMillis);
        root.putString("dimension", dimension);
        if (replacedPlayer != null) root.putString("replaced", replacedPlayer.toString());
        return root;
    }

    /** The first of these frames has all its data, the others what changed since the frame before. */
    static ListTag encodeFrames(List<OverdubTake.Frame> source) {
        ListTag frames = new ListTag();
        // The recorder keeps one copy of data that did not change, the file does the same
        CompoundTag previousActorData = null;
        java.util.Map<UUID, CompoundTag> previousEntities = new java.util.HashMap<>();
        for (OverdubTake.Frame frame : source) {
            CompoundTag tag = new CompoundTag();
            tag.putInt("tick", frame.tick());
            if (frame.actor() != null) {
                CompoundTag actorTag = encodeActor(frame.actor());
                CompoundTag data = frame.actor().data();
                if (previousActorData != null) {
                    actorTag.remove("data");
                    if (same(data, previousActorData)) actorTag.putBoolean("sameData", true);
                    else actorTag.put("dataDelta", delta(data, previousActorData));
                }
                previousActorData = data;
                tag.put("actor", actorTag);
            }
            ListTag blocks = new ListTag();
            for (OverdubTake.BlockChange block : frame.blocks()) {
                CompoundTag blockTag = new CompoundTag();
                blockTag.putString("dimension", block.dimension());
                blockTag.putLong("position", block.position());
                blockTag.put("state", block.state());
                if (block.blockEntity() != null) {
                    blockTag.put("blockEntity", block.blockEntity());
                }
                blocks.add(blockTag);
            }
            tag.put("blocks", blocks);
            ListTag entities = new ListTag();
            java.util.Map<UUID, CompoundTag> present = new java.util.HashMap<>();
            for (OverdubTake.EntityFrame entity : frame.entities()) {
                CompoundTag entityTag = new CompoundTag();
                entityTag.putString("dimension", entity.dimension());
                entityTag.putString("uuid", entity.uuid().toString());
                CompoundTag previous = previousEntities.get(entity.uuid());
                if (previous == null) entityTag.put("data", entity.data());
                else if (same(entity.data(), previous)) entityTag.putBoolean("same", true);
                else entityTag.put("delta", delta(entity.data(), previous));
                present.put(entity.uuid(), entity.data());
                entities.add(entityTag);
            }
            previousEntities = present;
            tag.put("entities", entities);
            if (!frame.reactions().isEmpty()) {
                ListTag reactions = new ListTag();
                for (OverdubTake.Reaction reaction : frame.reactions()) {
                    CompoundTag reactionTag = new CompoundTag();
                    reactionTag.putLong("most", reaction.uuid().getMostSignificantBits());
                    reactionTag.putLong("least", reaction.uuid().getLeastSignificantBits());
                    if (reaction.dx() != 0) reactionTag.putDouble("x", reaction.dx());
                    if (reaction.dy() != 0) reactionTag.putDouble("y", reaction.dy());
                    if (reaction.dz() != 0) reactionTag.putDouble("z", reaction.dz());
                    if (reaction.hurtTime() != 0) reactionTag.putInt("hurt", reaction.hurtTime());
                    if (reaction.deathTime() != 0) reactionTag.putInt("death", reaction.deathTime());
                    reactionTag.putFloat("health", reaction.health());
                    if (reaction.placed()) {
                        reactionTag.putDouble("px", reaction.x());
                        reactionTag.putDouble("py", reaction.y());
                        reactionTag.putDouble("pz", reaction.z());
                    }
                    if (reaction.totemHand() != 0) reactionTag.putInt("totem", reaction.totemHand());
                    reactions.add(reactionTag);
                }
                tag.put("reactions", reactions);
            }
            frames.add(tag);
        }
        return frames;
    }

    private static boolean same(CompoundTag data, @org.jetbrains.annotations.Nullable CompoundTag previous) {
        return previous != null && (data == previous || data.equals(previous));
    }

    /** The entries of {@code data} that differ from {@code previous} ("set") and the keys it no longer has ("removed"). */
    static CompoundTag delta(CompoundTag data, CompoundTag previous) {
        CompoundTag set = new CompoundTag();
        for (String key : data.keySet()) {
            Tag value = data.get(key);
            Tag old = previous.get(key);
            if (old != value && (old == null || !old.equals(value))) set.put(key, value);
        }
        ListTag removed = new ListTag();
        for (String key : previous.keySet()) {
            if (!data.contains(key)) removed.add(net.minecraft.nbt.StringTag.valueOf(key));
        }
        CompoundTag delta = new CompoundTag();
        delta.put("set", set);
        if (!removed.isEmpty()) delta.put("removed", removed);
        return delta;
    }

    /** About what {@link #delta} would add to the file, without building it (recorder, every tick). */
    static long deltaSize(CompoundTag data, CompoundTag previous) {
        // Counted like Tag.sizeInBytes: the delta compound with its "set" compound, 64 bytes and the key per entry
        long size = 168;
        boolean anyRemoved = false;
        for (String key : data.keySet()) {
            Tag value = data.get(key);
            Tag old = previous.get(key);
            if (old != value && (old == null || !old.equals(value))) size += 64 + 2L * key.length() + value.sizeInBytes();
        }
        for (String key : previous.keySet()) {
            if (!data.contains(key)) {
                size += 44 + 2L * key.length();
                anyRemoved = true;
            }
        }
        return anyRemoved ? size + 120 : size;
    }

    /** {@code previous} with a {@link #delta} applied; unchanged entries are the same instances as in previous. */
    static CompoundTag applyDelta(CompoundTag previous, CompoundTag delta) throws IOException {
        CompoundTag data = new CompoundTag();
        for (String key : previous.keySet()) data.put(key, previous.get(key));
        for (Tag removed : delta.getListOrEmpty("removed")) {
            data.remove(removed.asString().orElseThrow(() -> new IOException("Invalid overdub delta")));
        }
        CompoundTag set = requiredCompound(delta, "set");
        for (String key : set.keySet()) data.put(key, set.get(key));
        return data;
    }

    /**
     * Recorder: {@code data} with its entries that equal {@code previous}'s replaced by previous's instances, so
     * frames of a moving mob share everything except what changed.
     */
    static CompoundTag share(CompoundTag data, CompoundTag previous) {
        for (String key : List.copyOf(data.keySet())) {
            Tag old = previous.get(key);
            if (old != null && old != data.get(key) && old.equals(data.get(key))) data.put(key, old);
        }
        return data;
    }

    public static CompoundTag encodeActor(OverdubTake.ActorFrame actor) {
        CompoundTag tag = new CompoundTag();
        tag.putDouble("x", actor.x());
        tag.putDouble("y", actor.y());
        tag.putDouble("z", actor.z());
        tag.putFloat("yaw", actor.yaw());
        tag.putFloat("pitch", actor.pitch());
        tag.putFloat("headYaw", actor.headYaw());
        tag.putString("pose", actor.pose());
        tag.putBoolean("ground", actor.onGround());
        tag.putBoolean("sprint", actor.sprinting());
        tag.putBoolean("crouch", actor.crouching());
        tag.putBoolean("swim", actor.swimming());
        tag.putBoolean("fly", actor.fallFlying());
        tag.putInt("hurt", actor.hurtTime());
        tag.putInt("death", actor.deathTime());
        tag.putInt("swingTime", actor.swingTime());
        tag.putBoolean("swing", actor.swinging());
        tag.putString("swingHand", actor.swingHand());
        tag.putBoolean("use", actor.usingItem());
        tag.putString("useHand", actor.useHand());
        tag.put("data", actor.data());
        return tag;
    }

    static OverdubTake decode(CompoundTag root) throws IOException {
        int version = root.getIntOr("version", -1);
        if (version != 1 && version != 2) {
            throw new IOException("Unsupported overdub sidecar version");
        }
        ListTag frameTags = root.getList("frames").orElseThrow(() -> new IOException("Missing overdub frames"));
        if (frameTags.isEmpty() || frameTags.size() > OverdubTake.MAX_DURATION_TICKS) {
            throw new IOException("Invalid overdub duration");
        }
        return decodeHeader(root, decodeFrames(frameTags, root.contains("actor")));
    }

    static List<OverdubTake.Frame> decodeFrames(ListTag frameTags, boolean hasActor) throws IOException {
        List<OverdubTake.Frame> frames = new ArrayList<>(frameTags.size());
        CompoundTag previousActorData = null;
        java.util.Map<UUID, CompoundTag> previousEntities = new java.util.HashMap<>();
        for (Tag frameValue : frameTags) {
            CompoundTag frame = compound(frameValue);
            OverdubTake.ActorFrame actorFrame = null;
            if (hasActor) {
                CompoundTag actorTag = requiredCompound(frame, "actor");
                boolean sameData = actorTag.getBooleanOr("sameData", false);
                if (sameData || actorTag.contains("dataDelta")) {
                    if (previousActorData == null) throw new IOException("Overdub actor refers to a missing frame");
                    actorTag.put("data", sameData ? previousActorData : applyDelta(previousActorData, requiredCompound(actorTag, "dataDelta")));
                }
                actorFrame = decodeActor(actorTag);
                previousActorData = actorFrame.data();
            }
            ListTag blockTags = frame.getListOrEmpty("blocks");
            ListTag entityTags = frame.getListOrEmpty("entities");
            if (blockTags.size() > MAX_BLOCKS_PER_FRAME || entityTags.size() > MAX_ENTITIES_PER_FRAME) {
                throw new IOException("Overdub frame exceeds the object limit");
            }
            List<OverdubTake.BlockChange> blocks = new ArrayList<>(blockTags.size());
            for (Tag blockValue : blockTags) {
                CompoundTag block = compound(blockValue);
                blocks.add(new OverdubTake.BlockChange(dimension(block), block.getLong("position")
                    .orElseThrow(() -> new IOException("Missing block position")), requiredCompound(block, "state"),
                    block.getCompound("blockEntity").orElse(null)));
            }
            List<OverdubTake.EntityFrame> entities = new ArrayList<>(entityTags.size());
            java.util.Map<UUID, CompoundTag> present = new java.util.HashMap<>();
            for (Tag entityValue : entityTags) {
                CompoundTag entity = compound(entityValue);
                UUID uuid = uuid(entity, "uuid");
                CompoundTag data;
                if (entity.getBooleanOr("same", false) || entity.contains("delta")) {
                    CompoundTag previous = previousEntities.get(uuid);
                    if (previous == null) throw new IOException("Overdub entity refers to a missing frame");
                    data = entity.contains("delta") ? applyDelta(previous, requiredCompound(entity, "delta")) : previous;
                } else {
                    data = requiredCompound(entity, "data");
                }
                present.put(uuid, data);
                entities.add(new OverdubTake.EntityFrame(dimension(entity), uuid, data));
            }
            previousEntities = present;
            // Takes from before characters of the replay could be hit have none
            ListTag reactionTags = frame.getListOrEmpty("reactions");
            if (reactionTags.size() > MAX_ENTITIES_PER_FRAME) {
                throw new IOException("Overdub frame exceeds the object limit");
            }
            List<OverdubTake.Reaction> reactions = new ArrayList<>(reactionTags.size());
            for (Tag reactionValue : reactionTags) {
                CompoundTag reaction = compound(reactionValue);
                UUID uuid = new UUID(reaction.getLong("most").orElseThrow(() -> new IOException("Missing overdub field: most")),
                    reaction.getLong("least").orElseThrow(() -> new IOException("Missing overdub field: least")));
                reactions.add(new OverdubTake.Reaction(uuid, reaction.getDoubleOr("x", 0), reaction.getDoubleOr("y", 0),
                    reaction.getDoubleOr("z", 0), reaction.getIntOr("hurt", 0), reaction.getIntOr("death", 0),
                    reaction.getFloatOr("health", 20f), reaction.contains("px"), reaction.getDoubleOr("px", 0),
                    reaction.getDoubleOr("py", 0), reaction.getDoubleOr("pz", 0), reaction.getIntOr("totem", 0)));
            }
            frames.add(new OverdubTake.Frame(frame.getIntOr("tick", -1), actorFrame, blocks, entities, reactions));
        }
        return frames;
    }

    private static OverdubTake decodeHeader(CompoundTag root, List<OverdubTake.Frame> frames) throws IOException {
        // Scene parts with only blocks or entities are saved without an actor
        UUID actorUuid = root.contains("actor") ? uuid(root, "actor") : null;
        GameProfile profile = null;
        if (actorUuid != null) {
            String properties = string(root, "properties");
            if (properties.length() > 1024 * 1024) {
                throw new IOException("Overdub profile properties are too large");
            }
            profile = new GameProfile(actorUuid, string(root, "profileName"),
                FlashbackGson.COMPRESSED.fromJson(properties, PropertyMap.class));
        }
        UUID replacedPlayer = root.getString("replaced").map(UUID::fromString).orElse(null);
        return new OverdubTake(uuid(root, "replay"), uuid(root, "id"), actorUuid, string(root, "name"),
            root.getIntOr("start", -1), root.getLongOr("created", 0), dimension(root), profile, replacedPlayer, frames);
    }

    public static OverdubTake.ActorFrame decodeActor(CompoundTag actor) throws IOException {
        return new OverdubTake.ActorFrame(
            actor.getDoubleOr("x", Double.NaN), actor.getDoubleOr("y", Double.NaN), actor.getDoubleOr("z", Double.NaN),
            actor.getFloatOr("yaw", Float.NaN), actor.getFloatOr("pitch", Float.NaN), actor.getFloatOr("headYaw", Float.NaN),
            string(actor, "pose"), actor.getBooleanOr("ground", false), actor.getBooleanOr("sprint", false),
            actor.getBooleanOr("crouch", false), actor.getBooleanOr("swim", false), actor.getBooleanOr("fly", false),
            actor.getIntOr("hurt", 0), actor.getIntOr("death", 0), actor.getIntOr("swingTime", 0),
            actor.getBooleanOr("swing", false), string(actor, "swingHand"), actor.getBooleanOr("use", false),
            string(actor, "useHand"), requiredCompound(actor, "data"));
    }

    private static String dimension(CompoundTag tag) throws IOException {
        String dimension = string(tag, "dimension");
        if (Identifier.tryParse(dimension) == null) throw new IOException("Invalid overdub dimension: " + dimension);
        return dimension;
    }

    private static CompoundTag compound(Tag value) throws IOException {
        if (!(value instanceof CompoundTag compound)) {
            throw new IOException("Invalid overdub object");
        }
        return compound;
    }

    private static CompoundTag requiredCompound(CompoundTag tag, String key) throws IOException {
        return tag.getCompound(key).orElseThrow(() -> new IOException("Missing overdub field: " + key));
    }

    private static String string(CompoundTag tag, String key) throws IOException {
        return tag.getString(key).orElseThrow(() -> new IOException("Missing overdub field: " + key));
    }

    private static UUID uuid(CompoundTag tag, String key) throws IOException {
        return UUID.fromString(string(tag, key));
    }
}
