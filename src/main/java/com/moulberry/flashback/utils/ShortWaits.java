package com.moulberry.flashback.utils;

import com.moulberry.flashback.Flashback;
import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;

/**
 * Windows 11 lets a program whose window can't be seen sleep for at least 15 milliseconds, however little it asked for.
 * An export waits for the server of the replay in every tick, so a covered or minimized game exported at half the speed.
 */
public final class ShortWaits {

    private static final int PROCESS_POWER_THROTTLING = 4;
    private static final int IGNORE_TIMER_RESOLUTION = 4;

    private static boolean allowed = false;

    private ShortWaits() {
    }

    /** Asks Windows to keep the waits of this game as short as they are with the window in front. */
    public static synchronized void allow() {
        if (allowed || !Platform.isWindows()) {
            return;
        }
        allowed = true;
        try (Memory state = new Memory(12)) {
            state.setInt(0, 1); // Version
            state.setInt(4, IGNORE_TIMER_RESOLUTION); // What is decided here instead of by Windows
            state.setInt(8, 0); // Off
            int done = Function.getFunction("kernel32", "SetProcessInformation")
                .invokeInt(new Object[]{Pointer.createConstant(-1L), PROCESS_POWER_THROTTLING, state, 12});
            if (done == 0) {
                Flashback.LOGGER.info("Windows keeps the long waits of a hidden game");
            }
        } catch (Throwable t) {
            // Older versions of Windows don't know this, and don't do it either
            Flashback.LOGGER.info("Unable to ask for short waits: {}", t.toString());
        }
    }

}
