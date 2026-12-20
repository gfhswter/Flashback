package com.moulberry.flashback.worldbuild;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/** A building without a place: what is copied, or what a schematic file holds. Air isn't kept, so it never erases anything. */
public final class BuildShape {
    /** Blocks of the box, air included: above it a shape would not fit in memory comfortably. */
    public static final long MAX_VOLUME = 20_000_000;

    public final int sizeX, sizeY, sizeZ;
    private final BlockState[] states;
    private final Int2ObjectOpenHashMap<CompoundTag> data;
    private int count;

    public BuildShape(int sizeX, int sizeY, int sizeZ) {
        if ((long) sizeX * sizeY * sizeZ > MAX_VOLUME) throw new IllegalArgumentException(sizeX + " x " + sizeY + " x " + sizeZ + " > " + MAX_VOLUME);
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.states = new BlockState[sizeX * sizeY * sizeZ];
        this.data = new Int2ObjectOpenHashMap<>();
    }

    private int index(int x, int y, int z) {
        return (y * this.sizeZ + z) * this.sizeX + x;
    }

    public void set(int x, int y, int z, BlockState state, @Nullable CompoundTag data) {
        if (state.isAir()) return;
        int index = index(x, y, z);
        if (this.states[index] == null) this.count++;
        this.states[index] = state;
        if (data != null) this.data.put(index, data);
    }

    /** Null where there is nothing, and outside. */
    public @Nullable BlockState get(int x, int y, int z) {
        if (x < 0 || y < 0 || z < 0 || x >= this.sizeX || y >= this.sizeY || z >= this.sizeZ) return null;
        return this.states[index(x, y, z)];
    }

    public int count() {
        return this.count;
    }

    public interface Visitor {
        void visit(int x, int y, int z, BlockState state, @Nullable CompoundTag data);
    }

    /** From the bottom up, so what stands on something comes after it. */
    public void forEach(Visitor visitor) {
        int index = 0;
        for (int y = 0; y < this.sizeY; y++) {
            for (int z = 0; z < this.sizeZ; z++) {
                for (int x = 0; x < this.sizeX; x++, index++) {
                    if (this.states[index] != null) visitor.visit(x, y, z, this.states[index], this.data.get(index));
                }
            }
        }
    }

    /** Turned by 90 degrees clockwise, seen from above. */
    public BuildShape rotated() {
        BuildShape turned = new BuildShape(this.sizeZ, this.sizeY, this.sizeX);
        forEach((x, y, z, state, data) -> turned.set(this.sizeZ - 1 - z, y, x, state.rotate(Rotation.CLOCKWISE_90), data));
        return turned;
    }

    public String sizeText() {
        return this.sizeX + " x " + this.sizeY + " x " + this.sizeZ;
    }

    /** The corner with the smallest coordinates when the middle of the bottom stands at {@code pos}. */
    public BlockPos cornerFor(BlockPos pos) {
        return pos.offset(-(this.sizeX / 2), 0, -(this.sizeZ / 2));
    }
}
