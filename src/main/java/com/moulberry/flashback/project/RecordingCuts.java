package com.moulberry.flashback.project;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * How one recording is cut up, like with a razor in a video editor. Everything is in ticks of the recording itself, so
 * it follows the recording when the order in a project changes.
 *
 * @param cuts the pieces that are taken out of the film: from, to, from, to, ... in order, never touching
 * @param splits where the recording is cut through without anything being taken out yet, in order
 */
public record RecordingCuts(List<Integer> cuts, List<Integer> splits) {

    public static final RecordingCuts NONE = new RecordingCuts(List.of(), List.of());

    public RecordingCuts {
        cuts = List.copyOf(cuts);
        splits = List.copyOf(splits);
    }

    public boolean isEmpty() {
        return this.cuts.isEmpty() && this.splits.isEmpty();
    }

    /** How many ticks are taken out. */
    public int cutTicks() {
        int ticks = 0;
        for (int i = 0; i + 1 < this.cuts.size(); i += 2) {
            ticks += this.cuts.get(i + 1) - this.cuts.get(i);
        }
        return ticks;
    }

    /** The same, made to fit a recording of this length: in order, merged, nothing outside of it. */
    public RecordingCuts fitted(int ticks) {
        return build(ranges(this.cuts), this.splits, ticks);
    }

    private static List<int[]> ranges(List<Integer> flat) {
        List<int[]> ranges = new ArrayList<>();
        for (int i = 0; i + 1 < flat.size(); i += 2) {
            ranges.add(new int[]{flat.get(i), flat.get(i + 1)});
        }
        return ranges;
    }

    private static RecordingCuts build(List<int[]> ranges, Iterable<Integer> splits, int ticks) {
        List<int[]> sorted = new ArrayList<>();
        for (int[] range : ranges) {
            int from = Math.max(0, Math.min(ticks, range[0]));
            int to = Math.max(0, Math.min(ticks, range[1]));
            if (to > from) {
                sorted.add(new int[]{from, to});
            }
        }
        sorted.sort((a, b) -> Integer.compare(a[0], b[0]));
        List<int[]> merged = new ArrayList<>();
        for (int[] range : sorted) {
            if (!merged.isEmpty() && merged.getLast()[1] >= range[0]) {
                merged.getLast()[1] = Math.max(merged.getLast()[1], range[1]);
            } else {
                merged.add(range);
            }
        }

        List<Integer> flat = new ArrayList<>();
        for (int[] range : merged) {
            flat.add(range[0]);
            flat.add(range[1]);
        }
        TreeSet<Integer> kept = new TreeSet<>();
        for (int split : splits) {
            if (split <= 0 || split >= ticks) {
                continue;
            }
            boolean needed = true;
            for (int[] range : merged) {
                // Inside a piece that is taken out, or at its edge, where there is a border anyway
                if (split >= range[0] && split <= range[1]) {
                    needed = false;
                    break;
                }
            }
            if (needed) {
                kept.add(split);
            }
        }
        if (flat.isEmpty() && kept.isEmpty()) {
            return NONE;
        }
        return new RecordingCuts(flat, new ArrayList<>(kept));
    }

    /** Cut through at this tick: the tick itself is the first one of the piece to the right. */
    public RecordingCuts withSplit(int tick, int ticks) {
        List<Integer> splits = new ArrayList<>(this.splits);
        splits.add(tick);
        return build(ranges(this.cuts), splits, ticks);
    }

    /** These ticks are taken out of the film. */
    public RecordingCuts withCut(int from, int to, int ticks) {
        List<int[]> ranges = ranges(this.cuts);
        ranges.add(new int[]{from, to});
        return build(ranges, this.splits, ticks);
    }

