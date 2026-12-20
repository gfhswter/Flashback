package com.moulberry.flashback.project;

import java.util.List;
import java.util.TreeMap;

/**
 * Empty room on the timeline of the film: the pieces of the recordings can be moved apart, and what is between them is
 * black in the render. The replay itself has no such room, so a gap is "in front of" a tick of the replay: when playback
 * gets there it first waits for as long as the gap is.
 * <p>
 * Immutable.
 */
public final class TimelineGaps {

    public static final TimelineGaps NONE = new TimelineGaps(new int[0], new int[0]);

    private final int[] ticks;
    private final int[] lengths;

    private TimelineGaps(int[] ticks, int[] lengths) {
        this.ticks = ticks;
        this.lengths = lengths;
    }

    /**
     * @param lengths the lengths of the recordings, in order
     * @param recordings how each is cut up, in its own ticks
     * @param cuts the same as ticks of the timeline that are taken out
     */
    public static TimelineGaps of(int[] lengths, List<RecordingCuts> recordings, TimelineCuts cuts) {
        TreeMap<Integer, Integer> room = new TreeMap<>();
        int start = 0;
        int total = 0;
        for (int length : lengths) {
            total += Math.max(0, length);
        }
        for (int i = 0; i < lengths.length; i++) {
            int length = Math.max(0, lengths[i]);
            List<Integer> own = i < recordings.size() ? recordings.get(i).fitted(length).gaps() : List.of();
            for (int k = 0; k + 1 < own.size(); k += 2) {
                int tick = tickOf(start, i, own.get(k));
                tick = cuts.skip(tick);
                if (tick <= total && own.get(k + 1) > 0) {
                    room.merge(tick, own.get(k + 1), Integer::sum);
                }
            }
            start += length;
        }
        if (room.isEmpty()) {
            return NONE;
        }
        int[] ticks = new int[room.size()];
        int[] gapLengths = new int[room.size()];
        int index = 0;
        for (var entry : room.entrySet()) {
            ticks[index] = entry.getKey();
            gapLengths[index] = entry.getValue();
            index += 1;
        }
        return new TimelineGaps(ticks, gapLengths);
    }

    /**
     * The tick of the timeline a gap in front of this tick of a recording is in front of. The tick where a recording
     * ends still shows that recording, the next one only appears a tick later: the gap goes between the two.
     */
    public static int tickOf(int recordingStart, int recordingIndex, int tickInRecording) {
        return recordingStart + tickInRecording + (tickInRecording == 0 && recordingIndex > 0 ? 1 : 0);
    }

    public boolean isEmpty() {
        return this.ticks.length == 0;
    }

    public int count() {
        return this.ticks.length;
    }

    public int tick(int index) {
        return this.ticks[index];
    }

    public int length(int index) {
        return this.lengths[index];
    }

    /** How much empty room is in front of this tick. */
    public int at(int tick) {
        for (int i = 0; i < this.ticks.length; i++) {
            if (this.ticks[i] == tick) {
                return this.lengths[i];
            }
        }
        return 0;
    }

    /** All the empty room together. */
    public int total() {
        int total = 0;
        for (int length : this.lengths) {
            total += length;
        }
        return total;
    }

    /** The empty room in front of ticks after {@code from}, up to and with {@code to}. */
    public int between(int from, int to) {
        int total = 0;
        for (int i = 0; i < this.ticks.length; i++) {
            if (this.ticks[i] > from && this.ticks[i] <= to) {
                total += this.lengths[i];
            }
        }
        return total;
    }

}
