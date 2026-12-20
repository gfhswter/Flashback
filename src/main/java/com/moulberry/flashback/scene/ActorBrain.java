package com.moulberry.flashback.scene;

import com.moulberry.flashback.Flashback;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Plays an actor the way a person plays: it presses the movement keys and turns the mouse, so it speeds up, slips, jumps
 * and takes knockback like everybody else. Nothing is exact on purpose: the mouse trails what it looks at, everybody
 * reacts a moment later and keeps to a side of its own, so a group never moves as one.
 */
public final class ActorBrain {
    private static final double REACH = 2.9;

    private final Actor actor;
    private final Random random = new Random();
    // Who it is: how fast its hand is, how eagerly it jumps, the side it keeps to
    private final float handSpeed = 0.85f + this.random.nextFloat() * 0.35f;
    private final float jumpy = this.random.nextFloat();
    private final double side = this.random.nextDouble() * 2 - 1;

    private final List<Order> queue = new ArrayList<>();
    private final List<Running> gestures = new ArrayList<>();
    private @Nullable Running current;
    private int reaction;

    // The keys and the mouse this tick
    private @Nullable Vec3 moveTo;
    private @Nullable Vec3 lookAt;
    private Order.Gait gait = Order.Gait.WALK;
    private boolean jump;
    private boolean sneak;
    private boolean backOff;
    private int strafe;
    private float extraYaw, extraPitch;

    // The mouse: how fast it moves now, and the unsteady hand
    private float yawSpeed, pitchSpeed, yawDrift, pitchDrift;
    private float glanceYaw, glancePitch = 6;
    private @Nullable Entity glanceAt;
    private int nextGlance = 20;

    // The way there
    private List<WalkGrid.Step> path = List.of();
    private int pathAt;
    private @Nullable Vec3 pathGoal;
    private int pathAge;
    private boolean direct;
    private int smoothIn;
    private @Nullable Vec3 stuckAt;
    private int stuckFor;
    private int sideStep;
    private int hopIn;

    /** An order being carried out. */
    private static final class Running {
        final Order order;
        int age;
        int done;
        int wait;
        int strafeFor;
        boolean started;
        boolean settled;
        float progress;
        @Nullable LivingEntity victim;
        @Nullable Vec3 spot;

        Running(Order order) {
            this.order = order;
        }
    }

    ActorBrain(Actor actor) {
        this.actor = actor;
    }

    // ---- Orders ----

    /** Server thread. Replaces what it is doing; without orders it stands and looks around. */
    public void orders(List<Order> orders) {
        this.letGo();
        this.queue.clear();
        this.queue.addAll(orders);
        this.current = null;
        this.gestures.clear();
        this.forgetPath();
        this.reaction = 2 + this.random.nextInt(8);
    }

    /** Server thread. After what it is doing already; an order without an end of its own ends with it. */
    public void then(List<Order> orders) {
        if (this.current != null && this.current.order.ticks == 0 && this.current.order.isEndless()) {
            this.letGo();
            this.current = null;
        }
        this.queue.addAll(orders);
    }

    /** Server thread. A gesture on the way; what it is doing goes on. */
    public void gesture(Order order) {
        this.gestures.add(new Running(order));
    }

    /** What is left to do, the current order first. */
    public List<Order> remaining() {
        List<Order> orders = new ArrayList<>();
        if (this.current != null) orders.add(this.current.order);
        orders.addAll(this.queue);
        return orders;
    }

    public String describe() {
        List<Order> orders = this.remaining();
        return orders.isEmpty() ? "stay" : String.join(", then ", orders.stream().map(Order::toString).toList());
    }

    /** It was put somewhere else. */
    void placed() {
        this.forgetPath();
        this.yawSpeed = this.pitchSpeed = 0;
        this.glanceAt = null;
        this.glanceYaw = this.actor.getYRot();
        this.nextGlance = 10 + this.random.nextInt(40);
    }

    // ---- Every tick ----

    void tick() {
        this.moveTo = null;
        this.lookAt = null;
        this.gait = Order.Gait.WALK;
        this.jump = this.sneak = this.backOff = false;
        this.strafe = 0;
        this.extraYaw = this.extraPitch = 0;
        try {
            if (this.reaction > 0) {
                this.reaction--;
            } else {
                if (this.current == null && !this.queue.isEmpty()) {
                    this.current = new Running(this.queue.removeFirst());
                    this.forgetPath();
                }
                if (this.current != null && (this.run(this.current) || this.over(this.current))) {
                    this.letGo();
                    this.current = null;
                }
            }
            this.gestures.removeIf(gesture -> this.run(gesture) || this.over(gesture));
        } catch (RuntimeException error) {
            Flashback.LOGGER.error("An actor could not do what it was told: {}", this.describe(), error);
            this.current = null;
            this.gestures.clear();
        }
        this.turn();
        this.move();
    }

    private boolean over(Running run) {
        return run.order.ticks > 0 && run.age >= run.order.ticks;
    }

