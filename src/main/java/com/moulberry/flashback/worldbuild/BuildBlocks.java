package com.moulberry.flashback.worldbuild;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.mojang.serialization.JsonOps;
import com.moulberry.flashback.Flashback;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/** All blocks of one build clip, by dimension and section. Never changes once made, see {@link BuildSection}. */
public final class BuildBlocks {
    public static final BuildBlocks EMPTY = new BuildBlocks(Map.of());

    private final Map<String, Long2ObjectMap<BuildSection>> dimensions;
    private final int count;
    private int @Nullable [] bounds;

    private BuildBlocks(Map<String, Long2ObjectMap<BuildSection>> dimensions) {
        this.dimensions = dimensions;
        int count = 0;
        for (var sections : dimensions.values()) for (BuildSection section : sections.values()) count += section.count();
        this.count = count;
    }

    /** Sections by {@link SectionPos#asLong}, by the name of their dimension. Not to be changed. */
    public Map<String, Long2ObjectMap<BuildSection>> dimensions() { return this.dimensions; }
    public int count() { return this.count; }
    public boolean isEmpty() { return this.count == 0; }

    /** The box around every block: min x, y, z, max x, y, z; null when there are none. Of the first dimension only. */
    public synchronized int @Nullable [] bounds() {
        if (this.bounds != null || this.count == 0) return this.bounds;
        int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (var entry : this.dimensions.values().iterator().next().long2ObjectEntrySet()) {
            long key = entry.getLongKey();
            int baseX = SectionPos.x(key) << 4, baseY = SectionPos.y(key) << 4, baseZ = SectionPos.z(key) << 4;
            for (int i = 0; i < BuildSection.SIZE; i++) {
                if (entry.getValue().state(i) == null) continue;
                int x = baseX + BuildSection.x(i), y = baseY + BuildSection.y(i), z = baseZ + BuildSection.z(i);
                box[0] = Math.min(box[0], x); box[1] = Math.min(box[1], y); box[2] = Math.min(box[2], z);
                box[3] = Math.max(box[3], x); box[4] = Math.max(box[4], y); box[5] = Math.max(box[5], z);
            }
        }
        return this.bounds = box;
    }

    /**
     * A block to put into a clip; without a state the clip leaves the block to the recording.
     * @param asRecorded the recording has the same block there
     */
    public record Change(String dimension, long pos, @Nullable BlockState state, @Nullable CompoundTag data, boolean asRecorded) {}

