package com.moulberry.flashback.overdub;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What the character of a take did that its frames only show by the result: the block it was digging (swinging at it
 * until it turned to air) and the totem that popped on it (gone from a hand as the health collapsed). Read from the
 * frames, so takes that are already saved play them too.
 */
final class OverdubActorEvents {
    private static final double REACH = 6.5;
    // A block's centre to its corner is 0.87; the eyes may also be a little off between ticks
    private static final double AIM_RADIUS = 1.0;
    // A totem leaves 1 health, plus what the same tick healed
    private static final float MAX_HEALTH_AFTER_POP = 4;
    private static final int CREATIVE = 1;

    record Crack(long position, int stage) {}

    /** @param item the totem as it was in the hand on the frame before */
    record Pop(int frame, CompoundTag item) {}

    private record Break(int frame, long position) {}

    private final Map<Integer, Crack> cracks = new HashMap<>();
    private final Set<Break> breaks = new HashSet<>();
    private final TreeMap<Integer, Pop> pops = new TreeMap<>();

    private OverdubActorEvents() {}

    static OverdubActorEvents of(List<OverdubTake.Frame> frames) {
        OverdubActorEvents events = new OverdubActorEvents();
        for (int tick = 0; tick < frames.size(); tick++) {
            OverdubTake.Frame frame = frames.get(tick);
            if (frame.actor() == null) continue;
            for (OverdubTake.BlockChange block : frame.blocks()) {
                if (block.state().getStringOr("Name", "").endsWith("air")) events.readBreak(frames, tick, block.position());
            }
            if (tick > 0 && frames.get(tick - 1).actor() != null) {
                events.readPop(tick, frames.get(tick - 1).actor().data(), frame.actor().data());
            }
        }
        return events;
    }

    @Nullable Crack crackAt(int frame) {
        return this.cracks.get(frame);
    }

    /** Whether the character broke the block at this position in this frame. */
    boolean broke(int frame, long position) {
        return this.breaks.contains(new Break(frame, position));
    }

    @Nullable Pop popAt(int frame) {
        return this.pops.get(frame);
    }

    /** The last pop at or before {@code frame}, if it is less than {@code within} frames ago. */
    @Nullable Pop latestPop(int frame, int within) {
        Map.Entry<Integer, Pop> entry = this.pops.floorEntry(frame);
        return entry == null || frame - entry.getKey() >= within ? null : entry.getValue();
    }

    private void readBreak(List<OverdubTake.Frame> frames, int tick, long position) {
        OverdubTake.ActorFrame at = frames.get(tick).actor();
        OverdubTake.ActorFrame before = tick > 0 ? frames.get(tick - 1).actor() : null;
        int last;
        if (at.swinging() && aimsAt(at, position)) last = tick;
        else if (before != null && before.swinging() && aimsAt(before, position)) last = tick - 1;
        else return;
        this.breaks.add(new Break(tick, position));
        if (at.data().getIntOr("playerGameType", 0) == CREATIVE) return;

        int start = last;
        while (start > 0) {
            OverdubTake.ActorFrame earlier = frames.get(start - 1).actor();
            if (earlier == null || !earlier.swinging() || !aimsAt(earlier, position)) break;
            start--;
        }
        int duration = tick - start;
        if (duration < 2) return;
        for (int frame = start; frame < tick; frame++) {
            this.cracks.put(frame, new Crack(position, Math.min(9, 10 * (frame - start) / duration)));
        }
    }

    private void readPop(int tick, CompoundTag before, CompoundTag now) {
        // Frames share these tags while nothing in them changed
        if (before.get("Inventory") == now.get("Inventory") && before.get("equipment") == now.get("equipment")) return;
        float healthBefore = before.getFloatOr("Health", 20), health = now.getFloatOr("Health", 20);
        if (health >= healthBefore || health > MAX_HEALTH_AFTER_POP) return;
        if (totems(now) >= totems(before)) return;
        for (boolean offHand : new boolean[] {false, true}) {
            CompoundTag held = hand(before, offHand);
            if (held == null || !isTotem(held)) continue;
            CompoundTag left = hand(now, offHand);
            int count = left != null && isTotem(left) ? left.getIntOr("count", 1) : 0;
            if (count < held.getIntOr("count", 1)) {
                this.pops.put(tick, new Pop(tick, held));
                return;
            }
        }
    }

    private static boolean aimsAt(OverdubTake.ActorFrame actor, long position) {
        BlockPos pos = BlockPos.of(position);
        double eye = actor.y() + ("CROUCHING".equals(actor.pose()) ? 1.27 : 1.62);
        double toX = pos.getX() + 0.5 - actor.x(), toY = pos.getY() + 0.5 - eye, toZ = pos.getZ() + 0.5 - actor.z();
        double yaw = Math.toRadians(actor.yaw()), pitch = Math.toRadians(actor.pitch());
        double dirX = -Math.sin(yaw) * Math.cos(pitch), dirY = -Math.sin(pitch), dirZ = Math.cos(yaw) * Math.cos(pitch);
        double along = toX * dirX + toY * dirY + toZ * dirZ;
        if (along < -AIM_RADIUS || along > REACH) return false;
        return toX * toX + toY * toY + toZ * toZ - along * along <= AIM_RADIUS * AIM_RADIUS;
    }

    private static @Nullable CompoundTag hand(CompoundTag data, boolean offHand) {
        if (offHand) return data.getCompound("equipment").flatMap(equipment -> equipment.getCompound("offhand")).orElse(null);
        int selected = data.getIntOr("SelectedItemSlot", 0);
        for (Tag value : data.getListOrEmpty("Inventory")) {
            if (value instanceof CompoundTag item && item.getIntOr("Slot", -1) == selected) return item;
        }
        return null;
    }

    private static int totems(CompoundTag data) {
        int total = 0;
        for (Tag value : data.getListOrEmpty("Inventory")) {
            if (value instanceof CompoundTag item && isTotem(item)) total += item.getIntOr("count", 1);
        }
        CompoundTag offHand = hand(data, true);
        if (offHand != null && isTotem(offHand)) total += offHand.getIntOr("count", 1);
        return total;
    }

    /** The game's totem, or an item of the server that works as one (named so, or with death protection). */
    private static boolean isTotem(CompoundTag item) {
        if (item.getStringOr("id", "").contains("totem")) return true;
        return item.getCompound("components").map(components -> components.contains("minecraft:death_protection")
            || components.toString().toLowerCase(Locale.ROOT).contains("totem")).orElse(false);
    }
}
