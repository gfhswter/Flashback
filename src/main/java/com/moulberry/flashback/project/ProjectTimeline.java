package com.moulberry.flashback.project;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Where ticks go when the recordings of a project change places. Each recording keeps its keyframes: they move along
 * with it, and those of a removed recording are dropped.
 */
public final class ProjectTimeline {

    public static final int REMOVED = -1;

    private final int[] oldLengths;
    private final int[] oldStarts;
    /** For each old recording: where it starts now, or {@link #REMOVED}. */
    private final int[] newStarts;
    private final int[] usableLengths;
    private final int oldTotal;
    private final int newTotal;

    /**
     * @param oldLengths lengths of the recordings before, in order
     * @param newLengths lengths of the recordings after, in order
     * @param origins for each recording after: its index before, or -1 when it was just added
     */
    public ProjectTimeline(int[] oldLengths, int[] newLengths, int[] origins) {
        if (newLengths.length != origins.length) {
            throw new IllegalArgumentException("newLengths and origins must have the same size");
        }
        this.oldLengths = oldLengths.clone();
        this.oldStarts = starts(oldLengths);
        this.oldTotal = Arrays.stream(oldLengths).sum();
        this.newTotal = Arrays.stream(newLengths).sum();
        this.newStarts = new int[oldLengths.length];
        this.usableLengths = new int[oldLengths.length];
        Arrays.fill(this.newStarts, REMOVED);

        int[] starts = starts(newLengths);
        for (int i = 0; i < origins.length; i++) {
            int origin = origins[i];
            if (origin < 0 || origin >= oldLengths.length || this.newStarts[origin] != REMOVED) {
                continue;
            }
            this.newStarts[origin] = starts[i];
            // The very last tick of the timeline belongs to the last recording, the end of any other is already
            // the first tick of the next one
            this.usableLengths[origin] = i == origins.length - 1 ? newLengths[i] + 1 : newLengths[i];
        }
    }

    private static int[] starts(int[] lengths) {
        int[] starts = new int[lengths.length];
        int tick = 0;
        for (int i = 0; i < lengths.length; i++) {
            starts[i] = tick;
            tick += lengths[i];
        }
        return starts;
    }

    public int newTotal() {
        return this.newTotal;
    }

    /** Nothing already on the timeline moves, e.g. when recordings were only added at the end. */
    public boolean changesNothing() {
        for (int i = 0; i < this.oldLengths.length; i++) {
            if (this.newStarts[i] != this.oldStarts[i] || this.usableLengths[i] < this.oldLengths[i]) {
                return false;
            }
        }
        return true;
    }

    /** The index of the old recording this tick was in. The end of the timeline counts to the last one. */
    private int recordingAt(int tick) {
        int found = -1;
        for (int i = 0; i < this.oldStarts.length; i++) {
            if (this.oldLengths[i] > 0 && tick >= this.oldStarts[i]) {
                found = i;
            }
        }
        return found;
    }

    /** Where this tick is now, or {@link #REMOVED} when its recording is gone. */
    public int map(int tick) {
        if (tick < 0) {
            return REMOVED;
        }
        int recording = this.recordingAt(tick);
        if (recording < 0 || this.newStarts[recording] == REMOVED || this.usableLengths[recording] <= 0) {
            return REMOVED;
        }
        int inRecording = tick - this.oldStarts[recording];
        if (inRecording > this.oldLengths[recording]) {
            return REMOVED;
        }
        return this.newStarts[recording] + Math.min(inRecording, this.usableLengths[recording] - 1);
    }

    /**
     * The export range (inclusive start, end) after the change, or null when it no longer makes sense: one of its ends
     * is gone, or what was between them is not one piece in the same order any more. -1 means "not set", as in a scene.
     */
    public int[] mapRange(int start, int end) {
        if (start < 0 && end < 0) {
            return null;
        }
        int from = Math.max(0, start);
        int to = end < 0 ? this.oldTotal : Math.min(end, this.oldTotal);
        int first = this.recordingAt(from);
        // A range that ends exactly where a recording ends does not touch the next one
        int last = to > from ? this.recordingAt(to - 1) : this.recordingAt(to);
        if (first < 0 || last < first || this.newStarts[first] == REMOVED) {
            return null;
        }
        int expected = this.newStarts[first];
        List<Integer> kept = new ArrayList<>();
        for (int i = first; i <= last; i++) {
            if (this.newStarts[i] != expected) {
                return null;
            }
            expected += this.oldLengths[i];
            kept.add(i);
        }
        int offset = this.newStarts[first] - this.oldStarts[first];
        int newEnd = Math.min(this.newTotal, to + offset);
        return kept.isEmpty() || from + offset > newEnd ? null : new int[]{from + offset, newEnd};
    }

}
