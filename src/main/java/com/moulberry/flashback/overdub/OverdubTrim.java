package com.moulberry.flashback.overdub;

/**
 * Trimming a take's clip from either edge. A clip at {@code tick} plays its recording from frame {@code skip}
 * for {@code length} ticks, so dragging the left edge moves the start and skips more (or fewer) frames
 * while the rest of the take stays where it was on the timeline.
 */
public final class OverdubTrim {
    public static final int MIN_LENGTH = 5;

    private OverdubTrim() {}

    public record Clip(int tick, int skip, int length) {}

    /**
     * The clip after its left edge is dragged to {@code target}. {@code recorded} is the full recording
     * (0 for an empty slot, which just changes its start and length), {@code minTick} the first free tick
     * (right after the keyframe before it on the same track).
     */
    public static Clip dragStart(int tick, int skip, int length, int recorded, int target, int minTick) {
        int end = tick + length;
        int earliest = Math.max(Math.max(0, minTick), recorded > 0 ? tick - Math.max(0, skip) : Integer.MIN_VALUE);
        if (recorded <= 0) earliest = Math.max(earliest, end - OverdubTake.MAX_DURATION_TICKS);
        int latest = end - Math.min(MIN_LENGTH, length);
        int start = Math.clamp(target, Math.min(earliest, latest), latest);
        int newSkip = recorded > 0 ? Math.max(0, skip + start - tick) : 0;
        return new Clip(start, newSkip, end - start);
    }

    /** Longest the clip can be with this many frames skipped. */
    public static int maxLength(int skip, int recorded) {
        return Math.max(1, recorded - Math.max(0, skip));
    }

    /** Ticks of the recording played from {@code skip}: 0 means "to the end of the recording". */
    public static int playTicks(int skip, int length, int recorded) {
        if (recorded <= 0) return 0;
        return length < maxLength(skip, recorded) ? length : 0;
    }

    /** How many frames of a take of {@code frames} play, given what the clip skips and keeps. */
    public static int playedFrames(int frames, int skip, int playTicks) {
        int available = Math.max(1, frames - Math.clamp(skip, 0, Math.max(0, frames - 1)));
        return playTicks > 0 ? Math.min(playTicks, available) : available;
    }

    /** The frame of the recording shown {@code local} ticks after the clip's start, and whether the clip is over. */
    public static int frameAt(int local, int frames, int skip, int playTicks) {
        int first = Math.clamp(skip, 0, Math.max(0, frames - 1));
        int played = playedFrames(frames, skip, playTicks);
        return first + Math.clamp(local, 0, played - 1);
    }
}
