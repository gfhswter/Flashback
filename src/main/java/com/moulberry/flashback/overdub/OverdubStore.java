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
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Versioned, compressed sidecars kept outside replay archives and committed with an atomic rename. */
public final class OverdubStore {
    // 2: entity and actor data is saved against the frame before: "same" when nothing changed, else only the changed
    // entries ("delta"); a moving mob changes its position every tick but rarely the rest of its data
    private static final int VERSION = 2;
    private static final long MAX_COMPRESSED_BYTES = 128L * 1024 * 1024;
    static final long MAX_UNCOMPRESSED_BYTES = 512L * 1024 * 1024;
    // What a save may use of the read limit, the rest is a margin for how reading counts bytes
    static final long SIZE_BUDGET = MAX_UNCOMPRESSED_BYTES / 10 * 9;
    private static final int MAX_ENTITIES_PER_FRAME = 4096;
    private static final int MAX_BLOCKS_PER_FRAME = 262144;

    private OverdubStore() {}

    /** The take does not fit the sidecar limits; its first {@code fittingFrames} frames do. */
    public static final class TooLargeException extends IOException {
        public final int fittingFrames;

        TooLargeException(String message, int fittingFrames) {
            super(message);
            this.fittingFrames = fittingFrames;
        }
    }

    public static Path path(UUID replayUuid, UUID id) {
        return directory(replayUuid).resolve(id.toString() + ".nbt.gz");
    }