    /** Puts down what it was holding up for an order. */
    private void letGo() {
        if (this.actor.isUsingItem()) this.actor.stopUsingItem();
        if (this.current != null && this.current.order.kind == Order.Kind.BREAK && this.current.order.block != null) {
            this.actor.level().destroyBlockProgress(this.actor.getId(), this.current.order.block, -1);
        }
    }

    /** One tick of an order; true when it is done. */
    private boolean run(Running run) {
        run.age++;
        Order order = run.order;
        return switch (order.kind) {
            case STAY -> {
                LivingEntity target = this.target(order.target, run);
                if (target != null) this.lookAt = target.getEyePosition();
                else if (order.place != null) this.lookAt = order.place;
                yield false;
            }
            case FOLLOW -> this.follow(run);
            case CHASE -> this.chase(run);
            case ATTACK -> this.attack(run);
            case FLEE -> this.flee(run);
            case GO -> this.go(run);
            case WANDER -> this.wander(run);
            case SHOOT -> this.shoot(run);
            case BREAK -> this.breakBlock(run);
            case PLACE -> this.placeBlock(run);
            case USE_BLOCK -> this.useBlock(run);
            case JUMP -> {
                if (run.wait > 0) {
                    run.wait--;
                } else if (this.actor.onGround()) {
                    this.jump = true;
                    run.done++;
                    run.wait = 3 + this.random.nextInt(5);
                }
                yield order.count > 0 && run.done >= order.count;
            }
            case SNEAK -> {
                // A count is up and down that many times, 0 stays down
                this.sneak = order.count == 0 || run.age % 8 < 4;
                yield order.count > 0 && run.age >= order.count * 8;
            }
            case SWING -> {
                if (run.wait > 0) {
                    run.wait--;
                } else {
                    this.actor.swing(InteractionHand.MAIN_HAND, true);
                    run.done++;
                    run.wait = 6 + this.random.nextInt(4);
                }
                yield order.count > 0 && run.done >= order.count;
            }
            case USE -> {
                if (!run.started) {
                    run.started = true;
                    InteractionHand hand = this.actor.getMainHandItem().isEmpty() ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
                    ItemStack stack = this.actor.getItemInHand(hand);
                    if (!stack.isEmpty()) {
                        var result = this.actor.gameMode.useItem(this.actor, this.actor.level(), stack, hand);
                        if (result.consumesAction() && !this.actor.isUsingItem()) this.actor.swing(hand, true);
                    }
                }
                if (order.ticks > 0 && run.age >= order.ticks && this.actor.isUsingItem()) this.actor.releaseUsingItem();
                yield !this.actor.isUsingItem();
            }
            case NOD -> {
                this.extraPitch = (float) Math.sin(run.age * 0.75) * 22;
                yield run.age >= Math.max(1, order.count) * 8.4;
            }
            case SHAKE -> {
                this.extraYaw = (float) Math.sin(run.age * 0.7) * 30;
                yield run.age >= Math.max(1, order.count) * 9;
            }
            case SPIN -> {
                this.extraYaw = 32 + run.age % 2;
                this.glanceYaw = this.actor.getYRot();
                yield order.count > 0 && run.age >= order.count * 24;
            }
            case DANCE -> {
                int beat = run.age / 5;
                this.sneak = beat % 2 == 0;
                this.extraYaw = (float) Math.sin(run.age * 0.35) * 50;
                if (beat % 8 == 7 && this.actor.onGround()) this.jump = true;
                if (run.age % 10 == 0) this.actor.swing(beat % 4 < 2 ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND, true);
                yield order.count > 0 && run.age >= order.count * 40;
            }
            case LOOK -> {
                LivingEntity target = this.target(order.target, run);
                if (target != null) this.lookAt = target.getEyePosition();
                else if (order.place != null) this.lookAt = order.place;
                else if (order.yaw != null) this.lookAt = this.actor.getEyePosition().add(Vec3.directionFromRotation(0, order.yaw).scale(8));
                yield order.ticks == 0 && order.target == null && run.age > 12;
            }
            case SAY -> {
                this.actor.level().getServer().getPlayerList().broadcastSystemMessage(
                    Component.literal("<" + this.actor.getGameProfile().name() + "> " + (order.text == null ? "" : order.text)), false);
                yield true;
            }
            case SELECT -> {
                this.actor.getInventory().setSelectedSlot(Math.clamp(order.count, 0, 8));
                yield true;
            }
            case DROP -> {
                this.actor.drop(false);
                this.actor.swing(InteractionHand.MAIN_HAND, true);
                yield true;
            }
        };
    }

    // ---- Who ----

