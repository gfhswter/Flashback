package com.moulberry.flashback.worldbuild;

import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.coremc.internal.NBTConverter;
import com.sk89q.worldedit.extension.platform.Actor;
import com.sk89q.worldedit.extent.clipboard.BlockArrayClipboard;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.BuiltInClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardReader;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardWriter;
import com.sk89q.worldedit.fabric.FabricAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.regions.Region;
import com.sk89q.worldedit.regions.selector.CuboidRegionSelector;
import com.sk89q.worldedit.session.ClipboardHolder;
import com.sk89q.worldedit.world.World;
import com.sk89q.worldedit.world.block.BaseBlock;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Everything that touches WorldEdit's classes. Nothing here may be touched when {@link BuildTools#hasWorldEdit} says no:
 * the class can't even be loaded then. Sessions belong to the replay server's thread; files can be read on any.
 */
public final class WorldEditBridge {
    private WorldEditBridge() {}

    /** {@code dimension} as in {@code minecraft:overworld}. {@code cuboid}: a plain box, which can be dragged. */
    public record Selection(String dimension, int[] box, boolean cuboid) {}

    private static LocalSession session(ServerPlayer player) {
        return WorldEdit.getInstance().getSessionManager().get(FabricAdapter.get().fromNativePlayer(player));
    }

    public static @Nullable Selection selection(ServerPlayer player) {
        LocalSession session = session(player);
        World world = session.getSelectionWorld();
        if (world == null || !session.isSelectionDefined(world)) return null;
        Region region;
        try {
            region = session.getSelection(world);
        } catch (WorldEditException incomplete) {
            return null;
        }
        BlockVector3 min = region.getMinimumPoint(), max = region.getMaximumPoint();
        ServerLevel level = FabricAdapter.get().toNativeWorld(world);
        return new Selection(level.dimension().identifier().toString(), new int[]{min.x(), min.y(), min.z(), max.x(), max.y(), max.z()}, region instanceof CuboidRegion);
    }

    /** Like {@code //pos1} and {@code //pos2}. */
    public static void select(ServerPlayer player, int[] box) {
        World world = FabricAdapter.get().fromNativeWorld(player.level());
        Actor actor = FabricAdapter.get().fromNativePlayer(player);
        LocalSession session = session(player);
        session.setRegionSelector(world, new CuboidRegionSelector(world, BlockVector3.at(box[0], box[1], box[2]), BlockVector3.at(box[3], box[4], box[5])));
        session.dispatchCUISelection(actor);
    }

    /** Changes when something else is copied or loaded. Null while the clipboard is empty. */
    public static @Nullable Object clipboardKey(ServerPlayer player) {
        try {
            return session(player).getClipboard();
        } catch (WorldEditException empty) {
            return null;
        }
    }

    /** What is copied, turned the way {@code //rotate} and {@code //flip} turned it. Null when nothing is. */
    public static @Nullable BuildShape clipboard(ServerPlayer player) {
        ClipboardHolder holder;
        try {
            holder = session(player).getClipboard();
        } catch (WorldEditException empty) {
            return null;
        }
        try {
            return shape(holder.getTransform().isIdentity() ? holder.getClipboard() : holder.getClipboard().transform(holder.getTransform()));
        } catch (WorldEditException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** {@code config/worldedit/schematics}, unless WorldEdit is set up otherwise. */
    public static Path schematicsFolder() {
        return WorldEdit.getInstance().getWorkingDirectoryPath(WorldEdit.getInstance().getConfiguration().saveDir);
    }

    public static BuildShape read(Path file) throws IOException {
        ClipboardFormat format = ClipboardFormats.findByPath(file);
        if (format == null) throw new IOException("Not a schematic: " + file.getFileName());
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file)); ClipboardReader reader = format.getReader(in)) {
            return shape(reader.read());
        }
    }

    /** The selected blocks into a new file. @return how many blocks there are, without air */
    public static int save(ServerPlayer player, Path file) throws IOException {
        LocalSession session = session(player);
        World world = session.getSelectionWorld();
        int[] count = {0};
        Path part = file.resolveSibling(file.getFileName() + ".part");
        try {
            if (world == null) throw new IOException("Nothing is selected");
            Region region = session.getSelection(world);
            if (region.getVolume() > BuildShape.MAX_VOLUME) throw new IOException("The selection is too big");
            BlockArrayClipboard clipboard = new BlockArrayClipboard(region);
            clipboard.setOrigin(region.getMinimumPoint());
            for (BlockVector3 pos : region) {
                BaseBlock block = world.getFullBlock(pos);
                if (!block.getBlockType().getMaterial().isAir()) count[0]++;
                clipboard.setBlock(pos, block);
            }
            Files.createDirectories(file.getParent());
            try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(part));
                 ClipboardWriter writer = BuiltInClipboardFormat.SPONGE_V3_SCHEMATIC.getWriter(out)) {
                writer.write(clipboard);
            }
            Files.move(part, file);
            return count[0];
        } catch (WorldEditException exception) {
            throw new IOException(exception.getMessage(), exception);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    private static BuildShape shape(Clipboard clipboard) {
        Region region = clipboard.getRegion();
        BlockVector3 min = region.getMinimumPoint(), size = clipboard.getDimensions();
        BuildShape shape = new BuildShape(size.x(), size.y(), size.z());
        Map<com.sk89q.worldedit.world.block.BlockState, BlockState> states = new HashMap<>();
        for (BlockVector3 pos : region) {
            BaseBlock block = clipboard.getFullBlock(pos);
            BlockState state = states.computeIfAbsent(block.toImmutableState(), FabricAdapter.get()::toNativeBlockState);
            CompoundTag data = block.getNbt() == null ? null : NBTConverter.toNative(block.getNbt());
            shape.set(pos.x() - min.x(), pos.y() - min.y(), pos.z() - min.z(), state, data);
        }
        return shape;
    }
}
