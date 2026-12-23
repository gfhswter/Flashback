package com.moulberry.flashback.review;

import com.google.gson.Gson;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.overdub.OverdubSession;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.project.TikToks;
import com.moulberry.flashback.review.ReviewNote.Kind;
import com.moulberry.flashback.review.ReviewNote.Shape;
import com.moulberry.flashback.review.ReviewNote.Status;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.util.Mth;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Looking through a video from inside its world, and drawing on it what should be different. The editor's windows are
 * gone meanwhile; the replay goes back and forth with the mouse wheel. What is drawn and written is saved right away.
 */
public final class ReviewMode {
    enum Tool {
        BRUSH, BOX, POINT, ARROW, ERASER;

        String key() {
            return "flashback.review.tool." + this.name().toLowerCase(Locale.ROOT);
        }
    }

    /** Ticks for one notch of the mouse wheel. */
    private static final int STEP = 2;
    private static final int BIG_STEP = 10;
    private static final int MAX_UNDO = 50;
    private static final Gson GSON = new Gson();

    private record Pending(UUID project, int tick) {}

    @Nullable private static Pending pending;
    private static volatile boolean on;
    @Nullable private static ReplayServer server;
    static ReviewNotes notes;
    static ReviewShots shots;
    static String videoName = "";
    /** 0 when it isn't a version of a TikTok. */
    static int version;

    static Tool tool = Tool.BRUSH;
    static Kind colour = Kind.REMOVE;
    static boolean wideBrush;
    static boolean showHelp = true;
    static boolean showList = true;
    /** The picture from before fills the screen. */
    static boolean showBefore;
    /** The camera of the video, until the user walks away from it. */
    private static volatile boolean filmCamera = true;

    /** What is drawn now belongs to this note. */
    @Nullable private static UUID current;
    @Nullable private static UUID selected;
    /** Notes as they were before each change. */
    private static final Deque<ReviewNote> undo = new ArrayDeque<>();
    /** The note that asked for a text once already. */
    @Nullable private static UUID asked;

    private static int wanted = -1;
    private static long wantedAt;
    private static int ticks;
    private static int settling;
    private static float savedRoll;
    private static boolean savedRollOn;

    private ReviewMode() {}

    // ---- Going in and out ----

    /** The project is about to be opened: go in at this tick as soon as it is there. */
    public static void whenOpened(UUID project, int tick) {
        pending = new Pending(project, tick);
    }

    public static boolean isOn() {
        return on;
    }

    /** While true the keyframes must not move the player. */
    public static boolean freeCamera() {
        return on && !filmCamera;
    }

    static boolean followsFilm() {
        return filmCamera;
    }

    /** Goes in where the replay is now. Client thread. */
    public static boolean start() {
        ReplayServer replay = Flashback.getReplayServer();
        Minecraft minecraft = Minecraft.getInstance();
        EditorState editor = EditorStateManager.getCurrent();
        if (on || replay == null || editor == null || !Flashback.isInReplay() || Flashback.EXPORT_JOB != null || OverdubSession.isBusy()
                || minecraft.player == null || minecraft.gameMode == null) {
            return false;
        }
        if (minecraft.gameMode.getPlayerMode() != GameType.SPECTATOR) {
            // Building (F4) already
            Flashback.toggleReplayEditMode();
        }
        server = replay;
        settling = 12;
        UUID project = replay.getMetadata().replayIdentifier;
        notes = ReviewNotes.load(project);
        shots = ReviewShots.of(editor, replay.getTotalReplayTicks());
        TikToks.TikTok tiktok = TikToks.load().of(project);
        videoName = tiktok != null ? tiktok.name() : replay.getMetadata().name == null ? "" : replay.getMetadata().name;
        version = tiktok != null ? tiktok.version(project).number() : 0;
        savedRoll = editor.replayVisuals.overrideRollAmount;
        savedRollOn = editor.replayVisuals.overrideRoll;
        current = selected = asked = null;
        undo.clear();
        ReviewStroke.cancel();
        showBefore = false;
        filmCamera = true;
        wanted = -1;
        on = true;
        seek(currentTick());
        return true;
    }

