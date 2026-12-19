package com.moulberry.flashback.overdub;

import java.util.function.IntUnaryOperator;

/**
 * The state of a replay character a stand-in shows while a take is recorded, as flags per sampled tick, and
 * what has to happen to the stand-in going from one tick to the next.
 */
public final class GhostAnimation {
    public static final int HURT = 1, USING = 2, USE_OFF_HAND = 4, DEAD = 8, INVISIBLE = 16, ON_FIRE = 32;
    /** A dead character lies this long, like a dead player, then it's gone. */
    public static final int DEATH_TICKS = 20;

    private GhostAnimation() {}

    public static int flags(boolean hurt, boolean using, boolean useOffHand, boolean dead, boolean invisible, boolean onFire) {
        return (hurt ? HURT : 0) | (using ? USING : 0) | (using && useOffHand ? USE_OFF_HAND : 0)
            | (dead ? DEAD : 0) | (invisible ? INVISIBLE : 0) | (onFire ? ON_FIRE : 0);
    }

    /**
     * @param hurt      flash red this tick
     * @param startUse  start using the item in the hand of {@code offHand}
     * @param stopUse   let go of the item in use
     * @param die       fall over now
     * @param revive    the stand-in was dying but the character is alive again: it comes back fresh
     * @param hide      the character died a while ago: no stand-in
     */
    public record Step(boolean hurt, boolean startUse, boolean stopUse, boolean die, boolean revive, boolean hide,
                       boolean invisible, boolean burning, boolean offHand) {}

    /**
     * {@code previous} is what the stand-in shows now (-1: nothing yet), {@code deadFor} how long the character
     * has been dead at this tick, {@code event} whether this tick is new (hurt flashes only once per tick).
     */
    public static Step step(int previous, int current, int deadFor, boolean event) {
        boolean dead = (current & DEAD) != 0;
        boolean wasDead = previous >= 0 && (previous & DEAD) != 0;
        boolean hide = dead && (deadFor >= DEATH_TICKS || (previous < 0 && deadFor > 0));
        boolean using = (current & USING) != 0 && !dead;
        boolean wasUsing = previous >= 0 && (previous & USING) != 0 && !wasDead;
        boolean handChanged = previous >= 0 && (previous & USE_OFF_HAND) != (current & USE_OFF_HAND);
        return new Step(event && (current & HURT) != 0 && !hide, using && !hide && (!wasUsing || handChanged),
            wasUsing && (!using || handChanged || hide), dead && !wasDead && !hide, wasDead && !dead,
            hide, (current & INVISIBLE) != 0, (current & ON_FIRE) != 0 && !dead, (current & USE_OFF_HAND) != 0);
    }

    /** Ticks the character has been dead at {@code index} (0 on the tick it died); {@code flagsAt} gives -1 for no sample. */
    public static int deadFor(IntUnaryOperator flagsAt, int index) {
        int count = 0;
        for (int i = index - 1; i >= 0 && count < DEATH_TICKS; i--) {
            int flags = flagsAt.applyAsInt(i);
            if (flags < 0 || (flags & DEAD) == 0) break;
            count++;
        }
        int now = flagsAt.applyAsInt(index);
        return now >= 0 && (now & DEAD) != 0 ? count : 0;
    }
}