    private @Nullable LivingEntity target(@Nullable Order.Target target, Running run) {
        if (target == null) return null;
        ServerLevel level = this.actor.level();
        if (target.entity() != null) {
            // By its id every time: somebody who died and came back is somebody new to the game
            return level.getEntity(target.entity()) instanceof LivingEntity living && living.isAlive() && living != this.actor ? living : null;
        }
        if (run.victim != null && run.victim.isAlive() && !run.victim.isRemoved() && run.victim.distanceToSqr(this.actor) < 64 * 64) return run.victim;
        LivingEntity best = null;
        double bestScore = Double.MAX_VALUE;
        for (Entity entity : level.getEntities(this.actor, this.actor.getBoundingBox().inflate(48, 24, 48))) {
            if (!(entity instanceof LivingEntity living) || !living.isAlive() || !matches(target, living)) continue;
            // Not those in the caves under the scene
            boolean seen = this.actor.hasLineOfSight(living);
            double height = Math.abs(living.getY() - this.actor.getY());
            if (!seen && height > 7) continue;
            double score = living.distanceTo(this.actor) + height + (seen ? 0 : 8);
            // Two actors rather take two pigs than the same one
            for (Actor other : Cast.actors()) {
                if (other != this.actor && other.brain.current != null && other.brain.current.victim == living) score += 5;
            }
            if (score < bestScore) {
                best = living;
                bestScore = score;
            }
        }
        run.victim = best;
        return best;
    }

    private static boolean matches(Order.Target target, LivingEntity entity) {
        if (target.type() != null) return entity.getType() == target.type();
        if (target.group() == null) return false;
        return switch (target.group()) {
            case ANIMALS -> entity instanceof Animal;
            case MONSTERS -> entity instanceof Enemy;
            case MOBS -> entity instanceof Mob;
            case ACTORS -> entity instanceof Actor;
        };
    }

    private static Vec3 chest(LivingEntity entity) {
        return entity.position().add(0, entity.getBbHeight() * 0.72, 0);
    }

    private static double speed(LivingEntity entity) {
        double x = entity.getX() - entity.xo, z = entity.getZ() - entity.zo;
        Vec3 known = entity.getKnownMovement();
        return Math.max(Math.sqrt(x * x + z * z), known.horizontalDistance());
    }

    private boolean sameHeight(Entity entity) {
        return Math.abs(entity.getY() - this.actor.getY()) < 2.5;
    }

    // ---- Orders that move ----

    private boolean follow(Running run) {
        Order order = run.order;
        LivingEntity target = this.target(order.target, run);
        if (target == null) return false;
        double near = order.distance > 0 ? order.distance : 2.6;
        double distance = this.flat(target.position());
        boolean moving = speed(target) > 0.06;
        // Walks on once they are a few steps ahead, and a moment after they left
        if (run.settled) {
            if (distance > near + 1.6 + this.jumpy || !this.sameHeight(target)) {
                if (run.wait++ > 3 + this.jumpy * 8) run.settled = false;
            } else {
                run.wait = 0;
            }
        }
        if (!run.settled) {
            Vec3 goal = moving ? this.behind(target, near) : target.position();
            boolean hurry = distance > near + 2.5 || target.isSprinting() && distance > near;
            this.gait = this.gait(order, hurry ? Order.Gait.SPRINT : Order.Gait.WALK);
            boolean there = this.travel(goal, moving ? 0.5 : near + this.side * 0.3);
            if ((there || distance < near) && !moving && this.sameHeight(target)) {
                run.settled = true;
                run.wait = 0;
            }
            if (distance < near * 0.7) this.moveTo = null;
        }
        // Somebody who stands is looked at now and then, not stared at
        if (run.settled && run.age % 160 < 90 + this.jumpy * 40) this.lookAt = target.getEyePosition();
        return false;
    }

    /** A place behind or beside somebody walking; everybody who follows them has their own. */
    private Vec3 behind(LivingEntity target, double near) {
        List<Actor> others = new ArrayList<>();
        for (Actor actor : Cast.actors()) {
            Running run = actor.brain.current;
            if (run != null && run.order.kind == Order.Kind.FOLLOW && run.order.target != null
                && target.getUUID().equals(run.order.target.entity())) others.add(actor);
        }
        int count = Math.max(1, others.size()), place = Math.max(0, others.indexOf(this.actor));
        double spread = Math.min(150, 46.0 * (count - 1));
        Vec3 motion = target.getKnownMovement();
        float heading = motion.horizontalDistance() > 0.03 ? yawOf(motion) : target.getYRot();
        double angle = heading + 180 + (count == 1 ? this.side * 35 : -spread / 2 + spread * place / (count - 1) + this.side * 8);
        double radius = near + (count > 3 ? place % 2 * 1.3 : 0);
        double radians = Math.toRadians(angle);
        Vec3 spot = target.position().add(-Math.sin(radians) * radius, 0, Math.cos(radians) * radius);
        return this.grid().straight(target.position(), spot) ? spot : target.position();
    }

    private boolean chase(Running run) {
        Order order = run.order;
        LivingEntity target = this.target(order.target, run);
        if (target == null) return false;
        double distance = this.flat(target.position());
        double near = order.distance > 0 ? order.distance : order.hit ? 1.6 : 1.9;
        Vec3 motion = target.getKnownMovement();
        Vec3 goal = target.position().add(motion.x * 3, 0, motion.z * 3);
        if (distance > 4.5) {
            // Not all in one line: everybody runs on their own side until they are close
            Vec3 ahead = goal.subtract(this.actor.position()).multiply(1, 0, 1).normalize();
            Vec3 aside = goal.add(-ahead.z * this.side * 1.8, 0, ahead.x * this.side * 1.8);
            if (this.grid().straight(target.position(), aside)) goal = aside;
        }
        this.gait = this.gait(order, Order.Gait.SPRINT);
        if (distance > near || !this.sameHeight(target)) {
            this.travel(goal, 0.3);
            if (distance > 5 && this.gait == Order.Gait.SPRINT) this.hop(distance > 9 ? 0.8f : this.jumpy * 0.5f);
        }
        if (distance < 7) this.lookAt = chest(target);
        if (order.hit) this.strike(run, target);
        return false;
    }