    /** Back to the editor. */
    public static void stop() {
        if (!on) return;
        ReviewStroke.cancel();
        on = false;
        server = null;
        ReviewPictures.close();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.gui.screen() instanceof ReviewScreen || minecraft.gui.screen() instanceof ReviewTextScreen) {
            minecraft.gui.setScreen(null);
        }
        EditorState editor = EditorStateManager.getCurrent();
        if (editor != null) {
            editor.replayVisuals.overrideRoll = savedRollOn;
            editor.replayVisuals.overrideRollAmount = savedRoll;
        }
    }

    /** Every client tick. */
    public static void tickClient() {
        Minecraft minecraft = Minecraft.getInstance();
        if (pending != null) tryPending(minecraft);
        if (!on) return;
        if (Flashback.getReplayServer() != server || OverdubSession.isBusy()) {
            stop();
            return;
        }
        if (minecraft.player == null || minecraft.level == null || !Flashback.isInReplay()) {
            // The next recording of the project comes from another server: the world and the player are made anew
            settling = 12;
            return;
        }
        if (settling > 0) {
            settling--;
            // Catching the mouse can turn the view with one jerk, it has to begin with the picture of the video
            minecraft.mouseHandler.setIgnoreFirstMove();
            if (filmCamera && server.replayPaused) server.forceApplyKeyframes.set(true);
        }
        if (filmCamera && takesInput() && walking(minecraft.options)) freeTheCamera();
        if (!server.replayPaused) current = null;
        if (++ticks % 20 == 0 && !ReviewStroke.isDrawing()) {
            // Claude may have answered meanwhile
            if (notes.settle() && notes.changedOnDisk() && !(minecraft.gui.screen() instanceof ReviewTextScreen)) notes = ReviewNotes.load(notes.project());
            EditorState editor = EditorStateManager.getCurrent();
            if (editor != null) shots = ReviewShots.of(editor, server.getTotalReplayTicks());
        }
    }

    private static void tryPending(Minecraft minecraft) {
        ReplayServer replay = Flashback.getReplayServer();
        if (replay == null || !Flashback.isInReplay() || minecraft.player == null || minecraft.level == null
                || minecraft.gui.overlay() != null || minecraft.gui.screen() != null || EditorStateManager.getCurrent() == null
                || !replay.isReadyForOverdub()) {
            return;
        }
        Pending goal = pending;
        pending = null;
        if (goal.project.equals(replay.getMetadata().replayIdentifier) && start()) {
            seek(goal.tick);
        }
    }

    private static boolean walking(Options options) {
        for (KeyMapping key : new KeyMapping[]{options.keyUp, options.keyDown, options.keyLeft, options.keyRight, options.keyJump, options.keyShift}) {
            if (key.isDown()) return true;
        }
        return false;
    }

    /** The mouse and the keys belong to this: no screen is open and nobody is building. */
    static boolean takesInput() {
        return on && Minecraft.getInstance().gui.screen() == null && watching();
    }

    /** False while the user builds in the world themselves (F4). */
    static boolean watching() {
        Minecraft minecraft = Minecraft.getInstance();
        return on && Flashback.EXPORT_JOB == null && minecraft.player != null && minecraft.level != null && minecraft.player.isSpectator();
    }

    // ---- Time and camera ----

    static int currentTick() {
        int jump = server.jumpToTick;
        if (jump >= 0) return jump;
        // The jump was handed over, the world is not there yet
        if (wanted >= 0 && server.replayPaused && System.currentTimeMillis() - wantedAt < 400) return wanted;
        return Math.min(server.getReplayTick(), server.getTotalReplayTicks());
    }

    static int lastTick() {
        return server.getTotalReplayTicks();
    }

    static boolean isPlaying() {
        return !server.replayPaused;
    }

    static void seek(int tick) {
        int before = currentTick();
        tick = Math.clamp(tick, 0, lastTick());
        var cuts = server.getCuts();
        if (cuts.contains(tick)) {
            int after = cuts.skip(tick);
            tick = tick >= before && after <= lastTick() ? after : Math.max(0, cuts.before(tick));
        }
        if (tick != before) {
            current = null;
            showBefore = false;
        }
        wanted = tick;
        wantedAt = System.currentTimeMillis();
        server.replayPaused = true;
        server.goToReplayTick(tick);
        server.forceApplyKeyframes.set(true);
    }

    static void togglePlaying() {
        if (server.replayPaused && server.getReplayTick() >= lastTick()) server.goToReplayTick(0);
        server.replayPaused = !server.replayPaused;
        wanted = -1;
        current = null;
        showBefore = false;
    }

    static void stepShot(int direction) {
        int tick = currentTick();
        int shot = shots.at(tick);
        // Back first goes to where this shot begins
        if (direction < 0) seek(tick > shots.start(shot) + STEP || shot == 0 ? shots.start(shot) : shots.start(shot - 1));
        else if (shot + 1 < shots.count()) seek(shots.start(shot + 1));
    }

    static void toggleFilmCamera() {
        if (filmCamera) {
            freeTheCamera();
        } else {
            filmCamera = true;
            server.forceApplyKeyframes.set(true);
        }
    }

    private static void freeTheCamera() {
        filmCamera = false;
        EditorState editor = EditorStateManager.getCurrent();
        if (editor != null) {
            editor.replayVisuals.overrideRoll = false;
            editor.replayVisuals.overrideRollAmount = 0;
        }
    }

    /** To the moment of the note and the place it was looked at from. */
    static void goTo(ReviewNote note) {
        seek(note.tick);
        select(note);
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (note.camera != null && player != null) {
            freeTheCamera();
            if (minecraft.getCameraEntity() != player && minecraft.getConnection() != null) {
                minecraft.getConnection().sendCommand("spectate");
            }
            player.snapTo(note.camera[0], note.camera[1], note.camera[2], (float) note.camera[3], (float) note.camera[4]);
            player.getInterpolation().cancel();
            player.setDeltaMovement(Vec3.ZERO);
        }
    }

    static void nextNote() {
        List<ReviewNote> shown = notes.shown();
        if (shown.isEmpty()) return;
        // What Claude did waits for the user, so that comes first
        List<ReviewNote> check = shown.stream().filter(note -> note.status == Status.DONE).toList();
        if (!check.isEmpty()) shown = check;
        int index = shown.indexOf(selected());
        if (index < 0) {
            for (ReviewNote note : shown) if (note.tick < currentTick()) index++;
        }
        goTo(shown.get((index + 1) % shown.size()));
    }

    // ---- Notes ----

    static @Nullable ReviewNote selected() {
        return shown(selected);
    }

    static @Nullable ReviewNote current() {
        return shown(current);
    }

    private static @Nullable ReviewNote shown(@Nullable UUID id) {
        ReviewNote note = id == null ? null : notes.get(id);
        return note == null || note.status == Status.REMOVED ? null : note;
    }

    static void select(@Nullable ReviewNote note) {
        selected = note == null ? null : note.id;
        showBefore = false;
    }

    /** The note that what is drawn now goes to; a new one when there is none at this moment yet. */
    static ReviewNote openNote() {
        ReviewNote note = current();
        if (note == null) {
            note = new ReviewNote();
            note.kind = colour;
            note.tick = currentTick();
            note.version = version;
            notes.add(note);
            // Undoing this wipes it off
            note.status = Status.REMOVED;
            remember(note);
            note.status = Status.TODO;
            current = note.id;
        } else {
            remember(note);
        }
        selected = note.id;
        LocalPlayer player = Minecraft.getInstance().player;
        note.shot = shots.at(note.tick) + 1;
        note.dimension = player.level().dimension().identifier().toString();
        note.camera = new double[]{ReviewNote.round(player.getX()), ReviewNote.round(player.getY()), ReviewNote.round(player.getZ()),
            ReviewNote.round(Mth.wrapDegrees(player.getYRot())), ReviewNote.round(player.getXRot())};
        return note;
    }

    static void remember(ReviewNote note) {
        undo.push(GSON.fromJson(GSON.toJson(note), ReviewNote.class));
        while (undo.size() > MAX_UNDO) undo.removeLast();
    }

    static void undo() {
        if (undo.isEmpty()) return;
        ReviewNote before = undo.pop();
        for (int i = 0; i < notes.notes.size(); i++) {
            ReviewNote now = notes.notes.get(i);
            if (!now.id.equals(before.id)) continue;
            boolean redraw = before.shapes.size() != now.shapes.size();
            before.picture = now.picture;
            // Not of this change: another note may have taken the number, and the answer is Claude's
            before.number = now.number;
            before.answer = now.answer;
            notes.notes.set(i, before);
            if (redraw && before.status != Status.REMOVED && before.tick == currentTick()) ReviewPictures.take(before);
        }
        notes.save();
    }

    /** A shape is finished. */
    static void drawn(Shape shape, ReviewStroke.Found found) {
        ReviewNote note = openNote();
        note.shapes.add(shape);
        note.addAbout(found.names());
        for (String block : found.blocks()) if (!note.blocks.contains(block)) note.blocks.add(block);
        if (note.status == Status.DONE) note.status = Status.AGAIN;
        notes.save();
        ReviewPictures.take(note);
        // With the brush more strokes follow. The other tools say it all at once.
        if (tool != Tool.BRUSH && note.text.isEmpty() && !note.id.equals(asked)) {
            asked = note.id;
            write(note, false);
        }
    }

    /** Opens the text of a note, or what is still wrong with it. */
    static void write(ReviewNote note, boolean again) {
        ReviewStroke.cancel();
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.gui.setScreen(new ReviewTextScreen(minecraft.gui.screen() instanceof ReviewScreen, note.id, again));
    }

    static void describe() {
        ReviewNote note = current();
        if (note == null && selected() != null && selected().tick == currentTick()) note = selected();
        if (note == null) {
            // Only the moment, nothing drawn
            note = openNote();
            notes.save();
            ReviewPictures.take(note);
        }
        write(note, note.status == Status.DONE);
    }

    static void good(ReviewNote note) {
        remember(note);
        note.status = Status.OK;
        showBefore = false;
        notes.save();
    }

    static void notYet(ReviewNote note) {
        showBefore = false;
        // What is drawn now belongs to it
        current = note.id;
        asked = note.id;
        write(note, true);
    }

    static void sayAgain(ReviewNote note, String text) {
        remember(note);
        note.status = Status.AGAIN;
        if (!text.isBlank()) note.replies.add(new ReviewNote.Reply(text, version));
        notes.save();
    }

    static void remove(ReviewNote note) {
        remember(note);
        note.status = Status.REMOVED;
        notes.save();
    }

    static boolean toCheck(@Nullable ReviewNote note) {
        return note != null && note.status == Status.DONE;
    }

    /** Whether the note belongs to what is on screen now. */
    static boolean isHere(ReviewNote note, int tick) {
        return note.status != Status.REMOVED && (note.status != Status.OK || note.id.equals(selected))
            && shots.at(note.tick) == shots.at(tick);
    }

    static String time(int tick) {
        return String.format(Locale.ROOT, "%.1f s", tick / 20.0);
    }

    static String videoAndVersion() {
        return version == 0 ? videoName : I18n.get("flashback.review.version", videoName, version);
    }

    /** The selected note when there is a picture of an older version of it. */
    static @Nullable ReviewNote before() {
        ReviewNote note = selected();
        return note != null && note.picture != null && note.status != Status.TODO
            && !note.picture.startsWith(notes.project().toString()) ? note : null;
    }

    // ---- Input ----

    /** @return true when the click is used up here and the game must not see it */
    public static boolean mouseButton(int button, boolean down) {
        if (!on) return false;
        if (!down && button == GLFW.GLFW_MOUSE_BUTTON_LEFT && ReviewStroke.isDrawing()) {
            ReviewStroke.release();
            return true;
        }
        if (!down || !takesInput()) return false;
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            if (isPlaying()) togglePlaying();
            showBefore = false;
            ReviewStroke.begin();
        } else if (button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            if (ReviewStroke.isDrawing()) ReviewStroke.cancel();
            else togglePlaying();
        }
        return true;
    }

    public static boolean scroll(double amount) {
        if (!takesInput()) return false;
        if (amount != 0 && !ReviewStroke.scroll(amount > 0 ? 1 : -1)) scrub(amount);
        return true;
    }

    static void scrub(double amount) {
        seek(currentTick() + (int) Math.signum(amount) * (Minecraft.getInstance().hasControlDown() ? BIG_STEP : STEP));
    }

    public static boolean key(int key, int action) {
        if (!takesInput() || action == GLFW.GLFW_RELEASE) return false;
        boolean press = action == GLFW.GLFW_PRESS;
        // These may be held down
        switch (key) {
            case GLFW.GLFW_KEY_LEFT -> {
                stepShot(-1);
                return true;
            }
            case GLFW.GLFW_KEY_RIGHT -> {
                stepShot(1);
                return true;
            }
            case GLFW.GLFW_KEY_Z -> {
                ReviewStroke.cancel();
                undo();
                return true;
            }
            default -> {}
        }
        Runnable run = switch (key) {
            case GLFW.GLFW_KEY_1 -> () -> {
                if (tool == Tool.BRUSH) wideBrush = !wideBrush;
                choose(Tool.BRUSH);
            };
            case GLFW.GLFW_KEY_2 -> () -> choose(Tool.BOX);
            case GLFW.GLFW_KEY_3 -> () -> choose(Tool.POINT);
            case GLFW.GLFW_KEY_4 -> () -> choose(Tool.ARROW);
            case GLFW.GLFW_KEY_5 -> () -> choose(Tool.ERASER);
            // Otherwise the game opens its own menu for watching others
            case GLFW.GLFW_KEY_6, GLFW.GLFW_KEY_7, GLFW.GLFW_KEY_8, GLFW.GLFW_KEY_9 -> () -> {};
            case GLFW.GLFW_KEY_Q -> () -> colour = colour.next();
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> ReviewMode::describe;
            case GLFW.GLFW_KEY_N -> ReviewMode::newNote;
            case GLFW.GLFW_KEY_C -> ReviewMode::toggleFilmCamera;
            case GLFW.GLFW_KEY_H -> () -> showHelp = !showHelp;
            case GLFW.GLFW_KEY_F -> ReviewMode::nextNote;
            case GLFW.GLFW_KEY_B -> ReviewMode::toggleBefore;
            case GLFW.GLFW_KEY_G -> () -> {
                if (toCheck(selected())) good(selected());
            };
            case GLFW.GLFW_KEY_J -> () -> {
                if (toCheck(selected())) notYet(selected());
            };
            case GLFW.GLFW_KEY_TAB -> ReviewMode::openCursor;
            case GLFW.GLFW_KEY_E -> ReviewMode::stop;
            case GLFW.GLFW_KEY_ESCAPE -> () -> {
                if (ReviewStroke.isDrawing()) ReviewStroke.cancel();
                else if (showBefore) showBefore = false;
                else if (selected() != null) newNote();
                else openCursor();
            };
            default -> null;
        };
        if (run == null) return false;
        if (press) run.run();
        return true;
    }

    static void toggleBefore() {
        showBefore = !showBefore && before() != null;
    }

    /** What is drawn next is something else. */
    static void newNote() {
        current = null;
        select(null);
    }

    static void choose(Tool chosen) {
        ReviewStroke.cancel();
        tool = chosen;
    }

    static void openCursor() {
        ReviewStroke.cancel();
        Minecraft.getInstance().gui.setScreen(new ReviewScreen());
    }
}