    public @Nullable BlockState state(String dimension, long pos) {
        BuildSection section = section(dimension, pos);
        return section == null ? null : section.state(BuildSection.index(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos)));
    }

    public @Nullable CompoundTag data(String dimension, long pos) {
        BuildSection section = section(dimension, pos);
        return section == null ? null : section.data(BuildSection.index(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos)));
    }

    private @Nullable BuildSection section(String dimension, long pos) {
        var sections = this.dimensions.get(dimension);
        return sections == null ? null : sections.get(SectionPos.asLong(BlockPos.getX(pos) >> 4, BlockPos.getY(pos) >> 4, BlockPos.getZ(pos) >> 4));
    }

    /** These blocks with {@code changes} on top. */
    public BuildBlocks with(Iterable<Change> changes) {
        Map<String, Long2ObjectOpenHashMap<BuildSection.Builder>> edited = new HashMap<>();
        for (Change change : changes) {
            int x = BlockPos.getX(change.pos()), y = BlockPos.getY(change.pos()), z = BlockPos.getZ(change.pos());
            long key = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
            var sections = edited.computeIfAbsent(change.dimension(), ignored -> new Long2ObjectOpenHashMap<>());
            BuildSection.Builder builder = sections.get(key);
            if (builder == null) {
                var old = this.dimensions.get(change.dimension());
                builder = new BuildSection.Builder(old == null ? null : old.get(key));
                sections.put(key, builder);
            }
            builder.set(BuildSection.index(x, y, z), change.state(), change.data());
        }
        if (edited.isEmpty()) return this;
        Map<String, Long2ObjectMap<BuildSection>> result = new HashMap<>(this.dimensions);
        for (var entry : edited.entrySet()) {
            var old = this.dimensions.get(entry.getKey());
            Long2ObjectOpenHashMap<BuildSection> sections = old == null ? new Long2ObjectOpenHashMap<>() : new Long2ObjectOpenHashMap<>(old);
            for (var section : entry.getValue().long2ObjectEntrySet()) {
                BuildSection built = section.getValue().build();
                if (built == null) sections.remove(section.getLongKey());
                else sections.put(section.getLongKey(), built);
            }
            if (sections.isEmpty()) result.remove(entry.getKey());
            else result.put(entry.getKey(), sections);
        }
        return new BuildBlocks(result);
    }

    /** These blocks with those of {@code other} on top. */
    BuildBlocks with(BuildBlocks other) {
        if (other.isEmpty()) return this;
        Map<String, Long2ObjectMap<BuildSection>> result = new HashMap<>(this.dimensions);
        for (var entry : other.dimensions.entrySet()) {
            var old = this.dimensions.get(entry.getKey());
            Long2ObjectOpenHashMap<BuildSection> sections = old == null ? new Long2ObjectOpenHashMap<>() : new Long2ObjectOpenHashMap<>(old);
            for (var section : entry.getValue().long2ObjectEntrySet()) {
                BuildSection under = sections.get(section.getLongKey());
                sections.put(section.getLongKey(), under == null ? section.getValue() : BuildSection.merge(List.of(under, section.getValue())));
            }
            result.put(entry.getKey(), sections);
        }
        return new BuildBlocks(result);
    }

    public JsonObject save() {
        JsonObject json = new JsonObject();
        for (var dimension : this.dimensions.entrySet()) {
            JsonObject sections = new JsonObject();
            for (var entry : dimension.getValue().long2ObjectEntrySet()) {
                long key = entry.getLongKey();
                sections.add(SectionPos.x(key) + "," + SectionPos.y(key) + "," + SectionPos.z(key), saveSection(entry.getValue()));
            }
            json.add(dimension.getKey(), sections);
        }
        return json;
    }

    public static BuildBlocks load(JsonObject json) {
        Map<String, Long2ObjectMap<BuildSection>> dimensions = new HashMap<>();
        for (var dimension : json.entrySet()) {
            Long2ObjectOpenHashMap<BuildSection> sections = new Long2ObjectOpenHashMap<>();
            for (var entry : dimension.getValue().getAsJsonObject().entrySet()) {
                String[] at = entry.getKey().split(",");
                BuildSection section = loadSection(entry.getValue().getAsJsonObject());
                if (section != null) {
                    sections.put(SectionPos.asLong(Integer.parseInt(at[0]), Integer.parseInt(at[1]), Integer.parseInt(at[2])), section);
                }
            }
            if (!sections.isEmpty()) dimensions.put(dimension.getKey(), sections);
        }
        return new BuildBlocks(dimensions);
    }

    /** The different blocks by number (0 is a block nobody built on), then two bytes for every position. */
    private static JsonElement saveSection(BuildSection section) {
        JsonElement saved = section.saved;
        if (saved != null) return saved;
        Map<BlockState, Integer> numbers = new IdentityHashMap<>();
        JsonArray palette = new JsonArray();
        byte[] raw = new byte[BuildSection.SIZE * 2];
        JsonObject data = new JsonObject();
        for (int i = 0; i < BuildSection.SIZE; i++) {
            BlockState state = section.state(i);
            if (state == null) continue;
            Integer number = numbers.get(state);
            if (number == null) {
                number = numbers.size() + 1;
                numbers.put(state, number);
                palette.add(BlockState.CODEC.encodeStart(JsonOps.INSTANCE, state).getOrThrow(JsonParseException::new));
            }
            raw[i * 2] = (byte) (number >> 8);
            raw[i * 2 + 1] = (byte) (int) number;
            CompoundTag tag = section.data(i);
            if (tag != null) data.addProperty(Integer.toString(i), tag.toString());
        }
        JsonObject json = new JsonObject();
        json.add("palette", palette);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(bytes)) {
            deflater.write(raw);
        } catch (IOException e) {
            throw new JsonParseException(e);
        }
        json.addProperty("blocks", Base64.getEncoder().encodeToString(bytes.toByteArray()));
        if (!data.isEmpty()) json.add("data", data);
        section.saved = json;
        return json;
    }

    private static @Nullable BuildSection loadSection(JsonObject json) {
        List<BlockState> palette = new ArrayList<>();
        for (JsonElement element : json.getAsJsonArray("palette")) {
            // A block of a mod that is gone stays visible as a hole in the build, the rest still loads
            palette.add(BlockState.CODEC.parse(JsonOps.INSTANCE, element)
                .resultOrPartial(error -> Flashback.LOGGER.warn("Unknown block in a build clip: {}", error)).orElse(Blocks.AIR.defaultBlockState()));
        }
        byte[] raw;
        try (InflaterInputStream inflater = new InflaterInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(json.get("blocks").getAsString())))) {
            raw = inflater.readNBytes(BuildSection.SIZE * 2);
        } catch (IOException e) {
            throw new JsonParseException(e);
        }
        if (raw.length != BuildSection.SIZE * 2) throw new JsonParseException("Build section is cut short");
        JsonObject data = json.has("data") ? json.getAsJsonObject("data") : null;
        BuildSection.Builder builder = new BuildSection.Builder(null);
        for (int i = 0; i < BuildSection.SIZE; i++) {
            int number = (raw[i * 2] & 0xFF) << 8 | raw[i * 2 + 1] & 0xFF;
            if (number == 0 || number > palette.size()) continue;
            CompoundTag tag = null;
            if (data != null && data.has(Integer.toString(i))) {
                try {
                    tag = TagParser.parseCompoundFully(data.get(Integer.toString(i)).getAsString());
                } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                    Flashback.LOGGER.warn("Unreadable block data in a build clip", e);
                }
            }
            builder.set(i, palette.get(number - 1), tag);
        }
        return builder.build();
    }
}
