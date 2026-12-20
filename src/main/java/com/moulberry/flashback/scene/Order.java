package com.moulberry.flashback.scene;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.UUID;

/** One thing an actor is told to do. What it remembers while doing it is kept by the {@link ActorBrain}, not here. */
public final class Order {
    public enum Kind {
        /** Stands where it is; looks at the target when there is one, else around. */
        STAY,
        /** Keeps near the target without getting in its way. */
        FOLLOW,
        /** Runs after the target; with {@link Order#hit} it also hits it. */
        CHASE,
        /** Fights the target, or everything of the kind it names, until nothing is left. */
        ATTACK,
        /** Runs away from the target. */
        FLEE,
        /** Goes to a place. */
        GO,
        /** Strolls around a place. */
        WANDER,
        /** Shoots the bow it holds at the target. */
        SHOOT,
        /** Digs out a block. */
        BREAK,
        /** Puts a block at a place. */
        PLACE,
        /** Uses a block: a door, a lever, a button. */
        USE_BLOCK,
        // Gestures: they can also be made on the way
        JUMP, SNEAK, SWING, USE, NOD, SHAKE, SPIN, DANCE, LOOK, SAY, SELECT, DROP
    }

    public enum Gait { AUTO, SNEAK, WALK, SPRINT }

    /** Who an order is about: one entity, or the nearest of a kind. */
    public record Target(@Nullable UUID entity, @Nullable EntityType<?> type, @Nullable Group group, String label) {
        public enum Group { ANIMALS, MONSTERS, MOBS, ACTORS }
    }

    public final Kind kind;
    public @Nullable Target target;
    public @Nullable Vec3 place;
    public @Nullable BlockPos block;
    public @Nullable BlockState state;
    public @Nullable Float yaw;
    public @Nullable String text;
    public Gait gait = Gait.AUTO;
    /** Blocks: how near to keep, how far to flee, how far to stroll. 0: what suits the order. */
    public double distance;
    /** How many times, for gestures and shots; 0 goes on and on where that makes sense. */
    public int count = 1;
    /** Ends after this many ticks; 0 goes on until it is done or the next order comes. */
    public int ticks;
    public boolean hit;
    /** Hits show and push, but take no health from a real player. */
    public boolean safe;

    public Order(Kind kind) {
        this.kind = kind;
    }

    public boolean isGesture() {
        return this.kind.ordinal() >= Kind.JUMP.ordinal();
    }

    /** Whether it only ends with the next order or its time. */
    public boolean isEndless() {
        return switch (this.kind) {
            case STAY, FOLLOW, CHASE, WANDER, FLEE, LOOK -> true;
            case SNEAK, DANCE, SPIN -> this.count == 0;
            default -> false;
        };
    }

    @Override
    public String toString() {
        String name = this.kind.name().toLowerCase(Locale.ROOT);
        if (this.target != null) name += " " + this.target.label();
        else if (this.place != null) name += String.format(Locale.ROOT, " %.1f %.1f %.1f", this.place.x, this.place.y, this.place.z);
        else if (this.block != null) name += " " + this.block.toShortString();
        return name;
    }
}
