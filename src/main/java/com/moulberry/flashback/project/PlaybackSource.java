package com.moulberry.flashback.project;

import com.moulberry.flashback.record.FlashbackMeta;

import java.nio.file.FileSystem;

/**
 * One recording that is played: its opened zip and what its metadata says. A normal replay has one, a project has
 * one for each of its recordings, in the order they are on the timeline.
 */
public record PlaybackSource(FileSystem fileSystem, FlashbackMeta metadata) {

    /** Where a recording lies on the timeline of what is played. */
    public record Segment(String name, int startTick, int lengthTicks) {
        public int endTick() {
            return this.startTick + this.lengthTicks;
        }
    }

}
