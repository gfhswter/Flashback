package com.moulberry.flashback.review;

import com.moulberry.flashback.keyframe.impl.OverdubKeyframe;
import com.moulberry.flashback.overdub.OverdubClips;
import com.moulberry.flashback.review.ReviewMode.Tool;
import com.moulberry.flashback.review.ReviewNote.Shape;
import com.moulberry.flashback.review.ReviewNote.ShapeType;
import com.moulberry.flashback.review.ReviewNote.Status;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.state.KeyframeTrack;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** The drawing that goes on while the left mouse button is down. The crosshair is the tip of the pen. */
final class ReviewStroke {
    private static final double REACH = 160;
    /** Boxes with more blocks than this are not looked through. */
    private static final int MOST_BLOCKS = 40_000;

    /** Where the crosshair points. {@code entity} is null unless it is in front of {@code block}. */
    record Aim(Vec3 eye, Vec3 look, @Nullable BlockHitResult block, @Nullable Entity entity, Vec3 point) {}

    /** What a drawing covers. */
    record Found(Set<String> names, List<String> blocks) {}

    private static boolean drawing;
    /** The button is up. Handled in the next frame, so that a quick click draws something too. */
    private static boolean released;
    private static boolean fresh;
    private static Aim start;
    private static Aim last;
    private static final Set<BlockPos> painted = new LinkedHashSet<>();
    private static final Map<UUID, Entity> touched = new LinkedHashMap<>();
    /** How much higher (or lower) than drawn the box is. */
    private static int lift;
    private static double depth = 8;
    @Nullable private static UUID erasing;
    private static boolean erased;

    private ReviewStroke() {}

    static boolean isDrawing() {
        return drawing;
    }

    static void begin() {
        cancel();
        drawing = fresh = true;
    }

    static void release() {
        released = true;
    }

    static void cancel() {
        if (erased) ReviewMode.notes.save();
        drawing = released = fresh = erased = false;
        erasing = null;
        start = last = null;
        lift = 0;
        painted.clear();
        touched.clear();
    }

    /** @return true when the wheel belongs to the drawing: it makes a box higher */
    static boolean scroll(int amount) {
        if (!drawing) return false;
        if (ReviewMode.tool == Tool.BOX) lift += amount;
        return true;
    }

    // ---- Aiming ----

    static Aim aim(float partialTick) {
        Camera camera = Minecraft.getInstance().gameRenderer.mainCamera();
        return aim(camera.position(), new Vec3(camera.forwardVector()), partialTick);
    }