    private boolean attack(Running run) {
        Order order = run.order;
        LivingEntity target = this.target(order.target, run);
        // Everybody is dead, or nobody is there yet: then it waits a little
        if (target == null) return run.started ? ++run.wait > 10 : ++run.wait > 60;
        run.started = true;
        run.victim = target;
        double distance = this.flat(target.position());
        boolean fighter = target instanceof Player || target instanceof Enemy;
        this.gait = this.gait(order, Order.Gait.SPRINT);
        if (distance > 2.3 || !this.sameHeight(target)) {
            Vec3 motion = target.getKnownMovement();
            this.travel(target.position().add(motion.x * 3, 0, motion.z * 3), 0.3);
            if (distance > 8) this.hop(0.4f + this.jumpy * 0.4f);
        } else if (distance < 1.4 && fighter) {
            this.backOff = true;
        }
        if (distance < 8) this.lookAt = chest(target);
        if (distance < 3.6 && fighter) {
            // Circles its opponent, changing sides
            if (run.strafeFor-- <= 0) {
                run.strafeFor = 12 + this.random.nextInt(30);
                run.done = this.random.nextInt(5) - 2;
            }
            this.strafe = Integer.signum(run.done);
            // A jump before a hit: it lands falling, as a critical
            if (this.jumpy > 0.25f && this.actor.onGround() && this.actor.getAttackStrengthScale(0) > 0.55f && distance < 3
                && this.random.nextInt(5) == 0) this.jump = true;
        }
        this.strike(run, target);
        return false;
    }

    /** Hits when the weapon is ready, the target is in reach and the actor is really looking at it. */
    private void strike(Running run, LivingEntity target) {
        if (run.wait > 0) {
            run.wait--;
            return;
        }
        if (this.actor.getAttackStrengthScale(0.5f) < 0.95f) return;
        double reach = target.getBoundingBox().distanceToSqr(this.actor.getEyePosition());
        if (reach > REACH * REACH || !this.actor.hasLineOfSight(target)) return;
        Vec3 to = chest(target).subtract(this.actor.getEyePosition());
        if (Math.abs(Mth.wrapDegrees(yawOf(to) - this.actor.getYRot())) > 28 + 20 / Math.max(0.6, to.horizontalDistance())) return;
        float health = target.getHealth();
        boolean spare = run.order.safe && target instanceof ServerPlayer && !(target instanceof Actor);
        if (spare) target.setHealth(target.getMaxHealth());
        this.actor.attack(target);
        this.actor.swing(InteractionHand.MAIN_HAND, true);
        if (spare && target.isAlive()) target.setHealth(Math.max(1, health));
        run.wait = this.random.nextInt(5);
    }

    private boolean flee(Running run) {
        Order order = run.order;
        LivingEntity threat = this.target(order.target, run);
        if (threat == null) return false;
        double far = order.distance > 0 ? order.distance : 18;
        double distance = this.flat(threat.position());
        if (distance > far + 3 || run.settled && distance > far * 0.8) {
            // Safe: turns around to see whether they still come
            run.settled = true;
            run.spot = null;
            this.lookAt = threat.getEyePosition();
            return false;
        }
        run.settled = false;
        this.gait = this.gait(order, Order.Gait.SPRINT);
        if (run.spot == null || this.flat(run.spot) < 1.5 || run.wait-- <= 0) {
            run.spot = this.awayFrom(threat);
            run.wait = 25 + this.random.nextInt(20);
        }
        if (run.spot == null) return false;
        this.travel(run.spot, 0.8);
        if (distance < 10) this.hop(this.jumpy * 0.6f);
        return false;
    }

    private @Nullable Vec3 awayFrom(Entity threat) {
        Vec3 best = null;
        double bestScore = -Double.MAX_VALUE;
        Vec3 here = this.actor.position();
        double away = Math.atan2(here.z - threat.getZ(), here.x - threat.getX());
        for (int i = 0; i < 14; i++) {
            double angle = away + (this.random.nextDouble() - 0.5) * (i < 8 ? 1.6 : 6.2);
            double length = 8 + this.random.nextDouble() * 6;
            Vec3 spot = this.grid().ground(here.x + Math.cos(angle) * length, here.y, here.z + Math.sin(angle) * length, 4, 4);
            if (spot == null) continue;
            double score = spot.distanceTo(threat.position()) + (this.grid().straight(here, spot) ? 4 : 0);
            if (score > bestScore) {
                best = spot;
                bestScore = score;
            }
        }
        return best;
    }

