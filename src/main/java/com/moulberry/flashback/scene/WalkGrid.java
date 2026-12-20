package com.moulberry.flashback.scene;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;

/** Where an actor can walk, and the way from one place to another. One object answers for one moment of the world. */
final class WalkGrid {

    /** A place to stand: {@code y} is the height of the feet. {@code leap}: there is a gap to jump over before it. */
    record Step(double x, double y, double z, boolean leap, boolean stairs) {
        Vec3 vec() {
            return new Vec3(this.x, this.y, this.z);
        }
    }

    private static final double NOT_STANDABLE = Double.NaN;
    private static final double BODY = 1.8;
    private static final int MAX_EXPANDED = 2500;
    private static final int MAX_FALL = 3;

    private final ServerLevel level;
    private final Long2ObjectOpenHashMap<Cell> cells = new Long2ObjectOpenHashMap<>();

    /** What one block means for walking: the top of its collision (0 when there is none) and its bottom. */
    private record Cell(double top, double bottom, boolean open, boolean danger, boolean water, boolean stairs) {}

    private static final Cell UNLOADED = new Cell(1, 0, false, true, false, false);

    WalkGrid(ServerLevel level) {
        this.level = level;
    }

    private Cell cell(int x, int y, int z) {
        long key = BlockPos.asLong(x, y, z);
        Cell cell = this.cells.get(key);
        if (cell == null) {
            cell = this.read(new BlockPos(x, y, z));
            this.cells.put(key, cell);
        }
        return cell;
    }