    private static Aim aim(Vec3 eye, Vec3 look, float partialTick) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        Vec3 far = eye.add(look.scale(REACH));
        BlockHitResult block = level.clip(new ClipContext(eye, far, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, minecraft.player));
        if (block.getType() == HitResult.Type.MISS) block = null;
        double nearest = block == null ? REACH : block.getLocation().distanceTo(eye);
        Entity entity = null;
        EditorState editor = EditorStateManager.getCurrent();
        for (Entity other : level.entitiesForRendering()) {
            if (other == minecraft.player || other == minecraft.getCameraEntity() || !visible(editor, other)) continue;
            AABB box = box(other, partialTick).inflate(0.05);
            if (box.contains(eye)) continue;
            Optional<Vec3> hit = box.clip(eye, far);
            if (hit.isPresent() && hit.get().distanceTo(eye) < nearest) {
                nearest = hit.get().distanceTo(eye);
                entity = other;
            }
        }
        boolean something = block != null || entity != null;
        if (something) depth = Math.clamp(nearest, 1, 64);
        // Into the sky: as far away as what was pointed at before
        return new Aim(eye, look, block, entity, eye.add(look.scale(something ? nearest : depth)));
    }

    private static boolean visible(@Nullable EditorState editor, Entity entity) {
        if (entity.isInvisible() || entity.getBbWidth() < 0.01f || entity instanceof Player player && player.isSpectator()) return false;
        return editor == null || !editor.isEntityHidden(entity);
    }

    static AABB box(Entity entity, float partialTick) {
        return entity.getBoundingBox().move(entity.getPosition(partialTick).subtract(entity.position()));
    }

    // ---- Every frame ----

    /** Goes on with the drawing. Returns what it looks like so far. */
    static List<Shape> frame(Aim aim, float partialTick) {
        if (!drawing) return List.of();
        if (start == null) start = aim;
        if (ReviewMode.tool == Tool.BRUSH) {
            // A quick move of the mouse must not leave gaps
            double angle = last == null ? 0 : Math.acos(Math.clamp(last.look.dot(aim.look), -1, 1));
            int steps = Math.clamp((int) (angle / 0.008), 1, 64);
            for (int i = 1; i < steps; i++) {
                paint(aim(aim.eye, last.look.lerp(aim.look, i / (double) steps).normalize(), partialTick));
            }
            paint(aim);
        } else if (ReviewMode.tool == Tool.ERASER) {
            erase(aim, partialTick);
        }
        last = aim;
        fresh = false;
        List<Shape> shapes = shapes(aim, partialTick);
        if (!released) return shapes;
        cancel();
        for (Shape shape : shapes) ReviewMode.drawn(shape, find(shape));
        return List.of();
    }

    private static void paint(Aim aim) {
        if (aim.entity != null) {
            touched.putIfAbsent(aim.entity.getUUID(), aim.entity);
        } else if (aim.block != null) {
            BlockPos centre = aim.block.getBlockPos();
            painted.add(centre);
            if (!ReviewMode.wideBrush) return;
            Direction.Axis axis = aim.block.getDirection().getAxis();
            for (BlockPos pos : BlockPos.betweenClosed(centre.offset(-1, -1, -1), centre.offset(1, 1, 1))) {
                if (pos.get(axis) == centre.get(axis) && !Minecraft.getInstance().level.getBlockState(pos).isAir()) painted.add(pos.immutable());
            }
        }
    }

    private static List<Shape> shapes(Aim aim, float partialTick) {
        List<Shape> shapes = new ArrayList<>();
        switch (ReviewMode.tool) {
            case BRUSH -> {
                if (!painted.isEmpty()) shapes.add(blocks(painted));
                for (Entity entity : touched.values()) shapes.add(entity(entity, partialTick));
            }
            case BOX -> {
                Shape shape = shape(ShapeType.BOX);
                AABB box = cell(start).minmax(cell(aim));
                shape.box = ReviewNote.array(lift >= 0 ? box.expandTowards(0, lift, 0) : box.setMinY(box.minY + lift));
                shapes.add(shape);
            }
            case POINT -> {
                if (start.entity != null) shapes.add(entity(start.entity, partialTick));
                else if (start.block != null) shapes.add(blocks(Set.of(start.block.getBlockPos())));
            }
            case ARROW -> {
                // A click without moving: an arrow that comes from above
                Vec3 from = start.point, to = aim.point;
                if (from.distanceTo(to) < 0.3) from = to.add(0, 2, 0);
                Shape shape = shape(ShapeType.ARROW);
                shape.from = ReviewNote.array(from);
                shape.to = ReviewNote.array(to);
                shapes.add(shape);
            }
            case ERASER -> {}
        }
        return shapes;
    }

    /** The blocks at a corner of a box. */
    private static AABB cell(Aim aim) {
        if (aim.entity != null) {
            AABB box = aim.entity.getBoundingBox();
            return new AABB(Math.floor(box.minX), Math.floor(box.minY + 0.01), Math.floor(box.minZ),
                Math.ceil(box.maxX), Math.ceil(box.maxY - 0.01), Math.ceil(box.maxZ));
        }
        return new AABB(aim.block != null ? aim.block.getBlockPos() : BlockPos.containing(aim.point));
    }

    private static Shape shape(ShapeType type) {
        Shape shape = new Shape();
        shape.type = type;
        shape.kind = ReviewMode.colour;
        return shape;
    }

    private static Shape blocks(Set<BlockPos> positions) {
        Shape shape = shape(ShapeType.BLOCKS);
        shape.blocks = new ArrayList<>();
        for (BlockPos pos : positions) shape.blocks.add(new int[]{pos.getX(), pos.getY(), pos.getZ()});
        return shape;
    }

    private static Shape entity(Entity entity, float partialTick) {
        Shape shape = shape(ShapeType.ENTITY);
        shape.entity = entity.getUUID();
        shape.name = name(entity);
        shape.box = ReviewNote.array(box(entity, partialTick));
        return shape;
    }

    // ---- What is there ----

    /** What the user calls it: the track of its clip on the timeline, else the name the game has for it. */
    static String name(Entity entity) {
        EditorState editor = EditorStateManager.getCurrent();
        if (editor != null) {
            int tick = ReviewMode.currentTick();
            long stamp = editor.acquireRead();
            try {
                for (KeyframeTrack track : editor.getCurrentScene(stamp).keyframeTracks) {
                    OverdubKeyframe clip = OverdubClips.clipAt(track, tick);
                    if (clip == null || !entity.getUUID().equals(OverdubClips.actorOf(editor, clip))) continue;
                    if (track.customName != null && !track.customName.isBlank()) return track.customName;
                    if (clip.name != null && !clip.name.isBlank()) return clip.name;
                }
            } finally {
                editor.release(stamp);
            }
        }
        return entity.getName().getString();
    }

    private static Found find(Shape shape) {
        ClientLevel level = Minecraft.getInstance().level;
        Set<String> names = new LinkedHashSet<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        switch (shape.type) {
            case ENTITY -> names.add(shape.name);
            case BLOCKS -> {
                for (int[] block : shape.blocks) count(level, new BlockPos(block[0], block[1], block[2]), counts);
            }
            case BOX -> {
                AABB box = shape.bounds();
                if (box.getXsize() * box.getYsize() * box.getZsize() <= MOST_BLOCKS) {
                    for (BlockPos pos : BlockPos.betweenClosed((int) box.minX, (int) box.minY, (int) box.minZ,
                            (int) box.maxX - 1, (int) box.maxY - 1, (int) box.maxZ - 1)) {
                        count(level, pos, counts);
                    }
                }
                addNames(level, box, names);
            }
            case ARROW -> addNames(level, AABB.ofSize(ReviewNote.vec(shape.to), 0.6, 0.6, 0.6), names);
        }
        List<String> blocks = new ArrayList<>();
        counts.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(12)
            .forEach(entry -> blocks.add(entry.getKey() + " x" + entry.getValue()));
        return new Found(names, blocks);
    }

    private static void addNames(ClientLevel level, AABB box, Set<String> names) {
        EditorState editor = EditorStateManager.getCurrent();
        for (Entity entity : level.entitiesForRendering()) {
            if (entity != Minecraft.getInstance().player && names.size() < 12 && visible(editor, entity) && entity.getBoundingBox().intersects(box)) {
                names.add(name(entity));
            }
        }
    }

    private static void count(ClientLevel level, BlockPos pos, Map<String, Integer> counts) {
        BlockState state = level.getBlockState(pos);
        if (!state.isAir()) counts.merge(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), 1, Integer::sum);
    }

    // ---- Eraser ----

    /** The drawing under the crosshair, of those that are on screen now. */
    static @Nullable Shape under(Aim aim, float partialTick) {
        Shape best = null;
        double nearest = Double.MAX_VALUE;
        int tick = ReviewMode.currentTick();
        for (ReviewNote note : ReviewMode.notes.shown()) {
            if (!ReviewMode.isHere(note, tick)) continue;
            for (Shape shape : note.shapes) {
                double distance = distance(shape, aim, partialTick);
                if (distance < nearest) {
                    nearest = distance;
                    best = shape;
                }
            }
        }
        return best;
    }

    private static double distance(Shape shape, Aim aim, float partialTick) {
        if (shape.type == ShapeType.BLOCKS) {
            if (aim.block == null) return Double.MAX_VALUE;
            BlockPos pos = aim.block.getBlockPos();
            for (int[] block : shape.blocks) {
                if (block[0] == pos.getX() && block[1] == pos.getY() && block[2] == pos.getZ()) return aim.block.getLocation().distanceTo(aim.eye);
            }
            return Double.MAX_VALUE;
        }
        if (shape.type == ShapeType.ARROW) {
            Vec3 from = ReviewNote.vec(shape.from), to = ReviewNote.vec(shape.to);
            for (int i = 0; i <= 16; i++) {
                Vec3 at = from.lerp(to, i / 16.0);
                double along = at.subtract(aim.eye).dot(aim.look);
                if (along > 0 && at.distanceTo(aim.eye.add(aim.look.scale(along))) < Math.max(0.15, along * 0.02)) return along;
            }
            return Double.MAX_VALUE;
        }
        AABB box = ReviewRender.bounds(shape, partialTick).inflate(0.05);
        // From inside of a big box: last, after everything that is in it
        if (box.contains(aim.eye)) return REACH;
        return box.clip(aim.eye, aim.eye.add(aim.look.scale(REACH))).map(hit -> hit.distanceTo(aim.eye)).orElse(Double.MAX_VALUE);
    }

    private static void erase(Aim aim, float partialTick) {
        Shape shape = under(aim, partialTick);
        // While the button is held only painted blocks go, one by one. Another drawing goes with a click of its own.
        if (shape == null || shape.type != ShapeType.BLOCKS && !fresh) return;
        for (ReviewNote note : ReviewMode.notes.shown()) {
            if (!note.shapes.contains(shape)) continue;
            if (!note.id.equals(erasing)) {
                erasing = note.id;
                ReviewMode.remember(note);
            }
            if (shape.type == ShapeType.BLOCKS) {
                BlockPos centre = aim.block.getBlockPos();
                int around = ReviewMode.wideBrush ? 1 : 0;
                shape.blocks.removeIf(block -> Math.abs(block[0] - centre.getX()) <= around
                    && Math.abs(block[1] - centre.getY()) <= around && Math.abs(block[2] - centre.getZ()) <= around);
            }
            if (shape.type != ShapeType.BLOCKS || shape.blocks.isEmpty()) note.shapes.remove(shape);
            if (note.shapes.isEmpty() && note.text.isBlank() && note.replies.isEmpty()) note.status = Status.REMOVED;
            else ReviewPictures.take(note);
            erased = true;
            return;
        }
    }
}