    /** These ticks are back in the film. They stay a piece of their own, so they can be taken out again with a click. */
    public RecordingCuts withoutCut(int from, int to, int ticks) {
        List<int[]> ranges = new ArrayList<>();
        for (int[] range : ranges(this.cuts)) {
            if (range[1] <= from || range[0] >= to) {
                ranges.add(range);
                continue;
            }
            if (range[0] < from) {
                ranges.add(new int[]{range[0], from});
            }
            if (range[1] > to) {
                ranges.add(new int[]{to, range[1]});
            }
        }
        List<Integer> splits = new ArrayList<>(this.splits);
        splits.add(from);
        splits.add(to);
        return build(ranges, splits, ticks);
    }

    /**
     * The piece this tick is in: its first tick, the tick after its last one, and 1 when it is taken out of the film.
     * Pieces end where the recording is cut through and where something is taken out.
     */
    public int[] piece(int tick, int ticks) {
        tick = Math.max(0, Math.min(Math.max(0, ticks - 1), tick));
        for (int i = 0; i + 1 < this.cuts.size(); i += 2) {
            if (tick >= this.cuts.get(i) && tick < this.cuts.get(i + 1)) {
                return new int[]{this.cuts.get(i), this.cuts.get(i + 1), 1};
            }
        }
        int from = 0;
        int to = ticks;
        for (int split : this.splits) {
            if (split <= tick) {
                from = Math.max(from, split);
            } else {
                to = Math.min(to, split);
            }
        }
        for (int i = 0; i + 1 < this.cuts.size(); i += 2) {
            if (this.cuts.get(i + 1) <= tick) {
                from = Math.max(from, this.cuts.get(i + 1));
            } else {
                to = Math.min(to, this.cuts.get(i));
            }
        }
        return new int[]{from, to, 0};
    }

    /** All pieces in order, each as in {@link #piece}. */
    public List<int[]> pieces(int ticks) {
        List<int[]> pieces = new ArrayList<>();
        int tick = 0;
        while (tick < ticks) {
            int[] piece = this.piece(tick, ticks);
            if (piece[1] <= tick) {
                break;
            }
            pieces.add(piece);
            tick = piece[1];
        }
        return pieces;
    }

    public void write(JsonObject json) {
        if (!this.cuts.isEmpty()) {
            JsonArray array = new JsonArray();
            for (int i = 0; i + 1 < this.cuts.size(); i += 2) {
                JsonArray range = new JsonArray();
                range.add(this.cuts.get(i));
                range.add(this.cuts.get(i + 1));
                array.add(range);
            }
            json.add("cuts", array);
        }
        if (!this.splits.isEmpty()) {
            JsonArray array = new JsonArray();
            for (int split : this.splits) {
                array.add(split);
            }
            json.add("splits", array);
        }
    }

    /** Also reads the trimming of the first version: ticks cut from the start and from the end. */
    public static RecordingCuts read(JsonObject json, int ticks) {
        try {
            List<int[]> ranges = new ArrayList<>();
            List<Integer> splits = new ArrayList<>();
            if (json.has("cuts")) {
                for (JsonElement element : json.getAsJsonArray("cuts")) {
                    JsonArray range = element.getAsJsonArray();
                    ranges.add(new int[]{range.get(0).getAsInt(), range.get(1).getAsInt()});
                }
            }
            if (json.has("splits")) {
                for (JsonElement element : json.getAsJsonArray("splits")) {
                    splits.add(element.getAsInt());
                }
            }
            int trimStart = json.has("trimStart") ? json.get("trimStart").getAsInt() : 0;
            int trimEnd = json.has("trimEnd") ? json.get("trimEnd").getAsInt() : 0;
            if (trimStart > 0) {
                ranges.add(new int[]{0, trimStart});
            }
            if (trimEnd > 0) {
                ranges.add(new int[]{ticks - trimEnd, ticks});
            }
            RecordingCuts cuts = build(ranges, splits, ticks);
            // Something of it must be left
            return cuts.cutTicks() >= ticks ? NONE : cuts;
        } catch (Exception e) {
            return NONE;
        }
    }

}
