package flashbackmcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.combo_options.Sizing;
import com.moulberry.flashback.editor.ui.DualCamera;
import com.moulberry.flashback.editor.ui.PathEditor;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.change.KeyframeChangeCameraPosition;
import com.moulberry.flashback.keyframe.change.KeyframeChangeCameraPositionOrbit;
import com.moulberry.flashback.keyframe.change.KeyframeChangeFov;
import com.moulberry.flashback.keyframe.change.KeyframeChangeSpectate;
import com.moulberry.flashback.keyframe.change.KeyframeChangeTrackEntity;
import com.moulberry.flashback.keyframe.handler.KeyframeHandler;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.visuals.ReplayVisuals;
import com.moulberry.flashback.visuals.SpectateCamera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** The free camera, the views of the editor, and pictures of what they show. */
final class Cameras {

    /** A camera keyframe stores where the viewer stands, the picture is taken from its eyes. */
    static final double EYE_HEIGHT = 1.62;

    private Cameras() {}

    static void register() {
        Bridge.add("camera", Cameras::camera);
        Bridge.add("views", args -> Game.client(() -> views(args)));
        Bridge.add("screenshot", Cameras::screenshot);
        Bridge.add("contact_sheet", Cameras::contactSheet);
    }

    // ---- Aiming ----

