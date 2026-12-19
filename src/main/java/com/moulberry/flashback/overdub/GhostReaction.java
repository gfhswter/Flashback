package com.moulberry.flashback.overdub;

/**
 * How a stand-in the player of the take hit comes back to its recorded path: after the knockback it walks
 * back to where the recording has it. The numbers and the arithmetic, without the game.
 */
public final class GhostReaction {
    /** Ticks after a hit before a stand-in that has landed starts back. */
    public static final int RETURN_DELAY = 8;
    /** After this many ticks it starts back even if it never landed (water, a long fall). */
    public static final int RETURN_ANYWAY = 30;
    /** Blocks per tick on the way back, a brisk walk. */
    public static final double RETURN_SPEED = 0.22;
    /** Ticks on the way back after which blocks no longer stop it, so it can't stay stuck behind a wall. */
    public static final int GIVE_UP = 60;
    /** Closer than this to its path (horizontally) it is on it again. */
    public static final double REJOIN = 0.05;
    /** The path may be this much above or below (a jump, a step) when it rejoins. */
    public static final double REJOIN_HEIGHT = 1.3;
    /** A take holds its last frame; a push still there fades over this many ticks after the take. */
    public static final int FADE_TICKS = 10;

    private GhostReaction() {}

    public static boolean returning(int sinceHit, boolean onGround) {
        return sinceHit >= RETURN_ANYWAY || onGround && sinceHit >= RETURN_DELAY;
    }

    /** The horizontal offset {dx, dz} one step of {@code speed} closer to the path. */
    public static double[] approach(double dx, double dz, double speed) {
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance <= speed || distance < 1.0E-9) return new double[]{0, 0};
        double scale = (distance - speed) / distance;
        return new double[]{dx * scale, dz * scale};
    }

    public static boolean rejoins(double dx, double dy, double dz, boolean throughBlocks) {
        return dx * dx + dz * dz < REJOIN * REJOIN && (throughBlocks || Math.abs(dy) < REJOIN_HEIGHT);
    }

    /** How much of the push in the last frame of a take is left {@code ticksAfter} ticks after it ended. */
    public static double fade(int ticksAfter) {
        return Math.clamp(1.0 - ticksAfter / (double) FADE_TICKS, 0.0, 1.0);
    }
}
