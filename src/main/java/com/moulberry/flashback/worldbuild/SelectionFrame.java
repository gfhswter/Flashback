package com.moulberry.flashback.worldbuild;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * The WorldEdit selection drawn in the world: outline, faint fill, size. While building, its corners and the middles of
 * its faces can be caught with the crosshair and dragged. Client thread.
 */
public final class SelectionFrame {
    private SelectionFrame() {}

    private static final int LINE = 0xFF6FD8FF, FILL = 0x206FD8FF, HANDLE = 0xFFFFFFFF, HOVERED = 0xFFFFD23C;
    private static final double REACH = 200;

    /** Which sides of the box it moves: -1 the smallest, 1 the largest, 0 none. */
    private record Handle(int x, int y, int z) {
        int side(int axis) {
            return axis == 0 ? this.x : axis == 1 ? this.y : this.z;
        }

        Vec3 at(int[] box) {
            return new Vec3(at(box, 0), at(box, 1), at(box, 2));
        }

        private double at(int[] box, int axis) {
            int side = side(axis);
            return side < 0 ? box[axis] : side > 0 ? box[axis + 3] + 1 : (box[axis] + box[axis + 3] + 1) / 2.0;
        }

        boolean isFace() {
            return Math.abs(this.x) + Math.abs(this.y) + Math.abs(this.z) == 1;
        }
    }

