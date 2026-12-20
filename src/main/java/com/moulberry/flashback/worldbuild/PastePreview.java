package com.moulberry.flashback.worldbuild;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.visuals.FlashbackDrawBuffer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

/** The building that is about to be pasted, half transparent at the crosshair. Client thread. */
public final class PastePreview {
    private PastePreview() {}

    /** With more faces than this only the box is drawn. */
    private static final int MAX_FACES = 1_000_000;
    private static final int LINE = 0xFF7CF07C;

    private static @Nullable BuildShape shape;
    private static @Nullable BlockPos corner;
    private static boolean following;
    private static int lift;
    /** Started in the editor: it comes back when the preview is over. */
    private static boolean fromEditor;
    private static @Nullable FlashbackDrawBuffer mesh;
    private static boolean meshStale;
    private static int hintIn;
    private static boolean shown;

    public static boolean isOpen() {
        return shape != null;
    }

    /** @param fromEditor switches to edit mode (F4) for as long as the preview is open */
    public static void start(BuildShape pasted, boolean fromEditor) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!Flashback.isInReplay() || minecraft.player == null || pasted.count() == 0) return;
        PastePreview.fromEditor = fromEditor || isOpen() && PastePreview.fromEditor;
        shape = pasted;
        corner = null;
        following = true;
        lift = 0;
        meshStale = true;
        hintIn = 0;
        shown = false;
        if (fromEditor && minecraft.player.isSpectator()) Flashback.toggleReplayEditMode();
    }

    static void tick() {
        if (shape == null) return;
        if (!Flashback.isInReplay() || Flashback.EXPORT_JOB != null) {
            forget();
            return;
        }
        if (BuildTools.building()) shown = true;
        else if (shown && ReplayUI.isActive()) {
            // Out of edit mode with F4
            forget();
            return;
        }
        if (shown && --hintIn <= 0) {
            hintIn = 20;
            BuildTools.tell(I18n.get(following ? "flashback.build.preview_hint" : "flashback.build.preview_hint_still"));
        }
    }

    static void toggleFollowing() {
        following = !following;
        // Where it stands now is where it stays; following again starts at the crosshair
        if (following) lift = 0;
        hintIn = 0;
    }

    static void lift(int blocks) {
        lift += blocks;
        if (!following && corner != null) corner = corner.above(blocks);
    }

    static void rotate() {
        if (shape == null) return;
        BuildShape before = shape;
        shape = before.rotated();
        if (corner != null) corner = shape.cornerFor(corner.offset(before.sizeX / 2, 0, before.sizeZ / 2));
        meshStale = true;
    }

    static void confirm() {
        if (shape == null || corner == null) return;
        BuildShape pasted = shape;
        BlockPos at = corner;
        BuildTools.onServer(player -> {
            int placed = BuildCommands.place(player.level(), at, pasted);
            BuildTools.tell(I18n.get("flashback.build.pasted", placed));
        });
        close();
    }

    static void cancel() {
        close();
        BuildTools.tell(I18n.get("flashback.build.preview_cancelled"));
    }

    private static void close() {
        boolean back = fromEditor;
        forget();
        var player = Minecraft.getInstance().player;
        if (back && player != null && !player.isSpectator()) Flashback.toggleReplayEditMode();
    }

    static void forget() {
        shape = null;
        corner = null;
        fromEditor = false;
        if (mesh != null) mesh.close();
        mesh = null;
    }

    /** Every frame, where gizmos can be added. */
    public static void renderBox() {
        if (shape == null || Minecraft.getInstance().gui.hud.isHidden() || !BuildTools.building()) return;
        if (following || corner == null) corner = aim(shape).above(lift);
        AABB box = new AABB(corner.getX(), corner.getY(), corner.getZ(), corner.getX() + shape.sizeX, corner.getY() + shape.sizeY, corner.getZ() + shape.sizeZ);
        Gizmos.cuboid(box.inflate(0.005), GizmoStyle.stroke(LINE, 2.5f));
        SelectionFrame.label(shape.sizeText(), new Vec3(box.getCenter().x, box.maxY, box.getCenter().z), Minecraft.getInstance().gameRenderer.mainCamera().position());
    }

    /** The smallest corner of the shape when it stands on, hangs under or leans against what the crosshair points at. */
    private static BlockPos aim(BuildShape shape) {
        Minecraft minecraft = Minecraft.getInstance();
        Camera camera = minecraft.gameRenderer.mainCamera();
        Vec3 eye = camera.position(), look = new Vec3(camera.forwardVector());
        int size = Math.max(shape.sizeX, Math.max(shape.sizeY, shape.sizeZ));
        BlockHitResult hit = minecraft.level.clip(new ClipContext(eye, eye.add(look.scale(128 + size)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, minecraft.player));
        if (hit.getType() == HitResult.Type.MISS) return shape.cornerFor(BlockPos.containing(eye.add(look.scale(6 + size))));
        BlockPos at = hit.getBlockPos().relative(hit.getDirection());
        BlockPos corner = shape.cornerFor(at);
        return switch (hit.getDirection()) {
            case UP -> corner;
            case DOWN -> corner.below(shape.sizeY - 1);
            case EAST -> new BlockPos(at.getX(), corner.getY(), corner.getZ());
            case WEST -> new BlockPos(at.getX() - shape.sizeX + 1, corner.getY(), corner.getZ());
            case SOUTH -> new BlockPos(corner.getX(), corner.getY(), at.getZ());
            case NORTH -> new BlockPos(corner.getX(), corner.getY(), at.getZ() - shape.sizeZ + 1);
        };
    }

    /** With the blocks of the world already drawn. */
    public static void renderBlocks(PoseStack poseStack, CameraRenderState camera) {
        if (shape == null || corner == null || Minecraft.getInstance().gui.hud.isHidden() || !BuildTools.building()) return;
        RenderType type = RenderTypes.translucentMovingBlock();
        if (meshStale) {
            meshStale = false;
            if (mesh != null) mesh.close();
            mesh = build(shape, type);
        }
        if (mesh == null) return;
        var stack = RenderSystem.getModelViewStack();
        stack.pushMatrix();
        stack.set(poseStack.last().pose());
        // A hair closer to the eye, so it doesn't flicker where the world has a block in the same place
        stack.scale(0.9985f);
        stack.translate((float) (corner.getX() - camera.pos.x), (float) (corner.getY() - camera.pos.y), (float) (corner.getZ() - camera.pos.z));
        mesh.drawRenderType(type.prepare());
        stack.popMatrix();
    }

    private static @Nullable FlashbackDrawBuffer build(BuildShape shape, RenderType type) {
        try (ByteBufferBuilder memory = new ByteBufferBuilder(1 << 20)) {
            BufferBuilder builder = new BufferBuilder(memory, type.primitiveTopology(), type.format());
            int[] faces = {0};
            shape.forEach((x, y, z, state, data) -> {
                if (faces[0] > MAX_FACES) return;
                for (BlockFaces.Face face : BlockFaces.of(state)) {
                    Direction side = face.side();
                    if (side != null && !BlockFaces.visible(face, state, shape.get(x + side.getStepX(), y + side.getStepY(), z + side.getStepZ()))) continue;
                    faces[0]++;
                    int color = ARGB.color(0xB8, face.color());
                    for (int i = 0; i < 4; i++) {
                        Vector3f at = face.corners()[i];
                        builder.addVertex(x + at.x, y + at.y, z + at.z).setColor(color).setUv(face.u()[i], face.v()[i])
                            .setLight(LightCoordsUtil.FULL_BRIGHT).setNormal(0, 1, 0);
                    }
                }
            });
            MeshData built = builder.build();
            if (built == null) return null;
            if (faces[0] > MAX_FACES) {
                built.close();
                BuildTools.tell(I18n.get("flashback.build.preview_too_big"));
                return null;
            }
            FlashbackDrawBuffer buffer = new FlashbackDrawBuffer(GpuBuffer.USAGE_MAP_WRITE);
            buffer.upload(built);
            return buffer;
        }
    }
}
