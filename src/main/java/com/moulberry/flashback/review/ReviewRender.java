package com.moulberry.flashback.review;

import com.moulberry.flashback.review.ReviewMode.Tool;
import com.moulberry.flashback.review.ReviewNote.Shape;
import com.moulberry.flashback.review.ReviewNote.ShapeType;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The drawings in the world: they stay where they were drawn, those on a character go with it. */
public final class ReviewRender {
    private ReviewRender() {}

    /** Every frame, while the world is drawn. */
    public static void render(float partialTick) {
        if (!ReviewMode.watching() || Minecraft.getInstance().gui.hud.isHidden()) return;
        ReviewStroke.Aim aim = ReviewStroke.aim(partialTick);
        List<Shape> drawing = ReviewStroke.frame(aim, partialTick);
        // The last frame of a drawing can open a screen or leave
        if (!ReviewMode.isOn()) return;
        boolean picture = ReviewPictures.isWaiting();

        int tick = ReviewMode.currentTick();
        String dimension = Minecraft.getInstance().level.dimension().identifier().toString();
        Shape under = ReviewMode.tool == Tool.ERASER && ReviewMode.takesInput() ? ReviewStroke.under(aim, partialTick) : null;
        ReviewNote selected = ReviewMode.selected();
        for (ReviewNote note : ReviewMode.notes.shown()) {
            if (note.shapes.isEmpty() || !ReviewMode.isHere(note, tick) || note.dimension != null && !note.dimension.equals(dimension)) continue;
            // With a note in hand the others step back
            float strength = selected == null || selected == note ? 1 : 0.35f;
            for (Shape shape : note.shapes) draw(shape, partialTick, shape == under ? 1.5f : strength);
            if (!picture) label(note, partialTick, aim.eye());
        }
        for (Shape shape : drawing) draw(shape, partialTick, 1);
        if (!picture && drawing.isEmpty() && ReviewMode.takesInput()) hover(aim, partialTick);
        ReviewPictures.drawn();
    }

    /** What a click would mark. */
    private static void hover(ReviewStroke.Aim aim, float partialTick) {
        int colour = ReviewMode.colour.colour;
        if (ReviewMode.tool == Tool.ERASER) return;
        if (aim.entity() != null) {
            AABB box = ReviewStroke.box(aim.entity(), partialTick).inflate(0.04);
            Gizmos.cuboid(box, GizmoStyle.stroke(colour, 2.5f)).setAlwaysOnTop();
            text(ReviewStroke.name(aim.entity()), new Vec3(box.getCenter().x, box.maxY, box.getCenter().z), aim.eye(), 0xFFFFFFFF);
        } else if (aim.block() != null && ReviewMode.tool != Tool.ARROW) {
            Gizmos.cuboid(new AABB(aim.block().getBlockPos()).inflate(0.004), GizmoStyle.stroke(colour, 2f));
        } else if (aim.block() != null) {
            Gizmos.point(aim.point(), colour, 8f).setAlwaysOnTop();
        }
    }

    private static void label(ReviewNote note, float partialTick, Vec3 eye) {
        AABB box = null;
        for (Shape shape : note.shapes) {
            AABB bounds = bounds(shape, partialTick);
            box = box == null ? bounds : box.minmax(bounds);
        }
        // From inside of it the number would hang in the face
        if (box != null && !box.contains(eye)) text(String.valueOf(note.number), new Vec3(box.getCenter().x, box.maxY, box.getCenter().z), eye, note.kind.colour);
    }

    private static void text(String text, Vec3 over, Vec3 eye, int colour) {
        float scale = (float) Math.clamp(over.distanceTo(eye) * 0.065, 0.3, 8);
        Gizmos.billboardText(text, over.add(0, scale * 0.45, 0), TextGizmo.Style.forColorAndCentered(colour).withScale(scale)).setAlwaysOnTop();
    }

    /** Where a drawing is now. */
    static AABB bounds(Shape shape, float partialTick) {
        if (shape.type == ShapeType.ENTITY) {
            Entity entity = Minecraft.getInstance().level.getEntity(shape.entity);
            if (entity != null) return ReviewStroke.box(entity, partialTick);
        }
        return shape.bounds();
    }

    private static int alpha(int colour, double alpha) {
        return Math.clamp((int) (alpha * 255), 0, 255) << 24 | colour & 0xFFFFFF;
    }

    private static void draw(Shape shape, float partialTick, float strength) {
        int colour = shape.kind.colour;
        switch (shape.type) {
            case BLOCKS -> {
                Set<BlockPos> all = new HashSet<>();
                for (int[] block : shape.blocks) all.add(new BlockPos(block[0], block[1], block[2]));
                GizmoStyle style = GizmoStyle.fill(alpha(colour, 0.5 * strength));
                for (BlockPos pos : all) {
                    for (Direction side : Direction.values()) {
                        // Like one piece of paint: nothing between two painted blocks
                        if (all.contains(pos.relative(side))) continue;
                        double out = 0.006;
                        Vec3 from = new Vec3(pos.getX() - out, pos.getY() - out, pos.getZ() - out);
                        Vec3 to = new Vec3(pos.getX() + 1 + out, pos.getY() + 1 + out, pos.getZ() + 1 + out);
                        Gizmos.rect(from, to, side, style);
                    }
                }
            }
            case BOX -> {
                AABB box = shape.bounds().inflate(0.01);
                Gizmos.cuboid(box, GizmoStyle.strokeAndFill(alpha(colour, strength), 3f, alpha(colour, 0.2 * strength)));
                Gizmos.cuboid(box, GizmoStyle.stroke(alpha(colour, 0.45 * strength), 2f)).setAlwaysOnTop();
            }
            case ENTITY -> {
                AABB box = bounds(shape, partialTick).inflate(0.05);
                Gizmos.cuboid(box, GizmoStyle.strokeAndFill(alpha(colour, strength), 3f, alpha(colour, 0.3 * strength))).setAlwaysOnTop();
            }
            case ARROW -> Gizmos.arrow(ReviewNote.vec(shape.from), ReviewNote.vec(shape.to), alpha(colour, strength), 7f).setAlwaysOnTop();
        }
    }
}