    /**
     * Saves the take, or if it is too large the longest beginning of it that fits (a take that can't be saved
     * would otherwise be lost). Returns the take that was saved.
     */
    public static OverdubTake saveFitting(OverdubTake take) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                save(take);
                return take;
            } catch (TooLargeException tooLarge) {
                int fitting = Math.min(tooLarge.fittingFrames, take.durationTicks() - 1);
                if (attempt >= 4 || fitting < 1) throw tooLarge;
                Flashback.LOGGER.warn("Overdub take {} is too large, saving its first {} of {} ticks", take.id(), fitting, take.durationTicks());
                take = truncate(take, fitting);
            }
        }
    }

    static OverdubTake truncate(OverdubTake take, int frames) {
        return new OverdubTake(take.replayUuid(), take.id(), take.actorUuid(), take.name(), take.startTick(),
            take.createdAtMillis(), take.dimension(), take.profile(), take.replacedPlayer(), take.frames().subList(0, frames));
    }

    /** Throws {@link TooLargeException} when the encoded take would be over the read limit. */
    static void checkSize(CompoundTag root) throws TooLargeException {
        checkSize(root, SIZE_BUDGET);
    }

    static void checkSize(CompoundTag root, long budget) throws TooLargeException {
        long total = root.sizeInBytes();
        if (total <= budget) return;
        ListTag frames = root.getListOrEmpty("frames");
        long used = total;
        // A list counts 4 bytes per element besides the element itself
        for (Tag frame : frames) used -= frame.sizeInBytes() + 4;
        int fitting = 0;
        for (Tag frame : frames) {
            used += frame.sizeInBytes() + 4;
            if (used > budget) break;
            fitting++;
        }
        throw new TooLargeException("Overdub exceeds the maximum sidecar size", fitting);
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
        Path directory = directory(take.replayUuid());
        Path root = directory.getParent();
        Files.createDirectories(root);
        rejectSymbolicLink(root);
        Files.createDirectories(directory);
        rejectSymbolicLink(directory);
        Path destination = path(take.replayUuid(), take.id());
        rejectSymbolicLink(destination);
        Path temporary = Files.createTempFile(directory, take.id().toString() + "-", ".tmp");
        try {
            CompoundTag encoded = encode(take);
            checkSize(encoded);
            NbtIo.writeCompressed(encoded, temporary);
            long compressed = Files.size(temporary);
            if (compressed > MAX_COMPRESSED_BYTES) {
                throw new TooLargeException("Overdub exceeds the maximum sidecar size",
                    (int) (take.durationTicks() * (MAX_COMPRESSED_BYTES * 0.9 / compressed)));
            }
            // A successful save must be readable under the same expansion and frame limits.
            decode(NbtIo.readCompressed(temporary, NbtAccounter.create(MAX_UNCOMPRESSED_BYTES)));
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static OverdubTake load(UUID replayUuid, UUID id) throws IOException {
        Path file = path(replayUuid, id);
        rejectSymbolicLink(file.getParent().getParent());
        rejectSymbolicLink(file.getParent());
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_COMPRESSED_BYTES) {
            throw new IOException("Missing or oversized overdub sidecar: " + id);
        }
        try {
            OverdubTake take = decode(NbtIo.readCompressed(file, NbtAccounter.create(MAX_UNCOMPRESSED_BYTES)));
            if (!take.replayUuid().equals(replayUuid) || !take.id().equals(id)) {
                throw new IOException("Overdub sidecar identity does not match its location");
            }
            return take;
        } catch (RuntimeException exception) {
            throw new IOException("Invalid overdub sidecar: " + id, exception);
        }
    }

    /**
     * Copies a saved take into the project of a copied recording. A take names the recording it belongs to (and
     * {@link #load} refuses one that names another), so the copy names {@code replayUuid}. The rest is kept as it is.
     */
    public static void copyForReplay(Path from, Path to, UUID replayUuid) throws IOException {
        rejectSymbolicLink(from);
        if (!Files.isRegularFile(from, LinkOption.NOFOLLOW_LINKS) || Files.size(from) > MAX_COMPRESSED_BYTES) {
            throw new IOException("Missing or oversized overdub sidecar: " + from);
        }
        CompoundTag root;
        try {
            root = NbtIo.readCompressed(from, NbtAccounter.create(MAX_UNCOMPRESSED_BYTES));
        } catch (RuntimeException exception) {
            throw new IOException("Invalid overdub sidecar: " + from, exception);
        }
        root.putString("replay", replayUuid.toString());
        Path directory = to.getParent();
        Files.createDirectories(directory);
        rejectSymbolicLink(directory);
        Path temporary = Files.createTempFile(directory, "copy-", ".tmp");
        try {
            NbtIo.writeCompressed(root, temporary);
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
        List<OverdubTake> takes = new ArrayList<>();
        try (var files = Files.list(directory)) {
            for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".nbt.gz")).toList()) {
                String name = file.getFileName().toString();
                try {
                    UUID id = UUID.fromString(name.substring(0, name.length() - 7));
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

    /** The takes of a recording or a project ({@code replayUuid} is the project's then), next to its replays and editor states. */
    static Path directory(UUID replayUuid) {
        return Flashback.getDataDirectory().resolve("overdubs").resolve(replayUuid.toString());
    }

    private static void rejectSymbolicLink(Path path) throws IOException {
        if (Files.isSymbolicLink(path)) {
            throw new IOException("Overdub storage may not use symbolic links: " + path);
        }
    }

    static CompoundTag encode(OverdubTake take) {
        CompoundTag root = new CompoundTag();
        root.putInt("version", VERSION);
        root.putString("replay", take.replayUuid().toString());
        root.putString("id", take.id().toString());
        if (take.hasActor()) {
            root.putString("actor", take.actorUuid().toString());
            root.putString("profileName", take.profile().name());
            root.putString("properties", FlashbackGson.COMPRESSED.toJson(take.profile().properties(), PropertyMap.class));
        }
        root.putString("name", take.name());
        root.putInt("start", take.startTick());
        root.putLong("created", take.createdAtMillis());
        root.putString("dimension", take.dimension());
        if (take.replacedPlayer() != null) {
            root.putString("replaced", take.replacedPlayer().toString());
        }
        ListTag frames = new ListTag();
        // The recorder keeps one copy of data that did not change, the file does the same
        CompoundTag previousActorData = null;
        java.util.Map<UUID, CompoundTag> previousEntities = new java.util.HashMap<>();
        for (OverdubTake.Frame frame : take.frames()) {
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
        root.put("frames", frames);
        return root;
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
        if (version != 1 && version != VERSION) {
            throw new IOException("Unsupported overdub sidecar version");
        }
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
        ListTag frameTags = root.getList("frames").orElseThrow(() -> new IOException("Missing overdub frames"));
        if (frameTags.isEmpty() || frameTags.size() > OverdubTake.MAX_DURATION_TICKS) {
            throw new IOException("Invalid overdub duration");
        }
        List<OverdubTake.Frame> frames = new ArrayList<>(frameTags.size());
        CompoundTag previousActorData = null;
        java.util.Map<UUID, CompoundTag> previousEntities = new java.util.HashMap<>();
        for (Tag frameValue : frameTags) {
            CompoundTag frame = compound(frameValue);
            OverdubTake.ActorFrame actorFrame = null;
            if (actorUuid != null) {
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
