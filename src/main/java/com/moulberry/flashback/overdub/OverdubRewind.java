package com.moulberry.flashback.overdub;

import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;

/**
 * Rewinding a take while it is recorded: the recording goes back to an earlier frame and the playable world is
 * put back the way that frame saw it. Frames already hold everything needed (the actor's full state, nearby
 * entities, changed blocks); blocks changed for the first time later go back to what was there before the take.
 */
public final class OverdubRewind {
    private OverdubRewind() {}

    public record Position(String dimension, long position) {}

    /**
     * A position to put back: the block it had in the kept frame ({@code recorded}), or null when the take hadn't
     * changed it yet and it gets its block from before the take.
     */
    public record Restore(Position position, @Nullable OverdubTake.BlockChange recorded) {}

    /** The last frame kept when going back {@code ticks} from a recording of {@code frames} frames. */
    public static int keptFrame(int frames, int ticks) {
        if (frames <= 0) return -1;
        return Math.clamp(frames - 1L - Math.max(0, ticks), 0, frames - 1);
    }

    /**
     * Blocks to put back when frames after {@code kept} are dropped. {@code pending} are positions changed since
     * the last frame (not in any frame yet), {@code changes} the changed blocks of each frame that has any.
     */
    public static Collection<Restore> blocks(NavigableMap<Integer, List<OverdubTake.BlockChange>> changes, int kept, Set<Position> pending) {
        Map<Position, Restore> result = new LinkedHashMap<>();
        for (List<OverdubTake.BlockChange> frame : changes.tailMap(kept, false).values()) {
            for (OverdubTake.BlockChange change : frame) {
                result.putIfAbsent(new Position(change.dimension(), change.position()), null);
            }
        }
        for (Position position : pending) result.putIfAbsent(position, null);
        if (result.isEmpty()) return List.of();
        // What each of those positions looked like in the kept frame: its latest change up to that frame
        Map<Position, OverdubTake.BlockChange> atKept = new java.util.HashMap<>();
        for (List<OverdubTake.BlockChange> frame : changes.headMap(kept, true).values()) {
            for (OverdubTake.BlockChange change : frame) {
                Position position = new Position(change.dimension(), change.position());
                if (result.containsKey(position)) atKept.put(position, change);
            }
        }
        for (Map.Entry<Position, Restore> entry : result.entrySet()) {
            entry.setValue(new Restore(entry.getKey(), atKept.get(entry.getKey())));
        }
        return List.copyOf(result.values());
    }
}
