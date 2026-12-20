package com.moulberry.flashback.worldbuild;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * The built blocks of one 16x16x16 section. Never changes once made: every edit makes a new one, so the steps to undo
 * share all the sections an edit didn't touch. A null state is a block nobody built on; air is a block taken away.
 */
public final class BuildSection {
    public static final int SIZE = 4096;

    private final BlockState[] states;
    private final Int2ObjectMap<CompoundTag> data;
    private final int count;
    /** The saved form, kept because projects are saved after every change and most sections stay the same. */
    @Nullable transient volatile com.google.gson.JsonElement saved;

    private BuildSection(BlockState[] states, Int2ObjectMap<CompoundTag> data) {
        this.states = states;
        this.data = data;
        int count = 0;
        for (BlockState state : states) if (state != null) count++;
        this.count = count;
    }

    public static int index(int x, int y, int z) {
        return (y & 15) << 8 | (z & 15) << 4 | (x & 15);
    }

    public static int x(int index) { return index & 15; }
    public static int y(int index) { return index >> 8; }
    public static int z(int index) { return index >> 4 & 15; }

    public @Nullable BlockState state(int index) { return this.states[index]; }
    public @Nullable CompoundTag data(int index) { return this.data.get(index); }
    public boolean hasData() { return !this.data.isEmpty(); }
    public int count() { return this.count; }

    /** Several builds of the same section in one, the last on top. */
    static BuildSection merge(java.util.List<BuildSection> sections) {
        if (sections.size() == 1) return sections.getFirst();
        Builder builder = new Builder(sections.getFirst());
        for (BuildSection section : sections.subList(1, sections.size())) {
            for (int i = 0; i < SIZE; i++) if (section.state(i) != null) builder.set(i, section.state(i), section.data(i));
        }
        return builder.build();
    }

    static final class Builder {
        private final BlockState[] states;
        private final Int2ObjectOpenHashMap<CompoundTag> data;

        Builder(@Nullable BuildSection from) {
            this.states = from == null ? new BlockState[SIZE] : from.states.clone();
            this.data = from == null ? new Int2ObjectOpenHashMap<>() : new Int2ObjectOpenHashMap<>(from.data);
        }

        @Nullable BlockState state(int index) { return this.states[index]; }

        void set(int index, @Nullable BlockState state, @Nullable CompoundTag data) {
            this.states[index] = state;
            if (state == null || data == null) this.data.remove(index);
            else this.data.put(index, data);
        }

        @Nullable BuildSection build() {
            BuildSection section = new BuildSection(this.states, this.data.isEmpty() ? Int2ObjectMaps.emptyMap() : this.data);
            return section.count == 0 ? null : section;
        }
    }
}
