package com.moulberry.flashback.review;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Something to change in a video: a moment, what was drawn in the world at it, and what was written about it. */
public final class ReviewNote {
    public static final int MAX_TEXT_LENGTH = 1000;

    /** What the colour of a drawing says. */
    public enum Kind {
        REMOVE(0xFFFF5A4D), CHANGE(0xFFFFD23F), ADD(0xFF5FD96A);

        public final int colour;

        Kind(int colour) {
            this.colour = colour;
        }

        public String key() {
            return "flashback.review.kind." + this.name().toLowerCase(java.util.Locale.ROOT);
        }

        Kind next() {
            return values()[(this.ordinal() + 1) % values().length];
        }
    }

    public enum Status {
        /** Nobody did anything about it yet. */
        TODO,
        /** Done in this version, waiting for a look at it. */
        DONE,
        /** Looked at and still not right. */
        AGAIN,
        /** Looked at and good. */
        OK,
        /** Wiped off. It stays in the file, so it can be brought back. */
        REMOVED;

        public boolean open() {
            return this == TODO || this == AGAIN;
        }
    }

    public enum ShapeType { BLOCKS, BOX, ARROW, ENTITY }

    /** One drawing. Which fields are used depends on the type. */
    public static final class Shape {
        public ShapeType type;
        public Kind kind;
        /** BLOCKS: x, y, z of each. */
        public List<int[]> blocks;
        /** BOX, and where an ENTITY was: min x, y, z, max x, y, z. */
        public double[] box;
        /** ARROW. */
        public double[] from;
        public double[] to;
        /** ENTITY. */
        public UUID entity;
        public String name;

        public AABB bounds() {
            switch (this.type) {
                case BLOCKS -> {
                    AABB all = null;
                    for (int[] block : this.blocks) {
                        AABB one = new AABB(block[0], block[1], block[2], block[0] + 1, block[1] + 1, block[2] + 1);
                        all = all == null ? one : all.minmax(one);
                    }
                    return all == null ? new AABB(0, 0, 0, 0, 0, 0) : all;
                }
                case ARROW -> {
                    return new AABB(vec(this.from), vec(this.to));
                }
                default -> {
                    return new AABB(this.box[0], this.box[1], this.box[2], this.box[3], this.box[4], this.box[5]);
                }
            }
        }

        boolean valid() {
            return this.type != null && this.kind != null && switch (this.type) {
                case BLOCKS -> this.blocks != null && !this.blocks.isEmpty();
                case BOX -> this.box != null && this.box.length == 6;
                case ENTITY -> this.entity != null && this.box != null && this.box.length == 6;
                case ARROW -> this.from != null && this.from.length == 3 && this.to != null && this.to.length == 3;
            };
        }
    }

    /** What was written when somebody looked at what was done and it was not right yet. */
    public static final class Reply {
        public String text;
        /** The version it was said about. */
        public int version;

        public Reply() {}

        Reply(String text, int version) {
            this.text = text;
            this.version = version;
        }
    }

    public UUID id = UUID.randomUUID();
    public int number;
    public int tick;
    /** From 1. The shots can change later, the tick is what counts. */
    public int shot;
    public Kind kind = Kind.CHANGE;
    public Status status = Status.TODO;
    public String text = "";
    public List<Shape> shapes = new ArrayList<>();
    public String dimension;
    /** Where it was looked at from: the player's position, yaw and pitch. */
    public double[] camera;
    /** Characters and things it is about, by name. */
    public List<String> about = new ArrayList<>();
    /** Blocks that were painted or are in the box: "minecraft:stone x12". */
    public List<String> blocks = new ArrayList<>();
    /** What it looked like, with the drawing: a path inside flashback/review. */
    public String picture;
    /** The version this was first written for, and what Claude says about what was done. */
    public int version;
    public String answer;
    public List<Reply> replies = new ArrayList<>();
    public long created = System.currentTimeMillis();

    static Vec3 vec(double[] array) {
        return new Vec3(array[0], array[1], array[2]);
    }

    static double[] array(Vec3 vec) {
        return new double[]{round(vec.x), round(vec.y), round(vec.z)};
    }

    static double[] array(AABB box) {
        return new double[]{round(box.minX), round(box.minY), round(box.minZ), round(box.maxX), round(box.maxY), round(box.maxZ)};
    }

    static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    /** The middle of everything that is drawn, null for a note without a drawing. */
    public @Nullable Vec3 centre() {
        AABB all = null;
        for (Shape shape : this.shapes) all = all == null ? shape.bounds() : all.minmax(shape.bounds());
        return all == null ? null : all.getCenter();
    }

    /** What to call it in a list: the text, or what it is about. */
    public String title() {
        if (!this.text.isBlank()) return this.text;
        return String.join(", ", this.about);
    }

    /** The last thing that was asked for. */
    public String latest() {
        return this.replies.isEmpty() ? this.title() : this.replies.getLast().text;
    }

    /** After reading: whatever is missing gets a sensible value. False when it is of no use. */
    boolean repair() {
        if (this.id == null) this.id = UUID.randomUUID();
        if (this.kind == null) this.kind = Kind.CHANGE;
        if (this.status == null) this.status = Status.TODO;
        if (this.text == null) this.text = "";
        if (this.shapes == null) this.shapes = new ArrayList<>();
        if (this.about == null) this.about = new ArrayList<>();
        if (this.blocks == null) this.blocks = new ArrayList<>();
        if (this.replies == null) this.replies = new ArrayList<>();
        if (this.camera != null && this.camera.length != 5) this.camera = null;
        this.replies.removeIf(reply -> reply == null || reply.text == null);
        this.shapes.removeIf(shape -> shape == null || !shape.valid());
        return this.tick >= 0;
    }

    /** Everything as in the other one. */
    void become(ReviewNote other) {
        this.number = other.number;
        this.tick = other.tick;
        this.shot = other.shot;
        this.kind = other.kind;
        this.status = other.status;
        this.text = other.text;
        this.shapes = other.shapes;
        this.dimension = other.dimension;
        this.camera = other.camera;
        this.about = other.about;
        this.blocks = other.blocks;
        this.picture = other.picture;
        this.version = other.version;
        this.answer = other.answer;
        this.replies = other.replies;
        this.created = other.created;
    }

    void addAbout(Set<String> names) {
        Set<String> all = new LinkedHashSet<>(this.about);
        all.addAll(names);
        this.about = new ArrayList<>(all);
    }
}