    private boolean go(Running run) {
        Order order = run.order;
        if (order.place == null) return true;
        double distance = this.flat(order.place);
        this.gait = this.gait(order, distance > 12 || run.started ? Order.Gait.SPRINT : Order.Gait.WALK);
        // Whoever started running runs until they are nearly there
        run.started = this.gait == Order.Gait.SPRINT && distance > 4;
        if (!run.settled) {
            boolean there = this.travel(order.place, 0.25) || distance < 0.9 && this.stuckFor > 12;
            // No way there: as near as it gets
            if (!there && this.moveTo == null && this.actor.onGround() && ++run.wait > 40) there = true;
            if (!there) return false;
            run.settled = true;
            run.wait = 0;
        }
        if (order.yaw != null && run.wait++ < 14) {
            this.lookAt = this.actor.getEyePosition().add(Vec3.directionFromRotation(4, order.yaw).scale(8));
            return false;
        }
        return true;
    }

    private boolean wander(Running run) {
        Order order = run.order;
        if (order.place == null) order.place = this.actor.position();
        this.gait = this.gait(order, Order.Gait.WALK);
        if (run.wait > 0) {
            run.wait--;
            return false;
        }
        double radius = order.distance > 0 ? order.distance : 8;
        if (run.spot == null) {
            for (int i = 0; i < 10 && run.spot == null; i++) {
                double angle = this.random.nextDouble() * Math.PI * 2, far = Math.sqrt(this.random.nextDouble()) * radius;
                Vec3 spot = this.grid().ground(order.place.x + Math.cos(angle) * far, order.place.y, order.place.z + Math.sin(angle) * far, 3, 3);
                if (spot != null && this.flat(spot) > 2) run.spot = spot;
            }
            run.strafeFor = 0;
            if (run.spot == null) run.wait = 20;
        } else if (this.travel(run.spot, 0.7) || ++run.strafeFor > 300) {
            run.spot = null;
            run.wait = 15 + this.random.nextInt(90);
        }
        return false;
    }

    private boolean shoot(Running run) {
        Order order = run.order;
        LivingEntity target = this.target(order.target, run);
        if (target == null) {
            if (this.actor.isUsingItem()) this.actor.stopUsingItem();
            return ++run.wait > 20;
        }
        if (!(this.actor.getMainHandItem().getItem() instanceof BowItem)) return true;
        // An actor never runs out of arrows
        if (this.actor.getProjectile(this.actor.getMainHandItem()).isEmpty()) {
            this.actor.getInventory().setItem(9, new ItemStack(Items.ARROW, 64));
        }
        double distance = this.flat(target.position());
        boolean sees = this.actor.hasLineOfSight(target);
        if (distance > 28 || !sees) this.travel(target.position(), 2);
        // Where it will be when the arrow arrives, and higher because the arrow drops
        double flight = distance / 2.7;
        Vec3 motion = target.getKnownMovement();
        this.lookAt = chest(target).add(motion.x * flight, 0.025 * flight * flight, motion.z * flight);
        if (!sees) return false;
        if (run.wait > 0) {
            run.wait--;
            return false;
        }
        if (!this.actor.isUsingItem()) {
            this.actor.gameMode.useItem(this.actor, this.actor.level(), this.actor.getMainHandItem(), InteractionHand.MAIN_HAND);
            run.strafeFor = 22 + this.random.nextInt(10);
        } else if (this.actor.getTicksUsingItem() >= run.strafeFor) {
            this.actor.releaseUsingItem();
            run.done++;
            run.wait = 6 + this.random.nextInt(14);
            return order.count > 0 && run.done >= order.count;
        }
        return false;
    }

    /** Goes near a block and looks at it; true once it can be reached. */
    private boolean approach(Running run, BlockPos pos) {
        Vec3 middle = Vec3.atCenterOf(pos);
        this.gait = this.gait(run.order, Order.Gait.WALK);
        Vec3 to = middle.subtract(this.actor.getEyePosition());
        double distance = to.length();
        if (distance < 5) this.lookAt = middle;
        if (distance > 3.8) {
            this.travel(middle, 1.2);
            return false;
        }
        return to.horizontalDistance() < 0.7 || Math.abs(Mth.wrapDegrees(yawOf(to) - this.actor.getYRot())) < 14;
    }

