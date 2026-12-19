package com.moulberry.flashback.overdub;

/**
 * While a take plays in real time the viewer's client and the replay server tick on separate clocks: in one client
 * tick the recorded swing phase of this tick may not have arrived yet, in the next two arrive at once. Writing the
 * recorded phase over the character after every client tick then draws one step of the swing twice (the arm jerks
 * back) and skips another. The client simulates a swing by itself, exactly like the recording did, so as long as
 * its own phase is within a tick of the recorded one it is left alone and the arm moves evenly.
 */
public final class SwingSync {
    private SwingSync() {}

    /**
     * @param localTime   the client's swingTime (-1 right after a swing began, before its first tick)
     * @param localAttack the client's attackAnim
     * @return true when the client's own swing is the recorded one, at most a tick apart
     */
    public static boolean follows(boolean localSwinging, int localTime, float localAttack, boolean localOffHand,
                                  boolean swinging, int time, float attack, boolean offHand) {
        if (!localSwinging && !swinging) return true;
        if (localSwinging && swinging) {
            if (localOffHand != offHand) return false;
            // Just begun on the client; the recording is at the start of a swing too
            if (localTime < 0) return time <= 1;
            if (Math.abs(localTime - time) > 1) return false;
            // The same swing length: an item or effect the client doesn't know changes the recorded one
            return localTime == 0 || time == 0 || Math.abs(localAttack / localTime - attack / time) < 1e-3f;
        }
        // One side has already finished: the other must be in its last tick
        return localSwinging ? lastTick(localTime, localAttack) : lastTick(time, attack);
    }

    private static boolean lastTick(int time, float attack) {
        return time > 0 && attack + attack / time >= 0.999f;
    }
}