    private Cell read(BlockPos pos) {
        if (!this.level.hasChunkAt(pos)) return UNLOADED;
        BlockState state = this.level.getBlockState(pos);
        boolean water = state.getFluidState().is(FluidTags.WATER);
        boolean danger = state.getFluidState().is(FluidTags.LAVA) || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
            || state.is(Blocks.CACTUS) || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.CAMPFIRE)
            || state.is(Blocks.SOUL_CAMPFIRE) || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.WITHER_ROSE) || state.is(Blocks.COBWEB);
        if (openable(state)) return new Cell(0, 0, true, danger, water, false);
        VoxelShape shape = state.getCollisionShape(this.level, pos);
        if (shape.isEmpty()) return new Cell(0, 0, true, danger, water, false);
        return new Cell(shape.max(Direction.Axis.Y), shape.min(Direction.Axis.Y), false, danger, water, state.getBlock() instanceof StairBlock);
    }

    /** Doors and gates a hand opens. */
    static boolean openable(BlockState state) {
        return state.getBlock() instanceof DoorBlock && DoorBlock.isWoodenDoor(state) || state.getBlock() instanceof FenceGateBlock;
    }

    /** The height of the feet of somebody standing in this block, NaN when nobody can. */
    double floor(int x, int y, int z) {
        Cell feet = this.cell(x, y, z);
        if (feet.danger) return NOT_STANDABLE;
        double height;
        if (feet.open) {
            if (feet.water) {
                height = y;
            } else {
                Cell below = this.cell(x, y - 1, z);
                if (below.danger || below.open || below.top < 1 || below.top > 1) return NOT_STANDABLE;
                height = y;
            }
        } else if (feet.top <= 0.6) {
            height = y + feet.top;
        } else {
            return NOT_STANDABLE;
        }
        return this.clear(x, z, height + (feet.open ? 0 : 1e-4), height + BODY, feet.open ? y : y + 1) ? height : NOT_STANDABLE;
    }

    /** Whether a body fits between these heights; {@code fromBlock} is the first block that has to be free. */
    private boolean clear(int x, int z, double from, double to, int fromBlock) {
        for (int y = fromBlock; y < to; y++) {
            Cell cell = this.cell(x, y, z);
            if (cell.danger) return false;
            if (!cell.open && y + cell.top > from && y + cell.bottom < to) return false;
        }
        return true;
    }

    /** The standing place in this column nearest to {@code y}, looking down first: where a jumping or flying target comes down. */
    @Nullable Vec3 ground(double x, double y, double z, int down, int up) {
        int blockX = (int) Math.floor(x), blockZ = (int) Math.floor(z), blockY = (int) Math.floor(y + 0.01);
        for (int offset = 0; offset <= Math.max(down, up); offset++) {
            if (offset <= down) {
                double floor = this.floor(blockX, blockY - offset, blockZ);
                if (!Double.isNaN(floor)) return new Vec3(x, floor, z);
            }
            if (offset > 0 && offset <= up) {
                double floor = this.floor(blockX, blockY + offset, blockZ);
                if (!Double.isNaN(floor)) return new Vec3(x, floor, z);
            }
        }
        return null;
    }

    /** A straight walk without a step, a hole or a wall on the way, as wide as a body. */
    boolean straight(Vec3 from, Vec3 to) {
        if (Math.abs(from.y - to.y) > 0.55) return false;
        double dx = to.x - from.x, dz = to.z - from.z;
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length > 24) return false;
        int steps = Math.max(1, (int) Math.ceil(length / 0.4));
        for (int i = 0; i <= steps; i++) {
            double x = from.x + dx * i / steps, z = from.z + dz * i / steps;
            for (int corner = 0; corner < 4; corner++) {
                int blockX = (int) Math.floor(x + ((corner & 1) == 0 ? -0.32 : 0.32));
                int blockZ = (int) Math.floor(z + ((corner & 2) == 0 ? -0.32 : 0.32));
                double floor = this.floorNear(blockX, from.y, blockZ);
                if (Double.isNaN(floor) || Math.abs(floor - from.y) > 0.55) return false;
            }
        }
        return true;
    }

    private double floorNear(int x, double height, int z) {
        int y = (int) Math.floor(height + 0.01);
        double floor = this.floor(x, y, z);
        if (!Double.isNaN(floor)) return floor;
        double below = this.floor(x, y - 1, z);
        if (!Double.isNaN(below) && height - below < 0.6) return below;
        double above = this.floor(x, y + 1, z);
        return !Double.isNaN(above) && above - height < 0.6 ? above : NOT_STANDABLE;
    }

    private static final class Node {
        final int x, y, z;
        final double height;
        Node parent;
        double cost, total;
        boolean leap, closed;

        Node(int x, int y, int z, double height) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.height = height;
        }
    }

    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] CORNERS = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    /** The way there, without the place it starts at; the way to the nearest place that can be reached when that one can't. */
    List<Step> path(Vec3 from, Vec3 to) {
        Vec3 start = this.startOf(from);
        if (start == null) return List.of();
        int goalX = (int) Math.floor(to.x), goalY = (int) Math.floor(to.y + 0.01), goalZ = (int) Math.floor(to.z);
        Long2ObjectOpenHashMap<Node> nodes = new Long2ObjectOpenHashMap<>();
        PriorityQueue<Node> open = new PriorityQueue<>((a, b) -> Double.compare(a.total, b.total));
        Node first = new Node((int) Math.floor(start.x), (int) Math.floor(start.y + 0.01), (int) Math.floor(start.z), start.y);
        nodes.put(BlockPos.asLong(first.x, first.y, first.z), first);
        first.total = guess(first, goalX, goalY, goalZ);
        open.add(first);
        Node best = first;
        double bestLeft = first.total;
        int expanded = 0;
        while (!open.isEmpty() && expanded < MAX_EXPANDED) {
            Node node = open.poll();
            if (node.closed) continue;
            node.closed = true;
            expanded++;
            double left = guess(node, goalX, goalY, goalZ);
            if (left < bestLeft) {
                best = node;
                bestLeft = left;
            }
            if (node.x == goalX && node.z == goalZ && Math.abs(node.y - goalY) <= 1) break;
            this.expand(node, nodes, open, goalX, goalY, goalZ);
        }
        List<Step> steps = new ArrayList<>();
        for (Node node = best; node.parent != null; node = node.parent) {
            boolean stairs = this.cell(node.x, node.y - 1, node.z).stairs || this.cell(node.x, node.y, node.z).top > 0;
            steps.add(new Step(node.x + 0.5, node.height, node.z + 0.5, node.leap, stairs));
        }
        Collections.reverse(steps);
        return steps;
    }

    /** Somebody at the very edge of a block stands in a column without a floor: then the block that holds them. */
    private @Nullable Vec3 startOf(Vec3 from) {
        double floor = this.floorNear((int) Math.floor(from.x), from.y, (int) Math.floor(from.z));
        if (!Double.isNaN(floor)) return new Vec3(from.x, floor, from.z);
        for (int corner = 0; corner < 4; corner++) {
            double x = from.x + ((corner & 1) == 0 ? -0.31 : 0.31), z = from.z + ((corner & 2) == 0 ? -0.31 : 0.31);
            floor = this.floorNear((int) Math.floor(x), from.y, (int) Math.floor(z));
            if (!Double.isNaN(floor)) return new Vec3(x, floor, z);
        }
        return this.ground(from.x, from.y, from.z, 3, 1);
    }

    private static double guess(Node node, int x, int y, int z) {
        int dx = node.x - x, dy = node.y - y, dz = node.z - z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private void expand(Node node, Long2ObjectOpenHashMap<Node> nodes, PriorityQueue<Node> open, int goalX, int goalY, int goalZ) {
        boolean[] free = new boolean[4];
        for (int side = 0; side < 4; side++) {
            int x = node.x + SIDES[side][0], z = node.z + SIDES[side][1];
            double level = this.floor(x, node.y, z);
            if (!Double.isNaN(level)) {
                free[side] = true;
                this.visit(node, x, node.y, z, level, 1, false, nodes, open, goalX, goalY, goalZ);
                continue;
            }
            // A jump up needs room over the head first
            double up = this.floor(x, node.y + 1, z);
            if (!Double.isNaN(up) && up - node.height <= 1.25 && this.clear(node.x, node.z, node.height + 1, node.height + BODY + 1.2, node.y + 2)) {
                this.visit(node, x, node.y + 1, z, up, 1.6, false, nodes, open, goalX, goalY, goalZ);
                continue;
            }
            if (!this.clear(x, z, node.height, node.height + BODY, node.y)) continue;
            boolean landed = false;
            for (int fall = 1; fall <= MAX_FALL; fall++) {
                double down = this.floor(x, node.y - fall, z);
                if (!Double.isNaN(down)) {
                    this.visit(node, x, node.y - fall, z, down, 1 + 0.6 * fall, false, nodes, open, goalX, goalY, goalZ);
                    landed = true;
                    break;
                }
                if (!this.cell(x, node.y - fall, z).open) break;
            }
            if (landed) continue;
            // A hole: over it when the other side is near enough
            for (int far = 2; far <= 4; far++) {
                int farX = node.x + SIDES[side][0] * far, farZ = node.z + SIDES[side][1] * far;
                if (!this.clear(farX, farZ, node.height, node.height + BODY + 0.4, node.y)) break;
                double other = this.floor(farX, node.y, farZ);
                int y = node.y;
                if (Double.isNaN(other) && far < 4) {
                    other = this.floor(farX, node.y - 1, farZ);
                    y = node.y - 1;
                }
                if (!Double.isNaN(other)) {
                    this.visit(node, farX, y, farZ, other, far + 2.5, true, nodes, open, goalX, goalY, goalZ);
                    break;
                }
            }
        }
        for (int[] corner : CORNERS) {
            if (!free[corner[0] > 0 ? 0 : 1] || !free[corner[1] > 0 ? 2 : 3]) continue;
            int x = node.x + corner[0], z = node.z + corner[1];
            double level = this.floor(x, node.y, z);
            if (!Double.isNaN(level)) this.visit(node, x, node.y, z, level, 1.414, false, nodes, open, goalX, goalY, goalZ);
        }
    }

    private void visit(Node from, int x, int y, int z, double height, double cost, boolean leap, Long2ObjectOpenHashMap<Node> nodes,
                       PriorityQueue<Node> open, int goalX, int goalY, int goalZ) {
        if (this.cell(x, y, z).water) cost *= 2.5;
        long key = BlockPos.asLong(x, y, z);
        Node node = nodes.get(key);
        double total = from.cost + cost;
        if (node != null && (node.closed || node.cost <= total)) return;
        // A better way to a place that is waiting: a new entry, the old one is skipped once this one is closed
        Node next = new Node(x, y, z, height);
        if (node != null) node.closed = true;
        next.parent = from;
        next.cost = total;
        next.leap = leap;
        next.total = total + guess(next, goalX, goalY, goalZ);
        nodes.put(key, next);
        open.add(next);
    }

    static void openDoor(Actor actor, BlockPos pos) {
        ServerLevel level = actor.level();
        BlockState state = level.getBlockState(pos);
        if (state.getBlock() instanceof DoorBlock door && DoorBlock.isWoodenDoor(state)) {
            if (!door.isOpen(state)) door.setOpen(actor, level, state, pos, true);
        } else if (state.getBlock() instanceof FenceGateBlock && !state.getValue(FenceGateBlock.OPEN)) {
            level.setBlock(pos, state.setValue(FenceGateBlock.OPEN, true), Block.UPDATE_CLIENTS | Block.UPDATE_IMMEDIATE);
            level.playSound(null, pos, net.minecraft.sounds.SoundEvents.FENCE_GATE_OPEN, net.minecraft.sounds.SoundSource.BLOCKS, 1, 1);
        } else {
            return;
        }
        actor.swing(net.minecraft.world.InteractionHand.MAIN_HAND, true);
    }
}