    private boolean breakBlock(Running run) {
        BlockPos pos = run.order.block;
        ServerLevel level = this.actor.level();
        if (pos == null || run.age > 1200) return true;
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.getDestroySpeed(level, pos) < 0) return true;
        if (!this.approach(run, pos)) return false;
        if (run.done++ % 5 == 0) {
            this.actor.swing(InteractionHand.MAIN_HAND, true);
            var sound = state.getSoundType();
            level.playSound(null, pos, sound.getHitSound(), SoundSource.BLOCKS, (sound.getVolume() + 1) / 8, sound.getPitch() * 0.5f);
        }
        run.progress += state.getDestroyProgress(this.actor, level, pos);
        if (run.progress < 1) {
            level.destroyBlockProgress(this.actor.getId(), pos, (int) (run.progress * 10));
            return false;
        }
        level.destroyBlockProgress(this.actor.getId(), pos, -1);
        level.levelEvent(null, LevelEvent.PARTICLES_DESTROY_BLOCK, pos, Block.getId(state));
        this.actor.gameMode.destroyBlock(pos);
        return true;
    }

    private boolean placeBlock(Running run) {
        BlockPos pos = run.order.block;
        ServerLevel level = this.actor.level();
        if (pos == null || run.order.state == null || run.age > 600) return true;
        if (!this.approach(run, pos)) return false;
        BlockState state = run.order.state;
        if (!level.getBlockState(pos).canBeReplaced()) return true;
        // Not into somebody standing there
        if (!level.isUnobstructed(state, pos, CollisionContext.empty())) return run.age > 100;
        level.setBlockAndUpdate(pos, state);
        var sound = state.getSoundType();
        level.playSound(null, pos, sound.getPlaceSound(), SoundSource.BLOCKS, (sound.getVolume() + 1) / 2, sound.getPitch() * 0.8f);
        this.actor.swing(InteractionHand.MAIN_HAND, true);
        return true;
    }

    private boolean useBlock(Running run) {
        BlockPos pos = run.order.block;
        if (pos == null || run.age > 600) return true;
        if (!this.approach(run, pos)) return false;
        Vec3 middle = Vec3.atCenterOf(pos);
        Direction face = Direction.getApproximateNearest(this.actor.getEyePosition().subtract(middle));
        this.actor.gameMode.useItemOn(this.actor, this.actor.level(), this.actor.getMainHandItem(), InteractionHand.MAIN_HAND,
            new BlockHitResult(middle.relative(face, 0.5), face, pos, false));
        this.actor.swing(InteractionHand.MAIN_HAND, true);
        return true;
    }

    private Order.Gait gait(Order order, Order.Gait natural) {
        return order.gait == Order.Gait.AUTO ? natural : order.gait;
    }

    // ---- The way there ----

    private @Nullable WalkGrid grid;
    private int gridAge;

    /** The walkable world as it was at most half a second ago. */
    private WalkGrid grid() {
        if (this.grid == null || this.actor.tickCount - this.gridAge > 10 || this.actor.tickCount < this.gridAge) {
            this.grid = new WalkGrid(this.actor.level());
            this.gridAge = this.actor.tickCount;
        }
        return this.grid;
    }

    private void forgetPath() {
        this.path = List.of();
        this.pathAt = 0;
        this.pathGoal = null;
        this.direct = false;
        this.stuckAt = null;
        this.stuckFor = 0;
        this.sideStep = 0;
    }

    private double flat(Vec3 place) {
        double x = place.x - this.actor.getX(), z = place.z - this.actor.getZ();
        return Math.sqrt(x * x + z * z);
    }

    /** One tick of going to a place; true once it is nearer than {@code stop}. */
    private boolean travel(Vec3 goal, double stop) {
        double distance = this.flat(goal);
        if (distance <= stop && Math.abs(goal.y - this.actor.getY()) < 1.6) return true;

        Vec3 here = this.actor.position();
        boolean ground = this.actor.onGround() || this.actor.isInWater();
        this.pathAge++;
        boolean moved = this.pathGoal != null && this.pathGoal.distanceToSqr(goal) > Math.max(1, distance * distance * 0.02);
        if (ground && (this.pathGoal == null || moved && this.pathAge > 4 || this.pathAge > 60 || this.stuckFor == 14)) {
            Vec3 floor = this.grid().ground(goal.x, goal.y, goal.z, 6, 2);
            Vec3 to = floor == null ? goal : floor;
            this.pathGoal = goal;
            this.pathAge = this.random.nextInt(3);
            this.direct = this.stuckFor < 14 && this.grid().straight(here, to);
            this.path = this.direct ? List.of() : this.grid().path(here, to);
            this.pathAt = 0;
            this.smoothIn = 0;
        }

        Vec3 next;
        WalkGrid.Step step = null;
        if (this.direct) {
            next = goal;
        } else {
            while (this.pathAt < this.path.size() && this.reached(this.path.get(this.pathAt))) this.pathAt++;
            if (this.pathAt >= this.path.size()) {
                // The end of a way that stops short, or no way at all: nowhere to go until there is another one
                this.stuckFor = 0;
                this.stuckAt = null;
                return false;
            }
            if (ground && this.smoothIn-- <= 0) {
                // Cuts the corner when the floor allows it
                this.smoothIn = 2;
                for (int far = Math.min(this.path.size() - 1, this.pathAt + 8); far > this.pathAt; far--) {
                    boolean leap = false;
                    for (int i = this.pathAt; i <= far; i++) leap |= this.path.get(i).leap();
                    if (!leap && this.grid().straight(here, this.path.get(far).vec())) {
                        this.pathAt = far;
                        break;
                    }
                }
            }
            step = this.path.get(this.pathAt);
            boolean last = this.pathAt == this.path.size() - 1;
            next = last && step.vec().distanceToSqr(goal) < 1 ? new Vec3(goal.x, step.y(), goal.z) : step.vec();
        }
        this.moveTo = next;
        this.stuck(here);
        this.obstacles(here, next, step);
        return false;
    }

    private boolean reached(WalkGrid.Step step) {
        return this.flat(step.vec()) < (step.leap() ? 0.8 : 0.45) && Math.abs(this.actor.getY() - step.y()) < 0.9;
    }

    /** Jumps where the way goes up or over a hole, and opens doors. */
    private void obstacles(Vec3 here, Vec3 next, @Nullable WalkGrid.Step step) {
        if (this.actor.isInWater()) {
            this.jump = true;
            return;
        }
        Vec3 ahead = next.subtract(here).multiply(1, 0, 1);
        double distance = ahead.length();
        if (distance < 1e-3) return;
        ahead = ahead.scale(1 / distance);
        BlockPos door = BlockPos.containing(here.x + ahead.x * 0.8, here.y + 0.1, here.z + ahead.z * 0.8);
        if (WalkGrid.openable(this.actor.level().getBlockState(door))) WalkGrid.openDoor(this.actor, door);
        if (!this.actor.onGround()) {
            // In the air over a hole the run goes on
            if (step != null && step.leap()) this.gait = Order.Gait.SPRINT;
            return;
        }
        if (step != null && step.leap()) {
            this.gait = Order.Gait.SPRINT;
            Vec3 edge = here.add(ahead.scale(0.55));
            double floor = this.grid().floor((int) Math.floor(edge.x), (int) Math.floor(here.y + 0.01), (int) Math.floor(edge.z));
            if (Double.isNaN(floor)) this.jump = true;
        } else if (step != null && next.y - here.y > 0.6 && !step.stairs() && distance < 1.25) {
            this.jump = true;
        } else if (this.actor.horizontalCollision && this.stuckFor > 3) {
            this.jump = true;
        }
    }

    /** Somebody who wants to move and doesn't tries a jump, then a step to the side, then another way. */
    private void stuck(Vec3 here) {
        if (this.stuckAt == null || this.stuckAt.distanceToSqr(here) > 0.35) {
            this.stuckAt = here;
            this.stuckFor = 0;
            return;
        }
        this.stuckFor++;
        if (this.stuckFor == 10) this.jump = true;
        if (this.stuckFor == 20) this.sideStep = this.random.nextBoolean() ? 8 : -8;
        if (this.stuckFor > 40) this.pathGoal = null;
        if (this.stuckFor > 41) this.stuckFor = 0;
    }

    /** Jumps while running, the way people do when they hurry: more often the more they do. */
    private void hop(float eager) {
        if (this.hopIn > 0) {
            this.hopIn--;
            return;
        }
        if (!this.actor.onGround() || !this.actor.isSprinting() || this.moveTo == null || this.flat(this.moveTo) < 3) return;
        if (this.random.nextFloat() < eager) this.jump = true;
        else this.hopIn = 8 + this.random.nextInt(20);
    }

    // ---- The mouse and the keys ----

    private static float yawOf(Vec3 direction) {
        return (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
    }

    private static float pitchOf(Vec3 direction) {
        return (float) -Math.toDegrees(Math.atan2(direction.y, Math.max(0.01, direction.horizontalDistance())));
    }

    private void turn() {
        Vec3 eye = this.actor.getEyePosition();
        float wantYaw, wantPitch;
        boolean hurry = this.gait == Order.Gait.SPRINT && this.moveTo != null;
        if (this.looks()) {
            Vec3 to = this.lookAt.subtract(eye);
            wantYaw = yawOf(to);
            wantPitch = pitchOf(to);
            this.glanceYaw = wantYaw;
            hurry = true;
        } else if (this.moveTo != null && this.flat(this.moveTo) > 0.15) {
            Vec3 to = this.moveTo.subtract(this.actor.position());
            wantYaw = yawOf(to);
            if (this.nextGlance-- <= 0) {
                this.nextGlance = 50 + this.random.nextInt(120);
                this.glancePitch = -4 + this.random.nextFloat() * 14;
            }
            // Up and down a slope the eyes go with the way
            wantPitch = (float) Math.clamp(2 + this.glancePitch * 0.6 - to.y * 12 / Math.max(1, to.horizontalDistance()), -22, 32);
            this.glanceYaw = wantYaw;
        } else {
            this.glance();
            if (this.glanceAt != null && this.glanceAt.isAlive() && !this.glanceAt.isRemoved()) {
                Vec3 to = this.glanceAt.getEyePosition().subtract(eye);
                wantYaw = yawOf(to);
                wantPitch = pitchOf(to);
                this.glanceYaw = wantYaw;
            } else {
                wantYaw = this.glanceYaw;
                wantPitch = this.glancePitch;
            }
        }
        if (this.extraYaw != 0 || this.extraPitch != 0) hurry = true;

        // The hand is never quite still while it moves the mouse
        boolean busy = this.moveTo != null || Math.abs(this.yawSpeed) > 1;
        this.yawDrift += (float) (this.random.nextGaussian() * (busy ? 0.35 : 0.06)) - this.yawDrift * 0.15f;
        this.pitchDrift += (float) (this.random.nextGaussian() * (busy ? 0.2 : 0.04)) - this.pitchDrift * 0.15f;

        float most = (hurry ? 34 : 20) * this.handSpeed;
        float eager = (hurry ? 0.5f : 0.3f) * this.handSpeed;
        float yawLeft = Mth.wrapDegrees(wantYaw + this.extraYaw + this.yawDrift - this.actor.getYRot());
        float pitchLeft = Math.clamp(wantPitch + this.extraPitch + this.pitchDrift, -88, 88) - this.actor.getXRot();
        this.yawSpeed += (Math.clamp(yawLeft * eager, -most, most) - this.yawSpeed) * 0.6f;
        this.pitchSpeed += (Math.clamp(pitchLeft * eager, -most * 0.7f, most * 0.7f) - this.pitchSpeed) * 0.6f;
        this.actor.setYRot(this.actor.getYRot() + this.yawSpeed);
        this.actor.setXRot(Math.clamp(this.actor.getXRot() + this.pitchSpeed, -90, 90));
    }

    /** Whether it looks at what it should; not while that would turn it away from where it goes. */
    private boolean looks() {
        if (this.lookAt == null) return false;
        if (this.moveTo == null) return true;
        float way = yawOf(this.moveTo.subtract(this.actor.position()));
        float look = yawOf(this.lookAt.subtract(this.actor.getEyePosition()));
        return Math.abs(Mth.wrapDegrees(way - look)) < 55;
    }

    /** Standing around: looks at people nearby, or just somewhere, and back ahead. */
    private void glance() {
        if (this.nextGlance-- > 0) return;
        this.nextGlance = 25 + this.random.nextInt(95);
        this.glanceAt = null;
        if (this.random.nextInt(5) < 2) {
            List<Entity> people = new ArrayList<>();
            for (Entity entity : this.actor.level().getEntities(this.actor, this.actor.getBoundingBox().inflate(9, 4, 9))) {
                if (entity instanceof LivingEntity living && living.isAlive() && !entity.isSpectator()) people.add(entity);
            }
            if (!people.isEmpty()) {
                this.glanceAt = people.get(this.random.nextInt(people.size()));
                return;
            }
        }
        this.glanceYaw = this.actor.getYRot() + (float) this.random.nextGaussian() * 32;
        this.glancePitch = (float) (4 + this.random.nextGaussian() * 8);
    }

    private void move() {
        float forward = 0, left = 0;
        boolean sprint = false;
        Vec3 apart = this.apart();
        if (this.moveTo != null) {
            Vec3 to = this.moveTo.subtract(this.actor.position()).multiply(1, 0, 1);
            double distance = to.length();
            if (distance > 0.02) to = to.scale(1 / distance);
            float turned = Mth.wrapDegrees(yawOf(to.add(apart)) - this.actor.getYRot());
            float off = Math.abs(turned);
            if (off < 67.5f) forward = 1;
            if (off > 22.5f && off < 110) left = turned < 0 ? 1 : -1;
            sprint = forward > 0 && this.gait == Order.Gait.SPRINT && off < 50;
            // Nobody runs the last step to a place
            if (distance < 1.2 && this.direct && this.current != null && this.current.order.kind == Order.Kind.GO) sprint = false;
        } else if (apart.horizontalDistance() > 0.15) {
            float turned = Mth.wrapDegrees(yawOf(apart) - this.actor.getYRot());
            float off = Math.abs(turned);
            if (off < 67.5f) forward = 0.5f;
            else if (off > 112.5f) forward = -0.5f;
            if (off > 22.5f && off < 157.5f) left = turned < 0 ? 0.5f : -0.5f;
        }
        if (this.backOff) forward = -1;
        if (this.strafe != 0) left = this.strafe;
        if (this.sideStep != 0) {
            left = Integer.signum(this.sideStep);
            this.sideStep -= Integer.signum(this.sideStep);
        }
        boolean crouch = this.sneak || this.gait == Order.Gait.SNEAK && this.moveTo != null;
        if (crouch) {
            forward *= 0.3f;
            left *= 0.3f;
            sprint = false;
        }
        if (this.actor.isUsingItem()) {
            forward *= 0.2f;
            left *= 0.2f;
            sprint = false;
        }
        if (this.actor.horizontalCollision && this.stuckFor > 2) sprint = false;
        this.actor.setShiftKeyDown(crouch);
        this.actor.setSprinting(sprint);
        this.actor.setJumping(this.jump);
        this.actor.zza = forward;
        this.actor.xxa = left;
    }

    /** Actors who stand in each other's way step aside. */
    private Vec3 apart() {
        double x = 0, z = 0;
        for (Actor other : Cast.actors()) {
            if (other == this.actor || other.level() != this.actor.level() || !other.isAlive()) continue;
            double dx = this.actor.getX() - other.getX(), dz = this.actor.getZ() - other.getZ();
            double distance = Math.sqrt(dx * dx + dz * dz);
            if (distance > 1.1 || Math.abs(this.actor.getY() - other.getY()) > 1.5) continue;
            double strength = (1.1 - distance) * 0.8 / Math.max(0.1, distance);
            x += dx * strength;
            z += dz * strength;
        }
        return new Vec3(x, 0, z);
    }
}