    private static final java.util.List<Handle> HANDLES = new java.util.ArrayList<>();
    static {
        for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++) for (int z = -1; z <= 1; z++) {
            int moved = Math.abs(x) + Math.abs(y) + Math.abs(z);
            if (moved == 1 || moved == 3) HANDLES.add(new Handle(x, y, z));
        }
    }

    private static @Nullable Handle hovered;
    private static @Nullable Handle dragged;
    private static Vec3 grabbedAt = Vec3.ZERO;
    private static double grabbedDistance;
    private static int[] startBox = new int[6];
    /** Shown instead of the selection from the first drag until the server has it. */
    private static int @Nullable [] ownBox;

    /** Every frame, where gizmos can be added. */
    public static void render() {
        var selection = BuildTools.selection;
        Minecraft minecraft = Minecraft.getInstance();
        hovered = null;
        if (selection == null || minecraft.level == null || minecraft.gui.hud.isHidden()
                || !selection.dimension().equals(minecraft.level.dimension().identifier().toString())) {
            return;
        }
        Camera camera = minecraft.gameRenderer.mainCamera();
        Vec3 eye = camera.position(), look = new Vec3(camera.forwardVector());
        if (dragged != null) ownBox = drag(dragged, eye, look);
        int[] box = ownBox != null ? ownBox : selection.box();

        AABB bounds = new AABB(box[0], box[1], box[2], box[3] + 1, box[4] + 1, box[5] + 1);
        // A little outside of the blocks, so the fill doesn't flicker on their faces
        Gizmos.cuboid(bounds.inflate(0.005), GizmoStyle.strokeAndFill(LINE, 2.5f, FILL));
        Gizmos.cuboid(bounds.inflate(0.005), GizmoStyle.stroke(0x506FD8FF, 1.5f)).setAlwaysOnTop();
        Vec3 label = new Vec3((box[0] + box[3] + 1) / 2.0, box[4] + 1, (box[2] + box[5] + 1) / 2.0);
        label(BuildTools.sizeText(box), label, eye);

        if (!selection.cuboid() || !BuildTools.building() || PastePreview.isOpen()) return;
        double smallest = Math.min(bounds.getXsize(), Math.min(bounds.getYsize(), bounds.getZsize()));
        if (dragged == null) hovered = find(box, smallest, eye, look);
        for (Handle handle : HANDLES) {
            Vec3 at = handle.at(box);
            double size = size(at, eye, smallest);
            boolean active = handle.equals(dragged) || handle.equals(hovered);
            if (active) size *= 1.4;
            Gizmos.cuboid(AABB.ofSize(at, size * 2, size * 2, size * 2), GizmoStyle.strokeAndFill(0xFF202020, 1.5f, active ? HOVERED : HANDLE)).setAlwaysOnTop();
        }
    }

    static void label(String text, Vec3 over, Vec3 eye) {
        float scale = (float) Math.clamp(over.distanceTo(eye) * 0.065, 0.4, 8);
        Gizmos.billboardText(text, over.add(0, scale * 0.9, 0), TextGizmo.Style.whiteAndCentered().withScale(scale)).setAlwaysOnTop();
    }

    private static double size(Vec3 handle, Vec3 eye, double smallest) {
        return Math.min(Math.clamp(handle.distanceTo(eye) * 0.011, 0.05, 1.2), smallest * 0.16);
    }

    /** The nearest handle under the crosshair. */
    private static @Nullable Handle find(int[] box, double smallest, Vec3 eye, Vec3 look) {
        Handle best = null;
        double nearest = Double.MAX_VALUE;
        for (Handle handle : HANDLES) {
            Vec3 at = handle.at(box);
            double distance = at.distanceTo(eye);
            if (distance > REACH || distance > nearest) continue;
            double reach = Math.max(size(at, eye, smallest) * 1.5, distance * 0.008);
            AABB area = AABB.ofSize(at, reach * 2, reach * 2, reach * 2);
            if (!area.contains(eye) && area.clip(eye, eye.add(look.scale(distance + 2))).isEmpty()) continue;
            best = handle;
            nearest = distance;
        }
        return best;
    }

    /** @return true when there was a handle under the crosshair */
    static boolean grab() {
        var selection = BuildTools.selection;
        if (hovered == null || selection == null) return false;
        dragged = hovered;
        startBox = (ownBox != null ? ownBox : selection.box()).clone();
        grabbedAt = dragged.at(startBox);
        grabbedDistance = grabbedAt.distanceTo(Minecraft.getInstance().gameRenderer.mainCamera().position());
        BuildTools.tell(I18n.get("flashback.build.drag_hint"));
        return true;
    }

    private static int[] drag(Handle handle, Vec3 eye, Vec3 look) {
        int[] box = startBox.clone();
        Vec3 target;
        if (handle.isFace()) {
            // A face slides along its own axis: the point of the axis that is closest to the line of sight
            Vec3 axis = new Vec3(handle.x() != 0 ? 1 : 0, handle.y() != 0 ? 1 : 0, handle.z() != 0 ? 1 : 0);
            double along = axis.dot(look), spread = 1 - along * along;
            if (spread < 0.003) return ownBox != null ? ownBox : box;
            Vec3 between = grabbedAt.subtract(eye);
            double onSight = (between.dot(look) - between.dot(axis) * along) / spread;
            if (onSight < 0) return ownBox != null ? ownBox : box;
            double slide = Math.clamp((between.dot(look) * along - between.dot(axis)) / spread, -REACH, REACH);
            target = grabbedAt.add(axis.scale(slide));
        } else {
            // A corner is carried in front of the eyes, as far away as it was caught
            target = eye.add(look.scale(grabbedDistance));
        }
        var level = Minecraft.getInstance().level;
        for (int axis = 0; axis < 3; axis++) {
            int side = handle.side(axis);
            if (side == 0) continue;
            int edge = (int) Math.round(axis == 0 ? target.x : axis == 1 ? target.y : target.z);
            if (axis == 1 && level != null) edge = Math.clamp(edge, level.getMinY(), level.getMaxY() + 1);
            if (side < 0) box[axis] = Math.min(edge, box[axis + 3]);
            else box[axis + 3] = Math.max(edge - 1, box[axis]);
        }
        return box;
    }

    /** @return true when something was dragged */
    static boolean release() {
        if (dragged == null) return false;
        dragged = null;
        int[] box = ownBox;
        if (box == null || java.util.Arrays.equals(box, startBox)) {
            ownBox = null;
            return true;
        }
        BuildTools.onServer(player -> {
            try {
                WorldEditBridge.select(player, box);
                BuildTools.selection = WorldEditBridge.selection(player);
            } finally {
                Minecraft.getInstance().execute(() -> {
                    if (ownBox == box) ownBox = null;
                });
            }
        });
        return true;
    }

    /** The mouse went somewhere else: the selection stays as it was before the drag. */
    static void drop() {
        if (dragged == null) return;
        dragged = null;
        ownBox = null;
    }
}