    static float[] angles(Vec3 eye, Vec3 target) {
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        float yaw = (float) Mth.wrapDegrees(Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        return new float[]{yaw, pitch};
    }

    /** [x, y, z], or an entity: then the middle of it. */
    static Vec3 target(JsonElement element) {
        if (element.isJsonArray()) {
            return Game.vec(element, "look_at");
        }
        Entity entity = Entities.find(element.getAsString());
        return entity.position().add(0, entity.getBbHeight() * 0.65, 0);
    }

    static JsonObject pose() {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = Game.player();
        Entity camera = minecraft.getCameraEntity() != null ? minecraft.getCameraEntity() : player;
        JsonObject json = new JsonObject();
        json.add("position", Game.array(camera.position()));
        json.add("eye", Game.array(camera.getEyePosition()));
        json.addProperty("yaw", Game.round(Mth.wrapDegrees(camera.getYRot())));
        json.addProperty("pitch", Game.round(camera.getXRot()));
        json.addProperty("dimension", camera.level().dimension().identifier().toString());
        json.addProperty("spectating", camera == player ? null : camera.getName().getString() + " (" + camera.getUUID() + ")");
        json.addProperty("perspective", minecraft.options.getCameraType().name().toLowerCase());
        return json;
    }

    static void stopSpectating() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getCameraEntity() != minecraft.player && minecraft.getConnection() != null) {
            minecraft.getConnection().sendCommand("spectate");
        }
        minecraft.options.setCameraType(CameraType.FIRST_PERSON);
    }

    static void move(Vec3 position, float yaw, float pitch) {
        LocalPlayer player = Game.player();
        player.snapTo(position.x, position.y, position.z, yaw, Math.clamp(pitch, -90.0f, 90.0f));
        player.getInterpolation().cancel();
        player.setDeltaMovement(Vec3.ZERO);
    }

    private static JsonObject camera(JsonObject args) throws Exception {
        String action = Game.string(args, "action", "get");
        switch (action) {
            case "get" -> {}
            case "set" -> {
                // Leaving an entity takes a moment, and puts the viewer where the entity is
                boolean left = Game.client(() -> {
                    Game.replay();
                    boolean spectating = Minecraft.getInstance().getCameraEntity() != Game.player();
                    stopSpectating();
                    return spectating;
                });
                if (left) {
                    Game.waitUntil(2_000, () -> Minecraft.getInstance().getCameraEntity() == Minecraft.getInstance().player);
                    Game.frames(3);
                }
                Game.client(() -> {
                    LocalPlayer player = Game.player();
                    Vec3 position = Game.has(args, "position") ? Game.vec(args.get("position"), "position") : player.position();
                    float yaw = (float) Game.number(args, "yaw", player.getYRot());
                    float pitch = (float) Game.number(args, "pitch", player.getXRot());
                    if (Game.has(args, "look_at")) {
                        float[] angles = angles(position.add(0, EYE_HEIGHT, 0), target(args.get("look_at")));
                        yaw = angles[0];
                        pitch = angles[1];
                    }
                    move(position, yaw, pitch);
                    return null;
                });
                Game.frames(2);
            }
            case "spectate" -> {
                Entity entity = Game.client(() -> {
                    Game.replay();
                    Entity found = Entities.find(Game.string(args, "entity"));
                    SpectateCamera.spectateLive(found, Game.choice(SpectateCamera.View.class, Game.string(args, "view", "third_person")));
                    return found;
                });
                if (!Game.waitUntil(3_000, () -> Minecraft.getInstance().getCameraEntity() == entity)) {
                    throw new ToolError("The camera didn't get into " + entity.getName().getString());
                }
                Game.frames(3);
            }
            case "free" -> {
                Game.client(() -> {
                    stopSpectating();
                    return null;
                });
                Game.waitUntil(2_000, () -> Minecraft.getInstance().getCameraEntity() == Minecraft.getInstance().player);
            }
            default -> throw new ToolError("'action' has to be get, set, spectate or free");
        }
        return Game.client(Cameras::pose);
    }

    private static JsonObject views(JsonObject args) {
        Game.replay();
        DualCamera.enabled = Game.bool(args, "dual_camera", DualCamera.enabled);
        DualCamera.livePreview = Game.bool(args, "live_preview", DualCamera.livePreview);
        PathEditor.enabled = Game.bool(args, "path_editor", PathEditor.enabled);
        if (args.has("path_visible_ticks")) {
            if (args.get("path_visible_ticks").isJsonArray() && args.getAsJsonArray("path_visible_ticks").size() == 2) {
                PathEditor.visibleRangeStart = args.getAsJsonArray("path_visible_ticks").get(0).getAsInt();
                PathEditor.visibleRangeEnd = args.getAsJsonArray("path_visible_ticks").get(1).getAsInt();
            } else {
                PathEditor.visibleRangeStart = -1;
                PathEditor.visibleRangeEnd = -1;
            }
        }
        if (Game.bool(args, "free_camera_to_render_camera", false)) {
            DualCamera.syncFreeCameraToRenderCamera();
        }
        return Basics.replayStatus(Game.replay()).getAsJsonObject("views");
    }

    // ---- Pictures ----

    /**
     * The free view has only the place the windows of the editor leave for it. This draws it behind them in the size of
     * the whole window while the call runs, cut to the shape of the video.
     */
    private static <T> T inFullSize(Game.Call<T> call) throws Exception {
        ReplayVisuals visuals = Game.client(() -> Game.editor().replayVisuals);
        Sizing before = visuals.sizing;
        if (before == Sizing.UNDERLAY) {
            return call.get();
        }
        Game.client(() -> {
            visuals.sizing = Sizing.UNDERLAY;
            return null;
        });
        try {
            Game.frames(6);
            return call.get();
        } finally {
            Game.client(() -> {
                visuals.sizing = before;
                return null;
            });
        }
    }

    /** The height of the picture stays: the field of view is measured from top to bottom. */
    private static BufferedImage inShapeOfVideo(BufferedImage picture) {
        EditorState editor = EditorStateManager.getCurrent();
        if (editor == null || editor.replayVisuals.changeAspectRatio == null) {
            return picture;
        }
        int width = Math.round(picture.getHeight() * editor.replayVisuals.changeAspectRatio.aspectRatio());
        return width >= picture.getWidth() ? picture : picture.getSubimage((picture.getWidth() - width) / 2, 0, width, picture.getHeight());
    }

    static BufferedImage capture(boolean renderCamera) throws Exception {
        CompletableFuture<NativeImage> future = new CompletableFuture<>();
        Game.client(() -> {
            RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
            if (renderCamera) {
                target = DualCamera.getRenderTarget();
                if (target == null) {
                    throw new ToolError("The render camera view is not being drawn. Turn on dual_camera and live_preview with the views tool and make "
                        + "sure the scene has camera keyframes, or use contact_sheet.");
                }
            }
            Screenshot.takeScreenshot(target, future::complete);
            return null;
        });
        NativeImage image = Game.await(future, 10_000);
        Path file = Files.createTempFile("flashback-mcp", ".png");
        try (image) {
            image.writeToFile(file);
            BufferedImage read = ImageIO.read(file.toFile());
            // Without transparency: JPEG has none
            BufferedImage opaque = new BufferedImage(read.getWidth(), read.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = opaque.createGraphics();
            graphics.drawImage(read, 0, 0, null);
            graphics.dispose();
            return opaque;
        } finally {
            Files.deleteIfExists(file);
        }
    }

    static BufferedImage fit(BufferedImage image, int maxWidth) {
        if (image.getWidth() <= maxWidth) {
            return image;
        }
        int height = Math.max(1, Math.round(image.getHeight() * (maxWidth / (float) image.getWidth())));
        BufferedImage scaled = new BufferedImage(maxWidth, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = scaled.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        // Halving first, a single big step leaves out pixels
        BufferedImage source = image;
        while (source.getWidth() > maxWidth * 2) {
            BufferedImage half = new BufferedImage(source.getWidth() / 2, source.getHeight() / 2, BufferedImage.TYPE_INT_RGB);
            Graphics2D halfGraphics = half.createGraphics();
            halfGraphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            halfGraphics.drawImage(source, 0, 0, half.getWidth(), half.getHeight(), null);
            halfGraphics.dispose();
            source = half;
        }
        graphics.drawImage(source, 0, 0, maxWidth, height, null);
        graphics.dispose();
        return scaled;
    }

    static JsonObject image(BufferedImage image) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bytes)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(0.85f);
            writer.setOutput(out);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        JsonObject json = new JsonObject();
        json.addProperty("mimeType", "image/jpeg");
        json.addProperty("data", Base64.getEncoder().encodeToString(bytes.toByteArray()));
        return json;
    }

    private static JsonObject screenshot(JsonObject args) throws Exception {
        boolean renderCamera = switch (Game.string(args, "view", "free")) {
            case "free" -> false;
            case "render" -> true;
            default -> throw new ToolError("'view' has to be free or render");
        };
        boolean small = !renderCamera && Flashback.isInReplay() && ReplayUI.shouldModifyViewport()
            && Game.client(() -> Minecraft.getInstance().gameRenderer.mainRenderTarget().width) < 640;
        BufferedImage picture = small ? inFullSize(() -> inShapeOfVideo(capture(false))) : capture(renderCamera);
        JsonObject json = new JsonObject();
        if (Game.has(args, "save_to")) {
            Path file = Path.of(Game.string(args, "save_to"));
            if (!file.isAbsolute() || !file.toString().toLowerCase().endsWith(".png")) {
                throw new ToolError("'save_to' has to be a full path that ends in .png");
            }
            if (Files.exists(file)) {
                throw new ToolError(file + " already exists");
            }
            ImageIO.write(picture, "png", file.toFile());
            json.addProperty("saved", file.toString());
        }
        json.add("image", image(fit(picture, Math.clamp(Game.integer(args, "max_width", 1280), 64, 3840))));
        json.addProperty("original_size", picture.getWidth() + "x" + picture.getHeight());
        if (Minecraft.getInstance().player != null && !renderCamera) {
            json.add("camera", Game.client(Cameras::pose));
        }
        return json;
    }

    /** Puts the free camera where the keyframes want it. */
    private static final class Shot implements KeyframeHandler {
        private final boolean hold;
        private Vector3d position;
        private double yaw, pitch, roll;
        private Float fov;
        private UUID inside;

        private Shot(boolean hold) {
            this.hold = hold;
        }

        /**
         * A track that is over only counts when no other one moves the camera, as in an exported video. The render view
         * of the editor prefers the one that is over.
         */
        static boolean at(int tick) {
            Shot shot = new Shot(false);
            Game.editor().applyKeyframes(shot, tick);
            Shot held = new Shot(true);
            Game.editor().applyKeyframes(held, tick);
            if (shot.position == null) {
                shot.position = held.position;
                shot.yaw = held.yaw;
                shot.pitch = held.pitch;
                shot.roll = held.roll;
                shot.inside = held.inside;
            }
            if (shot.position == null) {
                return false;
            }
            stopSpectating();
            move(new Vec3(shot.position.x, shot.position.y, shot.position.z), (float) shot.yaw, (float) shot.pitch);
            SpectateCamera.setHiddenInMainView(shot.inside);
            ReplayVisuals visuals = Game.editor().replayVisuals;
            visuals.overrideRoll = Math.abs(shot.roll) >= 0.01;
            visuals.overrideRollAmount = (float) shot.roll;
            if (held.fov != null) {
                visuals.setFov(held.fov);
            }
            return true;
        }

        @Override
        public Minecraft getMinecraft() {
            return Minecraft.getInstance();
        }

        @Override
        public boolean supportsKeyframeChange(Class<? extends KeyframeChange> type) {
            return type == KeyframeChangeCameraPosition.class || type == KeyframeChangeCameraPositionOrbit.class || type == KeyframeChangeTrackEntity.class
                || type == KeyframeChangeSpectate.class || type == KeyframeChangeFov.class;
        }

        @Override
        public boolean alwaysApplyLastKeyframe() {
            return this.hold;
        }

        @Override
        public void applyCameraPosition(Vector3d position, double yaw, double pitch, double roll) {
            this.position = new Vector3d(position);
            this.yaw = yaw;
            this.pitch = pitch;
            this.roll = roll;
            this.inside = null;
        }

        @Override
        public void applyHiddenCameraEntity(UUID entity) {
            this.inside = entity;
        }

        @Override
        public void applyFov(float fov) {
            this.fov = fov;
        }
    }

    /** What the render camera sees at several ticks, side by side. The playhead and the free camera go back after it. */
    private static JsonObject contactSheet(JsonObject args) throws Exception {
        ReplayServer replay = Game.replay();
        Game.editor();
        List<Integer> ticks = new ArrayList<>();
        if (Game.has(args, "ticks")) {
            for (JsonElement tick : args.getAsJsonArray("ticks")) {
                ticks.add(tick.getAsInt());
            }
        } else {
            int start = Game.integer(args, "start", 0);
            int end = Game.integer(args, "end", replay.getTotalReplayTicks());
            int count = Math.clamp(Game.integer(args, "count", 6), 1, 24);
            for (int i = 0; i < count; i++) {
                ticks.add(count == 1 ? start : start + Math.round((end - start) * (i / (float) (count - 1))));
            }
        }
        if (ticks.isEmpty() || ticks.size() > 24) {
            throw new ToolError("Between 1 and 24 pictures are possible");
        }
        boolean freeCamera = Game.string(args, "view", "render").equals("free");

        record Before(int tick, boolean paused, boolean dual, Vec3 position, float yaw, float pitch, boolean fov, float fovAmount, boolean roll, float rollAmount, boolean paths, boolean pathEditor) {}

        List<BufferedImage> pictures = new ArrayList<>();
        Game.PLAYHEAD.lock();
        try {
            Before before = Game.client(() -> {
                LocalPlayer player = Game.player();
                ReplayVisuals visuals = Game.editor().replayVisuals;
                Before state = new Before(replay.getReplayTick(), replay.replayPaused, DualCamera.enabled, player.position(), player.getYRot(), player.getXRot(),
                    visuals.overrideFov, visuals.overrideFovAmount, visuals.overrideRoll, visuals.overrideRollAmount, visuals.cameraPath, PathEditor.enabled);
                // Keyframes must not move the free camera by themselves while this does it
                DualCamera.enabled = true;
                visuals.cameraPath = false;
                PathEditor.enabled = false;
                return state;
            });
            try {
                inFullSize(() -> {
                    int width = ticks.size() == 1 ? 1280 : ticks.size() <= 4 ? 640 : 420;
                    for (int tick : ticks) {
                        Game.seek(replay, tick);
                        if (!freeCamera) {
                            boolean moved = Game.client(() -> Shot.at(tick));
                            if (!moved) {
                                throw new ToolError("The scene has no camera keyframes that apply at tick " + tick + ". Use view \"free\" for the free camera.");
                            }
                            // Chunks and entities at the new place
                            Thread.sleep(Math.clamp(Game.integer(args, "settle_millis", 300), 0, 5000));
                        }
                        Game.frames(2);
                        BufferedImage picture = fit(inShapeOfVideo(capture(false)), width);
                        Graphics2D graphics = picture.createGraphics();
                        graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 16));
                        String label = "tick " + tick;
                        graphics.setColor(new Color(0, 0, 0, 170));
                        graphics.fillRect(0, 0, graphics.getFontMetrics().stringWidth(label) + 12, 24);
                        graphics.setColor(Color.WHITE);
                        graphics.drawString(label, 6, 18);
                        graphics.dispose();
                        pictures.add(picture);
                    }
                    return null;
                });
            } finally {
                Game.client(() -> {
                    DualCamera.enabled = before.dual;
                    ReplayVisuals visuals = Game.editor().replayVisuals;
                    visuals.overrideFov = before.fov;
                    visuals.overrideFovAmount = before.fovAmount;
                    visuals.overrideRoll = before.roll;
                    visuals.overrideRollAmount = before.rollAmount;
                    visuals.cameraPath = before.paths;
                    PathEditor.enabled = before.pathEditor;
                    SpectateCamera.setHiddenInMainView(null);
                    move(before.position, before.yaw, before.pitch);
                    return null;
                });
                replay.goToReplayTick(before.tick);
                Game.waitUntil(60_000, () -> Game.settled(replay));
                replay.replayPaused = before.paused;
            }
        } finally {
            Game.PLAYHEAD.unlock();
        }

        int columns = pictures.size() <= 1 ? 1 : pictures.size() <= 4 ? 2 : pictures.size() <= 12 ? 3 : 4;
        int rows = (pictures.size() + columns - 1) / columns;
        int width = pictures.getFirst().getWidth();
        int height = pictures.getFirst().getHeight();
        BufferedImage sheet = new BufferedImage(columns * (width + 4) - 4, rows * (height + 4) - 4, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = sheet.createGraphics();
        for (int i = 0; i < pictures.size(); i++) {
            graphics.drawImage(pictures.get(i), (i % columns) * (width + 4), (i / columns) * (height + 4), null);
        }
        graphics.dispose();

        JsonObject json = new JsonObject();
        json.add("image", image(sheet));
        JsonArray ticksJson = new JsonArray();
        ticks.forEach(ticksJson::add);
        json.add("ticks", ticksJson);
        return json;
    }
}
