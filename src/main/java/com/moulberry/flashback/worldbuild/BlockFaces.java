package com.moulberry.flashback.worldbuild;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.ARGB;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** What a block looks like without a world around it: its textured faces, for the paste preview and the schematic pictures. Any thread. */
final class BlockFaces {
    private BlockFaces() {}

    /**
     * Four corners in the block's own space; {@code u} and {@code v} on the block atlas. {@code color} has the tint
     * and the shade of the side in it. {@code side}: hidden when a solid block stands there, null for never.
     */
    record Face(@Nullable Direction side, Vector3f[] corners, float[] u, float[] v, int color, TextureAtlasSprite sprite) {
        /** The colour of the texture there, with the tint; 0 where it has a hole. */
        int pixel(float u, float v) {
            NativeImage image = this.sprite.contents().originalImage;
            int x = Math.clamp((int) ((u - this.sprite.getU0()) / (this.sprite.getU1() - this.sprite.getU0()) * this.sprite.contents().width()), 0, this.sprite.contents().width() - 1);
            int y = Math.clamp((int) ((v - this.sprite.getV0()) / (this.sprite.getV1() - this.sprite.getV0()) * this.sprite.contents().height()), 0, this.sprite.contents().height() - 1);
            return ARGB.multiply(image.getPixel(x, y), this.color);
        }
    }

    private static volatile @Nullable BlockStateModelSet models;
    private static volatile Map<BlockState, List<Face>> known = new ConcurrentHashMap<>();

    static List<Face> of(BlockState state) {
        BlockStateModelSet current = Minecraft.getInstance().getModelManager().getBlockStateModelSet();
        if (current != models) {
            // Another resource pack
            known = new ConcurrentHashMap<>();
            models = current;
        }
        return known.computeIfAbsent(state, BlockFaces::read);
    }

    /** Whether a face of {@code state} can be seen when {@code neighbour} is next to it. */
    static boolean visible(Face face, BlockState state, @Nullable BlockState neighbour) {
        if (face.side() == null || neighbour == null) return true;
        if (!state.getFluidState().isEmpty() && state.getFluidState().getType().isSame(neighbour.getFluidState().getType())) return false;
        return Block.shouldRenderFace(state, neighbour, face.side());
    }

    private static List<Face> read(BlockState state) {
        Minecraft minecraft = Minecraft.getInstance();
        List<Face> faces = new ArrayList<>();
        List<BlockStateModelPart> parts = new ArrayList<>();
        var model = minecraft.getModelManager().getBlockStateModelSet().get(state);
        model.collectParts(RandomSource.create(42), parts);
        for (BlockStateModelPart part : parts) {
            for (BakedQuad quad : part.getQuads(null)) faces.add(face(null, quad, state));
            for (Direction side : Direction.values()) for (BakedQuad quad : part.getQuads(side)) faces.add(face(side, quad, state));
        }
        var fluid = state.getFluidState();
        if (!fluid.isEmpty()) {
            var look = minecraft.getModelManager().getFluidStateModelSet().get(fluid);
            int tint = look.tintSource() == null ? -1 : look.tintSource().color(state);
            box(faces, new AABB(0, 0, 0, 1, fluid.getOwnHeight(), 1), look.stillMaterial().sprite(), tint);
        }
        if (faces.isEmpty() && !state.isAir()) {
            // A chest, a sign, a bed: drawn by the game in another way, so here it is its shape in its main texture
            for (AABB part : state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) box(faces, part, model.particleMaterial().sprite(), -1);
        }
        return List.copyOf(faces);
    }

    private static Face face(@Nullable Direction side, BakedQuad quad, BlockState state) {
        Vector3f[] corners = new Vector3f[4];
        float[] u = new float[4], v = new float[4];
        for (int i = 0; i < 4; i++) {
            corners[i] = new Vector3f(quad.position(i));
            u[i] = UVPair.unpackU(quad.packedUV(i));
            v[i] = UVPair.unpackV(quad.packedUV(i));
        }
        var material = quad.materialInfo();
        int color = -1;
        if (material.isTinted()) {
            var tint = Minecraft.getInstance().getBlockColors().getTintSource(state, material.tintIndex());
            if (tint != null) color = tint.color(state);
        }
        return new Face(side, corners, u, v, shade(color, material.shade() ? quad.direction() : null), material.sprite());
    }

    private static int shade(int color, @Nullable Direction side) {
        return ARGB.scaleRGB(color | 0xFF000000, side == null ? 1 : CardinalLighting.DEFAULT.byFace(side));
    }

    private static void box(List<Face> faces, AABB box, TextureAtlasSprite sprite, int tint) {
        for (Direction side : Direction.values()) {
            int axis = side.getAxis().ordinal();
            boolean top = side.getAxisDirection() == Direction.AxisDirection.POSITIVE;
            double[] min = {box.minX, box.minY, box.minZ}, max = {box.maxX, box.maxY, box.maxZ};
            int first = (axis + 1) % 3, second = (axis + 2) % 3;
            Vector3f[] corners = new Vector3f[4];
            float[] u = new float[4], v = new float[4];
            for (int i = 0; i < 4; i++) {
                // Counterclockwise seen from outside
                int corner = top ? i : 3 - i;
                double[] at = new double[3];
                at[axis] = top ? max[axis] : min[axis];
                at[first] = corner == 1 || corner == 2 ? max[first] : min[first];
                at[second] = corner >= 2 ? max[second] : min[second];
                corners[i] = new Vector3f((float) at[0], (float) at[1], (float) at[2]);
                double across = axis == 0 ? at[2] : at[0], down = axis == 1 ? at[2] : 1 - at[1];
                u[i] = sprite.getU((float) Math.clamp(across, 0, 1));
                v[i] = sprite.getV((float) Math.clamp(down, 0, 1));
            }
            boolean edge = top ? max[axis] >= 1 : min[axis] <= 0;
            faces.add(new Face(edge ? side : null, corners, u, v, shade(tint, side), sprite));
        }
    }
}
