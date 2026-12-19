package com.moulberry.flashback.overdub;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Playable copies of the world made for recording a take ("Overdub - name - 1a2b3c4d"). Current versions delete
 * theirs after the take; older ones left them in the world list, so they are cleared once at the title screen.
 */
public final class OverdubWorlds {
    // The name of the take, then 8 hex digits of a random id; Minecraft adds " (2)" when the folder exists
    private static final Pattern TEMPORARY = Pattern.compile("^Overdub - .+ - [0-9a-f]{8}( \\(\\d{1,4}\\))?$");

    private OverdubWorlds() {}

    public static boolean isTemporary(String folderName) {
        return folderName != null && TEMPORARY.matcher(folderName).matches();
    }

    /**
     * Folders in {@code saves} left behind by takes. {@code keep} (the world of a take being recorded) is never
     * in the list, neither is anything that isn't a world folder made for a take.
     */
    public static List<Path> leftovers(Path saves, Path keep) throws IOException {
        List<Path> result = new ArrayList<>();
        if (saves == null || !Files.isDirectory(saves)) return result;
        Path kept = keep == null ? null : keep.toAbsolutePath().normalize();
        try (Stream<Path> children = Files.list(saves)) {
            for (Path child : children.toList()) {
                Path folder = child.toAbsolutePath().normalize();
                if (!Files.isDirectory(folder, java.nio.file.LinkOption.NOFOLLOW_LINKS) || folder.equals(kept)) continue;
                if (!isTemporary(folder.getFileName().toString())) continue;
                // Only worlds: a folder of this name without level data isn't ours to remove
                if (!Files.isRegularFile(folder.resolve("level.dat")) && !Files.isRegularFile(folder.resolve("level.dat_old"))) continue;
                result.add(folder);
            }
        }
        return result;
    }
}
