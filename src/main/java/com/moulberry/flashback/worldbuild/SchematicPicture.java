package com.moulberry.flashback.worldbuild;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3f;

/** Draws a building from a corner above it, without the graphics card: a ray through the blocks for every pixel. Any thread. */
final class SchematicPicture {
    private SchematicPicture() {}

    private static final int SIZE = 160, SAMPLES = 2;

    static NativeImage draw(BuildShape shape) {
        // The usual view of items: from the south east, 30 degrees down
        Vector3f look = new Vector3f(-1, -0.8165f, -1).normalize();
        Vector3f right = new Vector3f(look).cross(0, 1, 0).normalize(), up = new Vector3f(right).cross(look).normalize();
        Vector3f middle = new Vector3f(shape.sizeX / 2f, shape.sizeY / 2f, shape.sizeZ / 2f);
        float halfWidth = (shape.sizeX * Math.abs(right.x) + shape.sizeZ * Math.abs(right.z)) / 2;
        float halfHeight = (shape.sizeX * Math.abs(up.x) + shape.sizeY * Math.abs(up.y) + shape.sizeZ * Math.abs(up.z)) / 2;
        float scale = Math.max(halfWidth, halfHeight) * 1.04f, away = shape.sizeX + shape.sizeY + shape.sizeZ + 4;

        NativeImage image = new NativeImage(SIZE, SIZE, true);
        Vector3f from = new Vector3f();
        for (int py = 0; py < SIZE; py++) {
            for (int px = 0; px < SIZE; px++) {
                int alpha = 0, red = 0, green = 0, blue = 0;
                for (int sample = 0; sample < SAMPLES * SAMPLES; sample++) {
                    float x = ((px + (sample % SAMPLES + 0.5f) / SAMPLES) / SIZE * 2 - 1) * scale;
                    float y = (1 - (py + (sample / SAMPLES + 0.5f) / SAMPLES) / SIZE * 2) * scale;
                    from.set(middle).fma(x, right).fma(y, up).fma(-away, look);
                    int color = trace(shape, from, look);
                    int a = ARGB.alpha(color);
                    alpha += a;
                    red += ARGB.red(color) * a;
                    green += ARGB.green(color) * a;
                    blue += ARGB.blue(color) * a;
                }
                if (alpha > 0) image.setPixel(px, py, ARGB.color(alpha / (SAMPLES * SAMPLES), red / alpha, green / alpha, blue / alpha));
            }
        }
        return image;
    }

    private static int trace(BuildShape shape, Vector3f from, Vector3f look) {
        // Into the box first
        float enter = 0, leave = Float.MAX_VALUE;
        int[] size = {shape.sizeX, shape.sizeY, shape.sizeZ};
        for (int axis = 0; axis < 3; axis++) {
            float a = -from.get(axis) / look.get(axis), b = (size[axis] - from.get(axis)) / look.get(axis);
            enter = Math.max(enter, Math.min(a, b));
            leave = Math.min(leave, Math.max(a, b));
        }
        if (enter >= leave) return 0;

        int[] cell = new int[3], step = new int[3];
        float[] next = new float[3], every = new float[3];
        for (int axis = 0; axis < 3; axis++) {
            float at = from.get(axis) + look.get(axis) * (enter + 1e-4f);
            cell[axis] = Math.clamp((int) Math.floor(at), 0, size[axis] - 1);
            step[axis] = look.get(axis) < 0 ? -1 : 1;
            every[axis] = Math.abs(1 / look.get(axis));
            next[axis] = (cell[axis] + (step[axis] > 0 ? 1 : 0) - from.get(axis)) / look.get(axis);
        }
        int seen = 0;
        while (cell[0] >= 0 && cell[1] >= 0 && cell[2] >= 0 && cell[0] < size[0] && cell[1] < size[1] && cell[2] < size[2]) {
            BlockState state = shape.get(cell[0], cell[1], cell[2]);
            if (state != null) {
                seen = under(seen, hit(shape, state, cell, from, look));
                if (ARGB.alpha(seen) > 250) return seen;
            }
            int axis = next[0] < next[1] ? next[0] < next[2] ? 0 : 2 : next[1] < next[2] ? 1 : 2;
            cell[axis] += step[axis];
            next[axis] += every[axis];
        }
        return seen;
    }

    /** {@code back} seen through {@code front}. */
    private static int under(int front, int back) {
        int frontAlpha = ARGB.alpha(front), backAlpha = ARGB.alpha(back) * (255 - frontAlpha) / 255, alpha = frontAlpha + backAlpha;
        if (alpha == 0) return 0;
        return ARGB.color(alpha, (ARGB.red(front) * frontAlpha + ARGB.red(back) * backAlpha) / alpha,
            (ARGB.green(front) * frontAlpha + ARGB.green(back) * backAlpha) / alpha, (ARGB.blue(front) * frontAlpha + ARGB.blue(back) * backAlpha) / alpha);
    }

    /** The nearest pixel of the block's faces on the way, 0 when the ray goes past them. */
    private static int hit(BuildShape shape, BlockState state, int[] cell, Vector3f from, Vector3f look) {
        float nearest = Float.MAX_VALUE;
        int color = 0;
        Vector3f first = new Vector3f(), second = new Vector3f(), normal = new Vector3f(), at = new Vector3f();
        for (BlockFaces.Face face : BlockFaces.of(state)) {
            if (face.side() != null && !BlockFaces.visible(face, state, shape.get(cell[0] + face.side().getStepX(), cell[1] + face.side().getStepY(), cell[2] + face.side().getStepZ()))) continue;
            Vector3f[] corners = face.corners();
            corners[1].sub(corners[0], first);
            corners[3].sub(corners[0], second);
            first.cross(second, normal);
            float facing = normal.dot(look);
            if (facing >= -1e-7f) continue;
            at.set(corners[0]).add(cell[0], cell[1], cell[2]).sub(from);
            float distance = at.dot(normal) / facing;
            if (distance >= nearest) continue;
            // From the first corner, along both sides of the face
            at.negate().fma(distance, look);
            float s = at.dot(first) / first.lengthSquared(), t = at.dot(second) / second.lengthSquared();
            if (s < 0 || t < 0 || s > 1 || t > 1) continue;
            float u = face.u()[0] + (face.u()[1] - face.u()[0]) * s + (face.u()[3] - face.u()[0]) * t;
            float v = face.v()[0] + (face.v()[1] - face.v()[0]) * s + (face.v()[3] - face.v()[0]) * t;
            int pixel = face.pixel(u, v);
            if (ARGB.alpha(pixel) < 26) continue;
            nearest = distance;
            color = pixel;
        }
        return color;
    }
}
