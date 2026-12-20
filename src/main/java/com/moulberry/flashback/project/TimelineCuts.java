package com.moulberry.flashback.project;

import java.util.ArrayList;
import java.util.List;

/**
 * The parts of a project's timeline that are trimmed away: the start and the end of a recording that should not be in
 * the film. They stay on the timeline, where they are shown as cut, so no keyframe ever moves; playback and export jump
 * over them.
 * <p>
 * A cut is a range of ticks, the first one inside and the last one outside. Immutable.
 */
public final class TimelineCuts {

    public static final TimelineCuts NONE = new TimelineCuts(new int[0]);

    /** from, to, from, to, ... in order, never touching. */
    private final int[] bounds;

    private TimelineCuts(int[] bounds) {
        this.bounds = bounds;
    }

    public static TimelineCuts of(ReplayProject project) {
        int count = project.recordings.size();
        int[] lengths = new int[count];
        List<RecordingCuts> cuts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            lengths[i] = project.recordings.get(i).ticks();
            cuts.add(project.recordings.get(i).cuts());
        }
        return of(lengths, cuts);
    }

    /**
     * @param lengths the lengths of the recordings, in order
     * @param cuts what is taken out of each, in its own ticks
     */
    public static TimelineCuts of(int[] lengths, List<RecordingCuts> cuts) {
        List<int[]> ranges = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < lengths.length; i++) {
            int length = Math.max(0, lengths[i]);
            int end = start + length;
            List<Integer> own = i < cuts.size() ? cuts.get(i).fitted(length).cuts() : List.of();
            for (int k = 0; k + 1 < own.size(); k += 2) {
                int from = own.get(k);
                int to = own.get(k + 1);
                // The tick where a recording ends still shows that recording (the next one only appears a tick later),
                // and the very last tick of the timeline is the end of the last one: both go with a cut at its end
                add(ranges, start + from, to >= length ? end + 1 : start + to);
            }
            start = end;
        }
        int[] bounds = new int[ranges.size() * 2];
        for (int i = 0; i < ranges.size(); i++) {
            bounds[i * 2] = ranges.get(i)[0];
            bounds[i * 2 + 1] = ranges.get(i)[1];
        }
        return new TimelineCuts(bounds);
    }

    private static void add(List<int[]> ranges, int from, int to) {
        if (to <= from) {
            return;
        }
        if (!ranges.isEmpty() && ranges.getLast()[1] >= from) {
            ranges.getLast()[1] = Math.max(ranges.getLast()[1], to);
        } else {
            ranges.add(new int[]{from, to});
        }
    }

    public boolean isEmpty() {
        return this.bounds.length == 0;
    }

    public int count() {
        return this.bounds.length / 2;
    }

    public int from(int index) {
        return this.bounds[index * 2];
    }

    public int to(int index) {
        return this.bounds[index * 2 + 1];
    }

    public boolean contains(int tick) {
        return this.skip(tick) != tick;
    }

    /** The tick itself, or when it is cut away, the first tick after that cut. */
    public int skip(int tick) {
        for (int i = 0; i < this.bounds.length; i += 2) {
            if (tick < this.bounds[i]) {
                break;
            }
            if (tick < this.bounds[i + 1]) {
                return this.bounds[i + 1];
            }
        }
        return tick;
    }

    /** The last tick before this one that is played, -1 when there is none. */
    public int before(int tick) {
        int candidate = tick - 1;
        for (int i = this.bounds.length - 2; i >= 0; i -= 2) {
            if (candidate >= this.bounds[i] && candidate < this.bounds[i + 1]) {
                candidate = this.bounds[i] - 1;
            }
        }
        return candidate;
    }

    /** Whether going from one tick that is played to a later one passes over a cut. */
    public boolean between(int before, int after) {
        for (int i = 0; i < this.bounds.length; i += 2) {
            if (this.bounds[i] > before && this.bounds[i] <= after) {
                return true;
            }
        }
        return false;
    }

    /** How many of the first {@code total} ticks are cut away. */
    public int cutTicks(int total) {
        int cut = 0;
        for (int i = 0; i < this.bounds.length; i += 2) {
            cut += Math.max(0, Math.min(total, this.bounds[i + 1]) - Math.min(total, this.bounds[i]));
        }
        return cut;
    }

}
